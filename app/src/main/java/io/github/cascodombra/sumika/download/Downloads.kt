package io.github.cascodombra.sumika.download

import eu.kanade.tachiyomi.network.SiteCheck
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.source.online.HttpSource
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.BuildConfig
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.net.hasInternet
import io.github.cascodombra.sumika.reader.PageLoader
import io.github.cascodombra.sumika.work.DownloadKind
import io.github.cascodombra.sumika.work.DownloadRun
import io.github.cascodombra.sumika.work.PauseActions
import io.github.cascodombra.sumika.work.addPauseActions
import io.github.cascodombra.sumika.work.pauseActions
import io.github.cascodombra.sumika.work.dismissPaused
import io.github.cascodombra.sumika.work.ForegroundRefused
import io.github.cascodombra.sumika.work.UniqueWork
import io.github.cascodombra.sumika.work.UpdateWorker
import io.github.cascodombra.sumika.work.UpdateWorker.Companion.hideTitlesWhenLocked
import io.github.cascodombra.sumika.work.downloadConstraints
import io.github.cascodombra.sumika.work.tryForeground
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val MAX_CHAPTERS_PER_SOURCE = 2

@Serializable
data class DownloadItem(
    val chapterId: Long,
    val mangaId: Long,
    val mangaTitle: String,
    val chapterName: String,
    val done: Int = 0,
    val total: Int = 0,
    override val error: String? = null,
    val sourceId: Long = 0L,
    /** Of a series in a hidden category, queued by itself: the notification does not name it. */
    val discreet: Boolean = false,
    override val paused: Boolean = false,
) : QueueEntry<DownloadItem> {
    override val downloadId get() = chapterId
    override fun withStatus(paused: Boolean, error: String?) = copy(paused = paused, error = error)
}

internal fun restoreChapters(items: List<DownloadItem>, completed: (DownloadItem) -> Boolean) =
    items.distinctBy { it.chapterId }.filterNot(completed).map { it.copy(error = null) }

/** Detach under the queue lock, then a later enqueue can safely reuse the original path. */
internal fun detachPartial(dir: File, queued: Boolean): File? {
    if (queued || !dir.isDirectory || File(dir, ".done").exists()) return null
    return File(dir.parentFile, "${dir.name}.${java.util.UUID.randomUUID()}$DETACHED").takeIf { dir.renameTo(it) }
}

/** Moves a finished chapter out of the way at once; deleting its files can then take its time. Null if it had to go here. */
internal fun detachFinished(dir: File): File? =
    File(dir.parentFile, "${dir.name}.${java.util.UUID.randomUUID()}$DETACHED").takeIf { dir.renameTo(it) }
        ?: null.also { dir.deleteRecursively() }

/** Finished chapters of a series, all or only [ids]. */
internal fun finishedDirs(series: File, ids: Set<Long>?): List<File> =
    series.listFiles().orEmpty().filter { dir ->
        val id = dir.name.toLongOrNull()
        id != null && (ids == null || id in ids) && File(dir, ".done").exists()
    }

/** What finished downloads of a series take on the phone. */
data class SeriesFiles(val count: Int, val bytes: Long)

/** Finished chapters on disk with their size, by series. Also those the source no longer lists. */
internal fun chaptersOnDisk(root: File): Map<Long, Map<Long, Long>> =
    root.listFiles().orEmpty().mapNotNull { series ->
        val id = series.name.toLongOrNull() ?: return@mapNotNull null
        finishedChapters(series).takeIf { it.isNotEmpty() }?.let { id to it }
    }.toMap()

