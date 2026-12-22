package io.github.cascodombra.sumika.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.source.online.HttpSource
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.BuildConfig
import io.github.cascodombra.sumika.work.ForegroundRefused
import io.github.cascodombra.sumika.work.UniqueWork
import io.github.cascodombra.sumika.work.downloadConstraints
import io.github.cascodombra.sumika.work.tryForeground
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.work.UpdateWorker
import io.github.cascodombra.sumika.work.UpdateWorker.Companion.hideTitlesWhenLocked
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal const val MAX_CHAPTERS_PER_SOURCE = 2

@Serializable
data class DownloadItem(
    val chapterId: Long,
    val mangaId: Long,
    val mangaTitle: String,
    val chapterName: String,
    val done: Int = 0,
    val total: Int = 0,
    val error: String? = null,
    val sourceId: Long = 0L,
)

internal data class DownloadProgressSummary(
    val activeCount: Int,
    val singleTitle: String?,
    val singleChapter: String?,
    val singleDone: Int,
    val singleTotal: Int,
    val percent: Int?,
)

/**
 * Picks the next queued chapters to start right now, keeping queue order.
 *
 * - Never starts more than `limit - active.size` chapters (with [limit] coerced to at least 1).
 * - Skips errored items and chapters already present in [active].
 * - For known sources (`sourceId != 0L`), never allows more than [maxPerSource] active chapters
 *   from the same source at once.
 */
internal fun selectNextChapters(
    queue: List<DownloadItem>,
    active: Map<Long, Long>,
    limit: Int,
    maxPerSource: Int = MAX_CHAPTERS_PER_SOURCE,
): List<DownloadItem> {
    val maxActive = limit.coerceAtLeast(1)
    val perSourceCap = maxPerSource.coerceAtLeast(1)
    var available = maxActive - active.size
    if (available <= 0) return emptyList()

    val sourceCounts = HashMap<Long, Int>()
    for (sourceId in active.values) {
        if (sourceId != 0L) {
            sourceCounts[sourceId] = (sourceCounts[sourceId] ?: 0) + 1
        }
    }

    val picked = ArrayList<DownloadItem>(available)
    for (item in queue) {
        if (available <= 0) break
        if (item.error != null || item.chapterId in active) continue
        val src = item.sourceId
        if (src != 0L) {
            val count = sourceCounts[src] ?: 0
            if (count >= perSourceCap) continue
            sourceCounts[src] = count + 1
        }
        picked.add(item)
        available--
    }
    return picked
}

/** Builds a compact notification summary across all currently active chapters. */
internal fun summarizeActive(activeItems: List<DownloadItem>): DownloadProgressSummary? {
    if (activeItems.isEmpty()) return null
    if (activeItems.size == 1) {
        val item = activeItems[0]
        return DownloadProgressSummary(
            activeCount = 1,
            singleTitle = item.mangaTitle,
            singleChapter = item.chapterName,
            singleDone = item.done,
            singleTotal = item.total,
            percent = if (item.total > 0) ((item.done * 100L) / item.total).toInt().coerceIn(0, 100) else null,
        )
    }
    val hasAnyTotal = activeItems.any { it.total > 0 }
    val percent = if (hasAnyTotal) {
        activeItems.map { item ->
            if (item.total > 0) ((item.done * 100L) / item.total).toInt().coerceIn(0, 100) else 0
        }.average().toInt().coerceIn(0, 100)
    } else {
        null
    }
    return DownloadProgressSummary(
        activeCount = activeItems.size,
        singleTitle = null,
        singleChapter = null,
        singleDone = 0,
        singleTotal = 0,
        percent = percent,
    )
}

/** Whether Android can read the size of the image in [file]. */
internal fun decodeImageBoundsValid(file: File): Boolean = runCatching {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    file.inputStream().buffered().use { BitmapFactory.decodeStream(it, null, opts) }
    opts.outWidth > 0 && opts.outHeight > 0
}.getOrDefault(false)

/**
 * Chapter downloads. Pages go to the app's own folder (downloads/<series>/<chapter>/<page>), with a
 * ".done" marker holding the page count once complete. The queue is saved, so it resumes after a
 * restart; a WorkManager job (foreground, with a notification) drains it in parallel.
 */
class Downloads(private val context: Context) {
    private val root = File(context.filesDir, "downloads")
    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val queueLock = Any()
    private val activeJobs = HashMap<Long, Job>()
    private val queueChanged = Channel<Unit>(Channel.CONFLATED)

