package io.github.cascodombra.sumika.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.source.online.HttpSource
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.work.UpdateWorker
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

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
        val have = _queue.value.mapTo(HashSet()) { it.chapterId } + _downloaded.value
        val add = items.filter { it.chapterId !in have }
        if (add.isEmpty()) return
        _queue.update { it + add }
        saveQueue()
        queueChanged.trySend(Unit)
        start()
    }

    fun cancel(chapterId: Long) {
        _queue.update { q -> q.filter { it.chapterId != chapterId } }
        saveQueue()
        synchronized(queueLock) { activeJobs[chapterId]?.cancel(CancellationException(CANCELLED)) }
        queueChanged.trySend(Unit)
    }

    fun clearQueue() {
        _queue.value = emptyList()
        saveQueue()
        val jobs = synchronized(queueLock) { activeJobs.values.toList() }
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
    fun start() {
        if (_queue.value.none { it.error == null }) return
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (AppPrefs.downloadWifiOnly(context)) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<DownloadWorker>().setConstraints(constraints).build(),
        )
    }

    /**
     * Drains all pending chapters respecting [parallelLimit] and [MAX_CHAPTERS_PER_SOURCE].
     * Pages within a single chapter still download strictly in order.
     */
    internal suspend fun drainQueue(
        parallelLimit: () -> Int,
        onProgress: suspend (DownloadProgressSummary?) -> Unit,
    ) = withContext(Dispatchers.IO) {
        coroutineScope {
            val app = context.applicationContext as SumikaApplication
            val sourceCache = HashMap<Long, Long>()
            val activeSources = LinkedHashMap<Long, Long>()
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
                    val pending = _queue.value.filter { it.error == null }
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
                            }
                        }
                    }

                    for (item in toStart) {
                        val job = launch {
                            try {
                                downloadChapter(item) { progressTrigger.trySend(Unit) }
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
                    if (activeCount == 0 && (!hasMorePending || toStart.isEmpty())) break
                    queueChanged.receive()
                }
            } finally {
                progressTrigger.close()
                reporter.cancelAndJoin()
            }
        }
    }

    /** Downloads all pages of a single chapter sequentially. */
    private suspend fun downloadChapter(item: DownloadItem, onProgressTick: () -> Unit) {
        val app = context.applicationContext as SumikaApplication
        try {
            val chapter = app.library.chapter(item.chapterId) ?: error("Chapter not found")
            val manga = app.library.mangaOnce(item.mangaId) ?: error("Series not found")
            val any = app.library.source(manga.source)
            if (any is io.github.cascodombra.sumika.local.LocalSource) error("Local files are already on the device")
            val source = any as? HttpSource ?: error("The extension for this series is not installed")
            val pages = app.library.pages(chapter, manga)
            if (pages.isEmpty()) error("No pages")
            val dir = chapterDir(item.mangaId, item.chapterId).apply { mkdirs() }
            pages.forEachIndexed { i, page ->
                if (_queue.value.none { it.chapterId == item.chapterId }) throw CancellationException(CANCELLED)
                val file = File(dir, i.toString())
                if (file.length() == 0L) {
                    if (page.imageUrl.isNullOrEmpty()) page.imageUrl = source.getImageUrl(page)
                    val tmp = File(dir, "$i.part")
                    source.getImage(page).use { r -> tmp.outputStream().use { r.body.byteStream().copyTo(it) } }
                    if (tmp.length() == 0L || !tmp.renameTo(file)) error("Could not save page ${i + 1}")
                }
                _queue.update { q ->
                    q.map { if (it.chapterId == item.chapterId) it.copy(done = i + 1, total = pages.size) else it }
                }
                onProgressTick()
            }
            if (_queue.value.none { it.chapterId == item.chapterId }) throw CancellationException(CANCELLED)
            File(dir, DONE).writeText(pages.size.toString())
            _downloaded.update { it + item.chapterId }
            _queue.update { q -> q.filter { it.chapterId != item.chapterId } }
        } catch (e: CancellationException) {
            // Only remove partial files if the user cancelled this chapter; preserve them on worker stop/pause.
            if (_queue.value.none { it.chapterId == item.chapterId }) {
                chapterDir(item.mangaId, item.chapterId).deleteRecursively()
            } else {
                throw e
            }
        } catch (e: Throwable) {
            if (_queue.value.none { it.chapterId == item.chapterId }) {
                chapterDir(item.mangaId, item.chapterId).deleteRecursively()
                return
            }
            // A failed chapter moves to the end with its error, so the rest of the queue goes on.
            val errorMsg = generateSequence(e) { it.cause }.last().message ?: e.javaClass.simpleName
            _queue.update { q ->
                val current = q.firstOrNull { it.chapterId == item.chapterId } ?: return@update q
                q.filter { it.chapterId != item.chapterId } + current.copy(error = errorMsg)
            }
        }
        saveQueue()
    }

    private fun scan(): Set<Long> =
        root.listFiles()?.flatMap { m -> m.listFiles()?.filter { File(it, DONE).exists() }?.mapNotNull { it.name.toLongOrNull() }.orEmpty() }
            ?.toSet().orEmpty()

    private fun loadQueue(): List<DownloadItem> =
        prefs.getString(KEY, null)?.let { runCatching { json.decodeFromString<List<DownloadItem>>(it) }.getOrNull() }
            ?.map { it.copy(error = null) }.orEmpty()

    private fun saveQueue() = prefs.edit().putString(KEY, json.encodeToString(_queue.value)).apply()

    companion object {
        const val WORK = "downloads"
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

    override suspend fun doWork(): Result {
        val downloads = (applicationContext as SumikaApplication).downloads
        var lastRendered = render(null)
        var lastUpdatedAt = SystemClock.elapsedRealtime()
        setForeground(info(lastRendered))
        downloads.drainQueue(
            parallelLimit = { AppPrefs.downloadParallel(applicationContext) },
        ) { summary ->
            val rendered = render(summary)
            val now = SystemClock.elapsedRealtime()
            if (rendered != lastRendered && now - lastUpdatedAt >= MIN_NOTIFY_INTERVAL_MS) {
                lastRendered = rendered
                lastUpdatedAt = now
                setForeground(info(rendered))
            }
        }
        return Result.success()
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