private fun finishedChapters(series: File): Map<Long, Long> =
    finishedDirs(series, null).associate { dir -> dir.name.toLong() to dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

private const val DETACHED = ".cancelled"

/** Detached folders left behind when the app was closed before they were deleted. */
internal fun deleteDetached(root: File) {
    root.listFiles()?.forEach { series ->
        series.listFiles()?.filter { it.name.endsWith(DETACHED) }?.forEach { it.deleteRecursively() }
    }
}

internal data class DownloadProgressSummary(
    val activeCount: Int,
    val singleTitle: String?,
    val singleChapter: String?,
    val singleDone: Int,
    val singleTotal: Int,
    val percent: Int?,
    val actions: PauseActions,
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
        if (!item.canRun || item.chapterId in active) continue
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
internal fun summarizeActive(activeItems: List<DownloadItem>, runnable: Int = activeItems.size): DownloadProgressSummary? {
    if (activeItems.isEmpty()) return null
    if (activeItems.size == 1) {
        val item = activeItems[0]
        return DownloadProgressSummary(
            activeCount = 1,
            actions = pauseActions(listOf(item.chapterId), runnable),
            singleTitle = item.mangaTitle.takeUnless { item.discreet },
            singleChapter = item.chapterName.takeUnless { item.discreet },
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
        actions = pauseActions(activeItems.map { it.chapterId }, runnable),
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

/** Reader pages older than this are fetched again: the site may have replaced the chapter since. */
private const val REUSE_WITHIN_MS = 24 * 60 * 60_000L

/**
 * An extension's own time limit running out looks like a cancelled download: without this the chapter
 * would stay in the queue without an error and be started again at once, forever.
 */
internal suspend fun <T> timeoutsAsErrors(block: suspend () -> T): T = try {
    block()
} catch (e: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    throw java.io.IOException("Timed out", e)
}

/**
 * Copies into [to] the pages of [count] that the reader saved in [from] a short while ago, if it was
 * reading this same list of pages ([signature]) and not an earlier version of the chapter.
 */
internal fun reuseReadPages(from: File, to: File, signature: String, count: Int, now: Long = System.currentTimeMillis()) {
    val list = File(from, PageLoader.LIST)
    if (runCatching { list.readText() }.getOrNull() != signature) return
    val since = list.lastModified()
    for (i in 0 until count) {
        val read = File(from, i.toString())
        val page = File(to, i.toString())
        if (page.exists() || read.length() == 0L || read.lastModified() < since || now - read.lastModified() !in 0..REUSE_WITHIN_MS) continue
        val tmp = File(to, "$i.copy")
        try {
            read.copyTo(tmp, overwrite = true)
            if (!moveAtomically(tmp, page)) tmp.delete()
        } catch (_: java.io.IOException) {
            // The reader's cache may be cleared at any time: the page is downloaded.
            tmp.delete()
        }
    }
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
    private val draining = Mutex()
    private val activeJobs = HashMap<Long, Job>()
    private val queueChanged = Channel<Unit>(Channel.CONFLATED)

    private val _queue = MutableStateFlow(loadQueue())
    private val control = QueueControl(prefs.getBoolean(QueueControl.HOLD, false)).also { it.savedHold(_queue.value) }
    val queue: StateFlow<List<DownloadItem>> = _queue.asStateFlow()

    private val _downloaded = MutableStateFlow(scan())
    /** Ids of chapters fully downloaded. */
    val downloaded: StateFlow<Set<Long>> = _downloaded.asStateFlow()

    init {
        (context.applicationContext as SumikaApplication).appScope.launch(Dispatchers.IO) { deleteDetached(root) }
    }

    fun chapterDir(mangaId: Long, chapterId: Long) = File(root, "$mangaId/$chapterId")

    /** Page count of a downloaded chapter, or null if it is not (fully) downloaded. */
    fun pageCount(mangaId: Long, chapterId: Long): Int? =
        File(chapterDir(mangaId, chapterId), DONE).takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()

    fun enqueue(items: List<DownloadItem>, automatic: Boolean = false) {
        if (items.isEmpty()) return
        synchronized(queueLock) {
            val current = _queue.value
            val updated = control.enqueue(current, items, _downloaded.value, automatic)
            if (updated == current) return
            if (!automatic && current.indices.any { current[it].paused && !updated[it].paused }) {
                DownloadKind.MANGA.dismissPaused(context)
            }
            _queue.value = updated
            saveQueue()
        }
        queueChanged.trySend(Unit)
        start()
    }

    fun pause(chapterId: Long) = setPaused(chapterId, true)
    fun resume(chapterId: Long) = setPaused(chapterId, false)
    fun pauseAll() = setPaused(null, true)
    fun resumeAll() = setPaused(null, false)

    internal fun setPaused(id: Long?, paused: Boolean): Boolean {
        synchronized(queueLock) {
            val current = _queue.value
            val held = control.savedHold(current)
            val updated = control.pause(current, id, paused)
            if (updated == current && held == control.savedHold(updated)) return false
            _queue.value = updated
            if (paused) {
                activeJobs.filterKeys { id == null || id == it }.values.toList().forEach { it.cancel() }
            } else {
                DownloadKind.MANGA.dismissPaused(context)
            }
            saveQueue()
        }
        queueChanged.trySend(Unit)
        if (paused) cancelIfIdle() else start()
        return true
    }

    fun retry(chapterId: Long) = retryFailedItems(chapterId)
    fun retryAll() = retryFailedItems(null)

    private fun retryFailedItems(id: Long?) {
        synchronized(queueLock) {
            val updated = _queue.value.retryFailed(id)
            if (updated == _queue.value) return
            _queue.value = updated
            DownloadKind.MANGA.dismissPaused(context)
            saveQueue()
        }
        queueChanged.trySend(Unit)
        start()
    }

    fun cancel(chapterId: Long) = removeQueued { it.chapterId == chapterId }
    fun clearQueue() = removeQueued { true }

    private fun removeQueued(which: (DownloadItem) -> Boolean) {
        val removed = synchronized(queueLock) {
            val (removed, kept) = _queue.value.partition(which)
            if (removed.isEmpty()) return
            _queue.value = kept
            saveQueue()
            DownloadKind.MANGA.dismissPaused(context)
            removed.map { it to activeJobs[it.chapterId]?.also { job -> job.cancel() } }
        }
        queueChanged.trySend(Unit)
        cancelIfIdle()
        (context.applicationContext as SumikaApplication).appScope.launch(Dispatchers.IO) {
            for ((item, job) in removed) {
                job?.join()
                synchronized(queueLock) {
                    detachPartial(chapterDir(item.mangaId, item.chapterId), _queue.value.any { it.chapterId == item.chapterId })
                }?.deleteRecursively()
            }
        }
    }

    private fun cancelIfIdle() {
        if (!_queue.value.hasRunnable()) {
            UniqueWork.cancel(context, DownloadKind.MANGA, stillNeeded = { _queue.value.hasRunnable() })
        }
    }

    fun delete(mangaId: Long, chapterId: Long) {
        if (_queue.value.any { it.chapterId == chapterId }) {
            cancel(chapterId)
            return
        }
        chapterDir(mangaId, chapterId).deleteRecursively()
        _downloaded.update { it - chapterId }
    }

    /** Deletes the finished chapters [ids] of a series; its queue goes on. */
    fun deleteFinished(mangaId: Long, ids: Set<Long>) {
        (context.applicationContext as SumikaApplication).appScope.launch(Dispatchers.IO) {
            takeFinished(mangaId, ids).forEach { it.deleteRecursively() }
        }
    }

    /** Deletes every chapter of a series, also those still in the queue or no longer listed by the source. */
    fun deleteSeries(mangaId: Long) {
        (context.applicationContext as SumikaApplication).appScope.launch(Dispatchers.IO) {
            removeQueued { it.mangaId == mangaId }
            takeFinished(mangaId, null).forEach { it.deleteRecursively() }
        }
    }

    /** Gone from the disk before it can be queued again; what could not be deleted stays listed. */
    private fun takeFinished(mangaId: Long, ids: Set<Long>?): List<File> = synchronized(queueLock) {
        val dirs = finishedDirs(File(root, "$mangaId"), ids)
        val detached = dirs.mapNotNull(::detachFinished)
        val gone = dirs.filterNot { File(it, DONE).exists() }.mapTo(HashSet()) { it.name.toLong() }
        _downloaded.update { it - gone }
        detached
    }

    /** Finished chapters of every series, with their size. Reads the disk: not on the main thread. */
    fun onDisk(): Map<Long, Map<Long, Long>> = chaptersOnDisk(root)

    /** Finished chapters of one series. Reads the disk: not on the main thread. */
    fun seriesFiles(mangaId: Long): SeriesFiles =
        finishedChapters(File(root, "$mangaId")).let { SeriesFiles(it.size, it.values.sum()) }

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
        if (!_queue.value.hasRunnable()) return
        // A waiting job is replaced so it always uses the current "Only on Wi-Fi" setting.
        UniqueWork.enqueue(
            context = context,
            kind = DownloadKind.MANGA,
            unmeteredOnly = AppPrefs.downloadWifiOnly(context),
            restartRunning = restartRunning,
            stillNeeded = { _queue.value.hasRunnable() },
        ) {
            OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(downloadConstraints(AppPrefs.downloadWifiOnly(context)))
                // Linear: after a few hours without a connection it must not take hours more to notice it is back.
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30L, TimeUnit.SECONDS)
                .build()
        }
    }

    /** Not named in the notification: asked while downloading, since a series may be hidden while it waits. */
    @Volatile private var hiddenNow: Set<Long> = emptySet()

    /**
     * Drains all pending chapters respecting [parallelLimit], [MAX_CHAPTERS_PER_SOURCE], and
     * a global concurrent page cap ([MAX_GLOBAL_PAGE_DOWNLOADS]). Failed chapters get one
     * automatic retry later in the same run before being marked with their error.
     *
     * Returns true if it stopped because the internet connection is gone: the chapters stay in the
     * queue, without an error, for when it is back.
     */
    internal suspend fun drainQueue(
        parallelLimit: () -> Int,
        onProgress: suspend (DownloadProgressSummary?) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        // Two jobs may overlap for a moment while one takes over from the other.
        draining.withLock { coroutineScope {
            val offline = AtomicBoolean(false)
            val app = context.applicationContext as SumikaApplication
            val sourceCache = HashMap<Long, Long>()
            val activeSources = LinkedHashMap<Long, Long>()
            val retriedChapters = HashSet<Long>()
            val retryNotBefore = HashMap<Long, Long>()
            val globalPageLimiter = Semaphore(MAX_GLOBAL_PAGE_DOWNLOADS)
            val progressTrigger = Channel<Unit>(Channel.CONFLATED)
            hiddenNow = AutoDownload.hiddenManga(app.library.db)

            fun currentSummary(): DownloadProgressSummary? {
                val orderedIds = synchronized(queueLock) { activeSources.keys.filter { activeJobs[it]?.isActive == true } }
                if (orderedIds.isEmpty()) return null
                val byId = _queue.value.filter { it.canRun }.associateBy { it.chapterId }
                val items = orderedIds.mapNotNull { byId[it] }.map { if (it.mangaId in hiddenNow) it.copy(discreet = true) else it }
                return summarizeActive(items, byId.size)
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
                    currentCoroutineContext().ensureActive()
                    val now = SystemClock.elapsedRealtime()
                    val pending = synchronized(queueLock) {
                        _queue.value.filter { it.canRun && (retryNotBefore[it.chapterId] ?: 0L) <= now }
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

                    val toStart = if (offline.get()) emptyList() else synchronized(queueLock) {
                        val runnable = _queue.value.filter { it.canRun }.mapTo(HashSet()) { it.chapterId }
                        selectNextChapters(
                            queue = resolvedQueue.filter { it.chapterId in runnable },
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
                        val job = launch(start = CoroutineStart.LAZY) {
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
                                onOffline = { offline.set(true) },
                                onCompleted = {
                                    synchronized(queueLock) {
                                        retriedChapters.remove(item.chapterId)
                                        retryNotBefore.remove(item.chapterId)
                                    }
                                },
                            ) { progressTrigger.trySend(Unit) }
                        }
                        // A lazy job can be cancelled before its body (and its finally) ever runs.
                        job.invokeOnCompletion {
                            synchronized(queueLock) {
                                activeSources.remove(item.chapterId)
                                activeJobs.remove(item.chapterId)
                            }
                            progressTrigger.trySend(Unit)
                            queueChanged.trySend(Unit)
                        }
                        synchronized(queueLock) {
                            if (!job.isCancelled && _queue.value.any { it.chapterId == item.chapterId && it.canRun }) {
                                activeJobs[item.chapterId] = job
                                job.start()
                            } else job.cancel()
                        }
                    }
                    progressTrigger.trySend(Unit)
                    val idle = synchronized(queueLock) { activeSources.isEmpty() }
                    if (idle && (offline.get() || !_queue.value.hasRunnable())) break
                    val nextRetryAt = synchronized(queueLock) {
                        _queue.value.asSequence().filter { it.canRun }
                            .mapNotNull { retryNotBefore[it.chapterId] }
                            .filter { it > now }.minOrNull()
                    }
                    if (nextRetryAt != null) {
                        // A retry can become ready while another chapter is still downloading.
                        val waitMs = nextRetryAt - SystemClock.elapsedRealtime()
                        if (waitMs > 0L) withTimeoutOrNull(waitMs) { queueChanged.receive() }
                    } else if (!idle) {
                        queueChanged.receive()
                    }
                }
            } finally {
                progressTrigger.close()
                reporter.cancelAndJoin()
            }
            offline.get()
        } }
    }

    /** Downloads all missing/invalid pages of a single chapter in parallel with validation and retries. */
    private suspend fun downloadChapter(
        item: DownloadItem,
        globalPageLimiter: Semaphore,
        canAutoRetry: () -> Boolean,
        onAutoRetryScheduled: () -> Unit,
        onOffline: () -> Unit,
        onCompleted: () -> Unit,
        onProgressTick: () -> Unit,
    ) {
        val app = context.applicationContext as SumikaApplication
        val attempt = currentCoroutineContext()[Job]!!
        val startedAt = SystemClock.elapsedRealtime()
        try {
            hiddenNow = AutoDownload.hiddenManga(app.library.db)
            val chapter = app.library.chapter(item.chapterId) ?: throw PermanentChapterError("Chapter not found")
            val manga = app.library.mangaOnce(item.mangaId) ?: throw PermanentChapterError("Series not found")
            val any = app.library.source(manga.source)
            if (any is io.github.cascodombra.sumika.local.LocalSource) {
                throw PermanentChapterError("Local files are already on the device")
            }
            val source = any as? HttpSource
                ?: throw PermanentChapterError("The extension for this series is not installed")
            val pages = timeoutsAsErrors { app.library.pages(chapter, manga) }
            if (pages.isEmpty()) throw PermanentChapterError("No pages")
            val dir = chapterDir(item.mangaId, item.chapterId).apply { mkdirs() }
            // Pages just read need not be downloaded a second time (they are checked like the others below).
            reuseReadPages(PageLoader.existingChapterDir(context.cacheDir, item.chapterId), dir, PageLoader.signature(pages), pages.size)
            var initialProgress = true
            val stats = downloadChapterPages(
                dir = dir,
                pageCount = pages.size,
                initialImageUrl = { i -> pages[i].imageUrl },
                resolveImageUrl = { i -> timeoutsAsErrors { source.getImageUrl(pages[i]) }.also { pages[i].imageUrl = it } },
                fetchImage = { i, url, onStream ->
                    pages[i].imageUrl = url
                    timeoutsAsErrors { source.getImage(pages[i], existingSize = 0L) }.use { response ->
                        onStream(response.body.byteStream())
                    }
                },
                validator = { file -> validateImageFile(file, ::decodeImageBoundsValid) },
                globalLimiter = globalPageLimiter,
                maxPagesPerChapter = MAX_PAGES_PER_CHAPTER,
                isCancelled = { _queue.value.none { it.chapterId == item.chapterId && it.canRun } },
                onProgress = { done, total ->
                    synchronized(queueLock) {
                        if (!attempt.isActive) return@synchronized
                        _queue.value = _queue.value.map {
                            if (it.chapterId == item.chapterId) {
                                val nextDone = if (initialProgress) done else maxOf(it.done, done)
                                it.copy(done = nextDone, total = total)
                            } else it
                        }
                        initialProgress = false
                    }
                    onProgressTick()
                },
            )
            attempt.ensureActive()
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
                attempt.ensureActive()
                File(dir, DONE).writeText(pages.size.toString())
                _downloaded.update { it + item.chapterId }
                _queue.update { q -> q.filter { it.chapterId != item.chapterId } }
                onCompleted()
                saveQueue()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // The queue may already say "resume" by the time the old socket fails.
            attempt.ensureActive()
            if (e !is PermanentChapterError && !hasInternet(context)) {
                // Not the chapter's fault: it stays in the queue as it is, with the pages it already has.
                synchronized(queueLock) {
                    attempt.ensureActive()
                    onOffline()
                }
                return
            }
            val errorMsg = when (e) {
                is PermanentChapterError -> e.message ?: "Download failed"
                is ChapterDownloadException -> e.message ?: "Download failed"
                else -> generateSequence(e) { it.cause }.last().message?.takeIf { it.isNotBlank() }
                    ?: e.javaClass.simpleName
            }
            if (e !is PermanentChapterError && SiteCheck.find(errorMsg) == null && canAutoRetry()) {
                // Retry once later in the same run, keeping valid pages already on disk.
                synchronized(queueLock) {
                    attempt.ensureActive()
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
                    attempt.ensureActive()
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
            ?.let { items -> restoreChapters(items) { pageCount(it.mangaId, it.chapterId) != null } }.orEmpty()

    private fun queueEdit() = prefs.edit()
        .putString(KEY, json.encodeToString(_queue.value))
        .putBoolean(QueueControl.HOLD, control.savedHold(_queue.value))

    private fun saveQueue() = queueEdit().apply()

    internal fun saveNow() {
        synchronized(queueLock) { queueEdit().commit() }
    }

    companion object {
        private const val TAG = "Downloads"
        private const val KEY = "queue"
        private const val DONE = ".done"
        private const val PROGRESS_INTERVAL_MS = 1000L
    }
}

/** Drains the download queue in the foreground, with a throttled progress notification. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val run = MangaDownloadRun(context)

    override suspend fun doWork(): Result = try {
        run.drain { tryForeground(it, DownloadKind.MANGA.resumeTap) }
        run.saveNow()
        if (run.hasPending()) Result.retry() else Result.success()
    } catch (_: ForegroundRefused) {
        if (run.hasPending()) Result.retry() else Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = run.firstNotification()
}

/** One pass over the manga queue with its notification, whatever kind of Android job it runs in. */
internal class MangaDownloadRun(private val context: Context) : DownloadRun {
    private data class RenderedNotification(
        val title: String,
        val text: String?,
        val max: Int,
        val progress: Int,
        val indeterminate: Boolean,
        val actions: PauseActions = PauseActions(),
    )

    private val app get() = context.applicationContext as SumikaApplication

    override fun hasPending(): Boolean = app.downloads.queue.value.hasRunnable()

    override fun firstNotification(): ForegroundInfo = info(render(null))

    override fun saveNow() = app.downloads.saveNow()

    override suspend fun drain(show: suspend (ForegroundInfo) -> Unit): Boolean {
        // A follower job chained while the previous one was finishing may find nothing left to do:
        // leave at once without posting a foreground notification.
        if (!hasPending()) return false
        var lastRendered = render(null)
        show(info(lastRendered))
        // This job may be what started the app: without this, series look like their extension is missing.
        app.extensions.awaitLoaded()
        return app.downloads.drainQueue(
            parallelLimit = { AppPrefs.downloadParallel(context) },
        ) { summary ->
            val rendered = render(summary)
            if (rendered != lastRendered) {
                lastRendered = rendered
                show(info(rendered))
            }
        }
    }

    private fun render(summary: DownloadProgressSummary?): RenderedNotification = when {
        summary == null -> RenderedNotification(
            title = context.getString(R.string.downloads_title),
            text = null,
            max = 0,
            progress = 0,
            indeterminate = true,
        )
        summary.activeCount == 1 -> RenderedNotification(
            actions = summary.actions,
            title = summary.singleTitle ?: context.getString(R.string.downloads_title),
            text = listOfNotNull(summary.singleChapter, if (summary.singleTotal > 0) "${summary.singleDone}/${summary.singleTotal}" else null)
                .joinToString(" · ").ifEmpty { null },
            max = summary.singleTotal,
            progress = summary.singleDone,
            indeterminate = summary.singleTotal <= 0,
        )
        else -> {
            val pct = summary.percent
            RenderedNotification(
                actions = summary.actions,
                title = context.getString(R.string.downloads_title),
                text = if (pct != null) {
                    context.resources.getQuantityString(R.plurals.download_active, summary.activeCount, summary.activeCount, pct)
                } else {
                    context.resources.getQuantityString(R.plurals.download_active_count, summary.activeCount, summary.activeCount)
                },
                max = 100,
                progress = pct ?: 0,
                indeterminate = pct == null,
            )
        }
    }

    private fun info(rendered: RenderedNotification): ForegroundInfo {
        UpdateWorker.ensureChannel(context)
        val n = NotificationCompat.Builder(context, UpdateWorker.CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(rendered.title)
            .setContentText(rendered.text)
            .setProgress(rendered.max, rendered.progress, rendered.indeterminate)
            .addPauseActions(context, DownloadKind.MANGA, rendered.actions)
            .setOngoing(true)
            .setSilent(true)
            .hideTitlesWhenLocked(context, context.getString(R.string.downloads_title))
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    private companion object {
        const val NOTIFICATION_ID = 1002
    }
}