    private val _queue = MutableStateFlow(loadQueue())
    val queue: StateFlow<List<DownloadItem>> = _queue.asStateFlow()

    private val _downloaded = MutableStateFlow(scan())
    /** Ids of chapters fully downloaded. */
    val downloaded: StateFlow<Set<Long>> = _downloaded.asStateFlow()

    fun chapterDir(mangaId: Long, chapterId: Long) = File(root, "$mangaId/$chapterId")

    /** Page count of a downloaded chapter, or null if it is not (fully) downloaded. */
    fun pageCount(mangaId: Long, chapterId: Long): Int? =
        File(chapterDir(mangaId, chapterId), DONE).takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()

    fun enqueue(items: List<DownloadItem>) {
        val added = synchronized(queueLock) {
            val have = _queue.value.mapTo(HashSet()) { it.chapterId } + _downloaded.value
            val add = items.distinctBy { it.chapterId }.filter { it.chapterId !in have }
            if (add.isEmpty()) return@synchronized false
            _queue.update { it + add }
            saveQueue()
            true
        }
        if (!added) return
        queueChanged.trySend(Unit)
        start()
    }

    fun cancel(chapterId: Long) {
        synchronized(queueLock) {
            _queue.update { q -> q.filter { it.chapterId != chapterId } }
            saveQueue()
            activeJobs[chapterId]?.cancel(CancellationException(CANCELLED))
        }
        queueChanged.trySend(Unit)
    }

    fun clearQueue() {
        val jobs = synchronized(queueLock) {
            _queue.value = emptyList()
            saveQueue()
            activeJobs.values.toList()
        }
        jobs.forEach { it.cancel(CancellationException(CANCELLED)) }
        queueChanged.trySend(Unit)
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    fun delete(mangaId: Long, chapterId: Long) {
        chapterDir(mangaId, chapterId).deleteRecursively()
        _downloaded.update { it - chapterId }
    }

    /** Series with at least one downloaded chapter (for the Library "Downloaded" filter). */
    fun seriesWithDownloads(): Set<Long> =
        root.listFiles()?.filter { m -> m.listFiles()?.any { File(it, DONE).exists() } == true }
            ?.mapNotNull { it.name.toLongOrNull() }?.toSet().orEmpty()

    /** Bytes used by downloads, for Settings > Data and storage. */
    fun sizeBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun deleteAll() {
        root.deleteRecursively()
        _downloaded.value = emptySet()
    }

    /** (Re)starts the queue job; called at app start too, so a queue left from last time resumes. */
    fun start(restartRunning: Boolean = false) {
        if (_queue.value.none { it.error == null }) return
        // A waiting job is replaced so it always uses the current "Only on Wi-Fi" setting.
        UniqueWork.enqueue(
            context = context,
            name = WORK,
            restartRunning = restartRunning,
            stillNeeded = { _queue.value.any { it.error == null } },
        ) {
            OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(downloadConstraints(AppPrefs.downloadWifiOnly(context)))
                .build()
        }
    }

    /**
     * Drains all pending chapters respecting [parallelLimit], [MAX_CHAPTERS_PER_SOURCE], and
     * a global concurrent page cap ([MAX_GLOBAL_PAGE_DOWNLOADS]). Failed chapters get one
     * automatic retry later in the same run before being marked with their error.
     */
    internal suspend fun drainQueue(
        parallelLimit: () -> Int,
        onProgress: suspend (DownloadProgressSummary?) -> Unit,
    ) = withContext(Dispatchers.IO) {
        coroutineScope {
            val app = context.applicationContext as SumikaApplication
            val sourceCache = HashMap<Long, Long>()
            val activeSources = LinkedHashMap<Long, Long>()
            val retriedChapters = HashSet<Long>()
            val retryNotBefore = HashMap<Long, Long>()
            val globalPageLimiter = Semaphore(MAX_GLOBAL_PAGE_DOWNLOADS)
            val progressTrigger = Channel<Unit>(Channel.CONFLATED)

            fun currentSummary(): DownloadProgressSummary? {
                val orderedIds = synchronized(queueLock) { activeSources.keys.toList() }
                if (orderedIds.isEmpty()) return null
                val byId = _queue.value.associateBy { it.chapterId }
                return summarizeActive(orderedIds.mapNotNull { byId[it] })
            }

            val reporter = launch {
                var lastSent: DownloadProgressSummary? = null
                var lastSentAt = 0L
                for (@Suppress("UNUSED_VARIABLE") unit in progressTrigger) {
                    val summary = currentSummary()
                    if (summary != lastSent) {
                        val waitMs = PROGRESS_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastSentAt)
                        if (lastSentAt > 0L && waitMs > 0L) delay(waitMs)
                        val latest = currentSummary()
                        if (latest != lastSent) {
                            lastSent = latest
                            lastSentAt = SystemClock.elapsedRealtime()
                            onProgress(latest)
                        }
                    }
                }
            }

            try {
                while (true) {
                    val now = SystemClock.elapsedRealtime()
                    val pending = synchronized(queueLock) {
                        _queue.value.filter { it.error == null && (retryNotBefore[it.chapterId] ?: 0L) <= now }
                    }
                    val resolvedQueue = pending.map { item ->
                        if (item.sourceId != 0L) {
                            sourceCache[item.mangaId] = item.sourceId
                            item
                        } else {
                            val cached = sourceCache[item.mangaId]
                                ?: app.library.mangaOnce(item.mangaId)?.source?.also {
                                    sourceCache[item.mangaId] = it
                                }
                                ?: 0L
                            item.copy(sourceId = cached)
                        }
                    }

                    val toStart = synchronized(queueLock) {
                        selectNextChapters(
                            queue = resolvedQueue,
                            active = activeSources,
                            limit = parallelLimit(),
                            maxPerSource = MAX_CHAPTERS_PER_SOURCE,
                        ).also { picked ->
                            for (item in picked) {
                                activeSources[item.chapterId] = item.sourceId
                                retryNotBefore.remove(item.chapterId)
                            }
                        }
                    }

                    for (item in toStart) {
                        val job = launch {
                            try {
                                downloadChapter(
                                    item = item,
                                    globalPageLimiter = globalPageLimiter,
                                    canAutoRetry = { synchronized(queueLock) { item.chapterId !in retriedChapters } },
                                    onAutoRetryScheduled = {
                                        synchronized(queueLock) {
                                            retriedChapters.add(item.chapterId)
                                            retryNotBefore[item.chapterId] =
                                                SystemClock.elapsedRealtime() + CHAPTER_RETRY_DELAY_MS
                                        }
                                    },
                                    onCompleted = {
                                        synchronized(queueLock) {
                                            retriedChapters.remove(item.chapterId)
                                            retryNotBefore.remove(item.chapterId)
                                        }
                                    },
                                ) { progressTrigger.trySend(Unit) }
                            } finally {
                                synchronized(queueLock) {
                                    activeSources.remove(item.chapterId)
                                    activeJobs.remove(item.chapterId)
                                }
                                progressTrigger.trySend(Unit)
                                queueChanged.trySend(Unit)
                            }
                        }
                        synchronized(queueLock) {
                            if (item.chapterId in activeSources) {
                                activeJobs[item.chapterId] = job
                            }
                        }
                        if (_queue.value.none { it.chapterId == item.chapterId }) {
                            job.cancel(CancellationException(CANCELLED))
                        }
                        progressTrigger.trySend(Unit)
                    }

                    val activeCount = synchronized(queueLock) { activeSources.size }
                    val hasMorePending = _queue.value.any { it.error == null }
                    if (activeCount == 0 && toStart.isEmpty()) {
                        if (!hasMorePending) break
                        val nextRetryAt = synchronized(queueLock) {
                            _queue.value
                                .filter { it.error == null }
                                .mapNotNull { retryNotBefore[it.chapterId] }
                                .minOrNull()
                        } ?: break
                        val waitMs = nextRetryAt - SystemClock.elapsedRealtime()
                        if (waitMs > 0L) {
                            withTimeoutOrNull(waitMs) { queueChanged.receive() }
                        }
                        continue
                    }
                    queueChanged.receive()
                }
            } finally {
                progressTrigger.close()
                reporter.cancelAndJoin()
            }
        }
    }

    /** Downloads all missing/invalid pages of a single chapter in parallel with validation and retries. */
    private suspend fun downloadChapter(
        item: DownloadItem,
        globalPageLimiter: Semaphore,
        canAutoRetry: () -> Boolean,
        onAutoRetryScheduled: () -> Unit,
        onCompleted: () -> Unit,
        onProgressTick: () -> Unit,
    ) {
        val app = context.applicationContext as SumikaApplication
        val startedAt = SystemClock.elapsedRealtime()
        try {
            val chapter = app.library.chapter(item.chapterId) ?: throw PermanentChapterError("Chapter not found")
            val manga = app.library.mangaOnce(item.mangaId) ?: throw PermanentChapterError("Series not found")
            val any = app.library.source(manga.source)
            if (any is io.github.cascodombra.sumika.local.LocalSource) {
                throw PermanentChapterError("Local files are already on the device")
            }
            val source = any as? HttpSource
                ?: throw PermanentChapterError("The extension for this series is not installed")
            val pages = app.library.pages(chapter, manga)
            if (pages.isEmpty()) throw PermanentChapterError("No pages")
            val dir = chapterDir(item.mangaId, item.chapterId).apply { mkdirs() }
            val initialProgress = AtomicBoolean(true)
            val stats = downloadChapterPages(
                dir = dir,
                pageCount = pages.size,
                initialImageUrl = { i -> pages[i].imageUrl },
                resolveImageUrl = { i -> source.getImageUrl(pages[i]).also { pages[i].imageUrl = it } },
                fetchImage = { i, url, onStream ->
                    pages[i].imageUrl = url
                    source.getImage(pages[i], existingSize = 0L).use { response ->
                        onStream(response.body.byteStream())
                    }
                },
                validator = { file -> validateImageFile(file, ::decodeImageBoundsValid) },
                globalLimiter = globalPageLimiter,
                maxPagesPerChapter = MAX_PAGES_PER_CHAPTER,
                isCancelled = { _queue.value.none { it.chapterId == item.chapterId } },
                onProgress = { done, total ->
                    val reset = initialProgress.compareAndSet(true, false)
                    _queue.update { q ->
                        q.map {
                            if (it.chapterId == item.chapterId) {
                                val nextDone = if (reset) done else maxOf(it.done, done)
                                it.copy(done = nextDone, total = total)
                            } else {
                                it
                            }
                        }
                    }
                    onProgressTick()
                },
            )
            if (_queue.value.none { it.chapterId == item.chapterId }) throw CancellationException(CANCELLED)
            File(dir, DONE).writeText(pages.size.toString())
            if (BuildConfig.DEBUG) {
                val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                Log.d(
                    TAG,
                    "Chapter ${item.chapterId} (${item.chapterName}): pages=${stats.totalPages} " +
                        "(fetched=${stats.fetchedPages}, reused=${stats.reusedPages}), " +
                        "bytes=${stats.bytesDownloaded}, elapsedMs=$elapsedMs",
                )
            }
            synchronized(queueLock) {
                _downloaded.update { it + item.chapterId }
                _queue.update { q -> q.filter { it.chapterId != item.chapterId } }
                onCompleted()
                saveQueue()
            }
        } catch (e: CancellationException) {
            // Only remove partial files if the user cancelled this chapter; preserve them on worker stop/pause.
            if (_queue.value.none { it.chapterId == item.chapterId }) {
                chapterDir(item.mangaId, item.chapterId).deleteRecursively()
                synchronized(queueLock) { saveQueue() }
            } else {
                throw e
            }
        } catch (e: Throwable) {
            if (_queue.value.none { it.chapterId == item.chapterId }) {
                chapterDir(item.mangaId, item.chapterId).deleteRecursively()
                synchronized(queueLock) { saveQueue() }
                return
            }
            val errorMsg = when (e) {
                is PermanentChapterError -> e.message ?: "Download failed"
                is ChapterDownloadException -> e.message ?: "Download failed"
                else -> generateSequence(e) { it.cause }.last().message?.takeIf { it.isNotBlank() }
                    ?: e.javaClass.simpleName
            }
            if (e !is PermanentChapterError && canAutoRetry()) {
                // Retry once later in the same run, keeping valid pages already on disk.
                synchronized(queueLock) {
                    val current = _queue.value.firstOrNull { it.chapterId == item.chapterId } ?: return@synchronized
                    onAutoRetryScheduled()
                    _queue.update { q ->
                        q.filter { it.chapterId != item.chapterId } + current.copy(error = null)
                    }
                    saveQueue()
                }
            } else {
                // A failed chapter moves to the end with its error, so the rest of the queue goes on.
                synchronized(queueLock) {
                    val current = _queue.value.firstOrNull { it.chapterId == item.chapterId } ?: return@synchronized
                    _queue.update { q ->
                        q.filter { it.chapterId != item.chapterId } + current.copy(error = errorMsg)
                    }
                    saveQueue()
                }
            }
        }
    }

    private class PermanentChapterError(message: String) : Exception(message)

    private fun scan(): Set<Long> =
        root.listFiles()?.flatMap { m -> m.listFiles()?.filter { File(it, DONE).exists() }?.mapNotNull { it.name.toLongOrNull() }.orEmpty() }
            ?.toSet().orEmpty()

    private fun loadQueue(): List<DownloadItem> =
        prefs.getString(KEY, null)?.let { runCatching { json.decodeFromString<List<DownloadItem>>(it) }.getOrNull() }
            ?.distinctBy { it.chapterId }
            ?.map { it.copy(error = null) }.orEmpty()

    private fun saveQueue() = prefs.edit().putString(KEY, json.encodeToString(_queue.value)).apply()

    companion object {
        const val WORK = "downloads"
        private const val TAG = "Downloads"
        private const val KEY = "queue"
        private const val DONE = ".done"
        private const val CANCELLED = "cancelled"
        private const val PROGRESS_INTERVAL_MS = 1000L
    }
}

/** Drains the download queue in the foreground, with a throttled progress notification. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private data class RenderedNotification(
        val title: String,
        val text: String?,
        val max: Int,
        val progress: Int,
        val indeterminate: Boolean,
    )

    override suspend fun doWork(): Result = try {
        drain()
    } catch (_: ForegroundRefused) {
        Result.retry()
    }

    private suspend fun drain(): Result {
        val app = applicationContext as SumikaApplication
        val downloads = app.downloads
        // A follower job chained while the previous one was finishing may find nothing left to do:
        // leave at once without posting a foreground notification.
        if (downloads.queue.value.none { it.error == null }) return Result.success()
        var lastRendered = render(null)
        var lastUpdatedAt = SystemClock.elapsedRealtime()
        tryForeground(info(lastRendered))
        // This job may be what started the app: without this, series look like their extension is missing.
        app.extensions.awaitLoaded()
        downloads.drainQueue(
            parallelLimit = { AppPrefs.downloadParallel(applicationContext) },
        ) { summary ->
            val rendered = render(summary)
            val now = SystemClock.elapsedRealtime()
            if (rendered != lastRendered && now - lastUpdatedAt >= MIN_NOTIFY_INTERVAL_MS) {
                lastRendered = rendered
                lastUpdatedAt = now
                tryForeground(info(rendered))
            }
        }
        return if (downloads.queue.value.any { it.error == null }) Result.retry() else Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(render(null))

    private fun render(summary: DownloadProgressSummary?): RenderedNotification = when {
        summary == null -> RenderedNotification(
            title = applicationContext.getString(R.string.downloads_title),
            text = null,
            max = 0,
            progress = 0,
            indeterminate = true,
        )
        summary.activeCount == 1 -> RenderedNotification(
            title = summary.singleTitle ?: applicationContext.getString(R.string.downloads_title),
            text = if (summary.singleTotal > 0) {
                "${summary.singleChapter} · ${summary.singleDone}/${summary.singleTotal}"
            } else {
                summary.singleChapter
            },
            max = summary.singleTotal,
            progress = summary.singleDone,
            indeterminate = summary.singleTotal <= 0,
        )
        else -> {
            val pct = summary.percent
            RenderedNotification(
                title = applicationContext.getString(R.string.downloads_title),
                text = if (pct != null) {
                    applicationContext.resources.getQuantityString(R.plurals.download_active, summary.activeCount, summary.activeCount, pct)
                } else {
                    applicationContext.resources.getQuantityString(R.plurals.download_active_count, summary.activeCount, summary.activeCount)
                },
                max = 100,
                progress = pct ?: 0,
                indeterminate = pct == null,
            )
        }
    }

    private fun info(rendered: RenderedNotification): ForegroundInfo {
        UpdateWorker.ensureChannel(applicationContext)
        val n = NotificationCompat.Builder(applicationContext, UpdateWorker.CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(rendered.title)
            .setContentText(rendered.text)
            .setProgress(rendered.max, rendered.progress, rendered.indeterminate)
            .setOngoing(true)
            .setSilent(true)
            .hideTitlesWhenLocked(applicationContext, applicationContext.getString(R.string.downloads_title))
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    private companion object {
        const val NOTIFICATION_ID = 1002
        const val MIN_NOTIFY_INTERVAL_MS = 1000L
    }
}
