package io.github.cascodombra.sumika.anime.download

import eu.kanade.tachiyomi.network.SiteCheckException
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.common.util.Util
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.drm.DrmSession
import androidx.media3.exoplayer.drm.UnsupportedDrmException
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.BuildConfig
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.anime.VideoOption
import io.github.cascodombra.sumika.data.MissingSourceException
import io.github.cascodombra.sumika.download.hasRunnable
import io.github.cascodombra.sumika.work.DownloadKind
import io.github.cascodombra.sumika.work.PauseActions
import io.github.cascodombra.sumika.work.pauseActions
import io.github.cascodombra.sumika.work.dismissPaused
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/** Summary passed to [AnimeDownloadWorker] to update the foreground progress notification. */
internal data class DownloadProgressSummary(
    val animeTitle: String,
    val episodeName: String,
    val progress: Int,
    val activeCount: Int,
    val actions: PauseActions,
)

/** After a restart a paused download has no in-memory DownloadRequest. */
internal fun removeEpisodeRanges(id: Long, keys: Set<String>, remove: (String) -> Unit): Int {
    val prefix = episodeCacheKeyPrefix(id)
    return keys.filter { it.startsWith(prefix) }.count { runCatching { remove(it) }.isSuccess }
}

internal fun episodeCacheKeyPrefix(episodeId: Long): String = "ep$episodeId|"

internal fun episodeCacheKey(episodeId: Long, baseKey: String): String =
    episodeCacheKeyPrefix(episodeId) + baseKey

/**
 * Prefixes every Media3 download cache key with `"ep<episodeId>|"` so episodes sharing the same
 * media URL never share or delete each other's cached data.
 */
@OptIn(UnstableApi::class)
internal fun episodeCacheKeyFactory(
    episodeId: Long,
    delegate: CacheKeyFactory = CacheKeyFactory.DEFAULT,
): CacheKeyFactory = CacheKeyFactory { dataSpec ->
    episodeCacheKey(episodeId, delegate.buildCacheKey(dataSpec))
}

internal fun formatDownloadError(phase: String, detail: String): String =
    "${phase.replaceFirstChar { it.uppercase() }}: $detail"

internal val DOWNLOAD_RETRY_BACKOFFS_MS: LongArray = longArrayOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L)

internal fun isRetryableHttpStatus(statusCode: Int): Boolean =
    statusCode !in 400..499 || statusCode == 408 || statusCode == 429

/**
 * Returns true for transient I/O or HTTP failures (timeouts, socket closed, HTTP 5xx, 408, 429)
 * and false for cancellation, interruption, non-retryable 4xx, DRM, and unsupported/malformed errors.
 */
@OptIn(UnstableApi::class)
internal fun isRetryableDownloadError(error: Throwable): Boolean {
    val visited = HashSet<Throwable>()
    var hasIo = false
    var current: Throwable? = error
    while (current != null && visited.add(current)) {
        when (current) {
            is CancellationException,
            is InterruptedException,
            is SiteCheckException,
            is UnsupportedDrmException,
            is DrmSession.DrmSessionException,
            is ParserException,
            is HttpDataSource.CleartextNotPermittedException,
            is HttpDataSource.InvalidContentTypeException,
            -> return false
            is HttpDataSource.InvalidResponseCodeException -> {
                if (!isRetryableHttpStatus(current.responseCode)) return false
                hasIo = true
            }
            is HttpDataSource.HttpDataSourceException,
            is IOException,
            -> hasIo = true
        }
        current = current.cause
    }
    return hasIo
}

internal class DecodedDataUri(
    val mediaType: String?,
    val bytes: ByteArray,
)

/** Pure Kotlin RFC 2397 `data:` URI parser supporting base64 and percent-encoded payloads. */
internal fun parseDataUri(uri: String): DecodedDataUri {
    if (!uri.startsWith("data:", ignoreCase = true)) {
        throw IllegalArgumentException("Not a data URI")
    }
    val comma = uri.indexOf(',')
    if (comma < 0) {
        throw IllegalArgumentException("Invalid data URI: missing comma")
    }
    val header = uri.substring(5, comma)
    val payload = uri.substring(comma + 1)
    val parts = header.split(';')
    val mediaType = parts.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
    val isBase64 = parts.drop(1).any { it.trim().equals("base64", ignoreCase = true) }
    val bytes = if (isBase64) {
        val text = if ('%' in payload) {
            percentDecodeToBytes(payload).toString(Charsets.UTF_8)
        } else {
            payload
        }
        val compact = buildString(text.length) {
            for (ch in text) {
                if (ch != '\r' && ch != '\n' && ch != ' ' && ch != '\t') append(ch)
            }
        }
        Base64.getDecoder().decode(compact)
    } else {
        percentDecodeToBytes(payload)
    }
    return DecodedDataUri(mediaType = mediaType, bytes = bytes)
}

internal fun decodeDataUri(uri: String): ByteArray = parseDataUri(uri).bytes

private fun percentDecodeToBytes(encoded: String): ByteArray {
    val out = ByteArrayOutputStream(encoded.length)
    var i = 0
    var plainStart = 0
    while (i < encoded.length) {
        if (encoded[i] == '%' && i + 2 < encoded.length) {
            val hi = encoded[i + 1].digitToIntOrNull(16)
            val lo = encoded[i + 2].digitToIntOrNull(16)
            if (hi != null && lo != null) {
                if (i > plainStart) {
                    out.write(encoded.substring(plainStart, i).toByteArray(Charsets.UTF_8))
                }
                out.write((hi shl 4) or lo)
                i += 3
                plainStart = i
                continue
            }
        }
        i++
    }
    if (plainStart < encoded.length) {
        out.write(encoded.substring(plainStart).toByteArray(Charsets.UTF_8))
    }
    return out.toByteArray()
}

internal fun subtitleMimeFromMediaType(mediaType: String?): String = when (mediaType?.trim()?.lowercase()) {
    "application/x-subrip", "application/srt", "text/srt", "text/x-srt" -> MimeTypes.APPLICATION_SUBRIP
    "text/x-ssa", "text/x-ass", "text/ssa", "text/ass", "application/x-ssa" -> MimeTypes.TEXT_SSA
    "application/ttml+xml", "text/ttml", "application/dfxp+xml", "text/xml", "application/xml" -> MimeTypes.APPLICATION_TTML
    else -> MimeTypes.TEXT_VTT
}

internal fun cacheKeyEpisodeId(key: String): Long? {
    if (!key.startsWith("ep")) return null
    val bar = key.indexOf('|')
    if (bar <= 2) return null
    val id = key.substring(2, bar).toLongOrNull() ?: return null
    return if (key.startsWith(episodeCacheKeyPrefix(id))) id else null
}

internal const val CACHE_INDEX_FLUSH_KEY = "__sumika_index_flush__"

internal fun findOrphanCacheKeys(
    cacheKeys: Iterable<String>,
    validEpisodeIds: Set<Long>,
): List<String> = cacheKeys.filter { key ->
    if (key == CACHE_INDEX_FLUSH_KEY) return@filter false
    val epId = cacheKeyEpisodeId(key)
    epId == null || epId !in validEpisodeIds
}

internal fun shouldCleanupCancelledEpisode(
    episodeId: Long,
    validEpisodeIds: Set<Long>,
): Boolean = episodeId !in validEpisodeIds

internal fun shouldCleanupGeneration(
    episodeId: Long,
    cleanupGeneration: Long,
    currentGeneration: Long,
    validEpisodeIds: Set<Long>,
): Boolean = cleanupGeneration == currentGeneration && episodeId !in validEpisodeIds

/**
 * Per-episode generation counter so stale cleanup coroutines from an earlier cancel/delete
 * cannot touch or redundantly sweep a later re-enqueued or cancelled generation.
 */
internal class EpisodeGenerations {
    private val generations = ConcurrentHashMap<Long, Long>()

    fun current(episodeId: Long): Long = generations[episodeId] ?: 0L

    fun next(episodeId: Long): Long = generations.compute(episodeId) { _, value -> (value ?: 0L) + 1L } ?: 1L
}

/**
 * Per-episode coroutine mutex registry so cleanup/delete and download writes for the same episode
 * never overlap, while operations on different episodes proceed concurrently without blocking.
 */
internal class EpisodeLocks {
    private val locks = ConcurrentHashMap<Long, Mutex>()

    suspend fun <T> withLock(episodeId: Long, action: suspend () -> T): T {
        val mutex = locks.computeIfAbsent(episodeId) { Mutex() }
        return mutex.withLock { action() }
    }
}

/**
 * Engine for downloading anime episodes for offline playback.
 *
 * Uses its own [SimpleCache] under `filesDir/anime-downloads/cache` with [NoOpCacheEvictor] so
 * downloaded episodes are never evicted by the streaming cache, bounded multi-threaded segment
 * downloading via [BoundedSegmentExecutor], optional parallel byte-range MP4 downloads with safe
 * single-stream fallback, completion verification before writing metadata, and per-episode
 * isolation so episodes never share mutable state.
 */
@OptIn(UnstableApi::class)
class AnimeDownloads(
    private val context: Context,
    private val engine: AnimeEngine,
) {
    private val root = File(context.filesDir, "anime-downloads")
    private val cacheDir = File(root, "cache")
    private val metaDir = File(root, "meta")
    private val subsDir = File(root, "subs")

    private val json = Json { ignoreUnknownKeys = true }

    private val queueLock = Any()
    private val queueChanged = Channel<Unit>(Channel.CONFLATED)
    private var dbProvider: StandaloneDatabaseProvider? = null
    @Volatile
    private var cache: SimpleCache? = null

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val segmentExecutor = BoundedSegmentExecutor(MAX_TOTAL_SEGMENT_THREADS)
    private val orphanCleanupDone = AtomicBoolean(false)
    private val orphanCleanupRunning = AtomicBoolean(false)
    private val draining = AtomicInteger(0)

    @Volatile
    private var initialized = false

    @Volatile
    private var cleanupJob: Job? = null

    @Volatile
    private var released = false

    private val active = ConcurrentHashMap<Long, ActiveDownload>()
    private val activeJobs = CopyOnWriteArrayList<Job>()
    private val episodeLocks = EpisodeLocks()
    private val episodeGenerations = EpisodeGenerations()
    private val progressByEpisode = ConcurrentHashMap<Long, Int>()
    private val activeTitles = ConcurrentHashMap<Long, Pair<String, String>>()

    private val _queue = MutableStateFlow(AnimeDownloadScheduler.loadQueue(context))
    private val control = AnimeDownloadScheduler.control(context).also { it.savedHold(_queue.value) }
    /** Ordered download queue (with any failure error messages) for the Downloads UI. */
    val queue: StateFlow<List<QueuedEpisode>> = _queue.asStateFlow()
    private val _metas = MutableStateFlow(scanMeta())
    private val _state = MutableStateFlow(buildState(_queue.value, _metas.value, progressByEpisode))

    /** Current state of every queued or completed episode download, keyed by episodeId. */
    val state: StateFlow<Map<Long, EpisodeDownload>> = _state.asStateFlow()

    init {
        initialized = true
        if (cache != null) {
            maybeCleanupOrphans()
        }
        if (_queue.value.hasRunnable()) {
            start()
        }
    }

    /** Dedicated non-evicting download cache, opened lazily on first use. */
    fun downloadCache(): SimpleCache {
        var openedNow = false
        val result = synchronized(this) {
            check(!released) { "AnimeDownloads has been released" }
            cache ?: run {
                openedNow = true
                cacheDir.mkdirs()
                val provider = dbProvider ?: StandaloneDatabaseProvider(context).also { dbProvider = it }
                SimpleCache(cacheDir, NoOpCacheEvictor(), provider).also { cache = it }
            }
        }
        if (openedNow && initialized) {
            maybeCleanupOrphans()
        }
        return result
    }

    fun isDownloaded(episodeId: Long): Boolean = episodeId in _metas.value

    fun meta(episodeId: Long): EpisodeDownloadMeta? = _metas.value[episodeId]

    fun hasPendingWork(): Boolean = !released && _queue.value.hasRunnable()

    fun downloadedIds(animeId: Long): Flow<Set<Long>> =
        _metas.map { metas ->
            metas.values.filter { it.animeId == animeId }.mapTo(HashSet()) { it.episodeId }
        }.distinctUntilChanged()

    fun totalBytes(): Long = _metas.value.values.sumOf { it.bytes }

    fun enqueue(animeId: Long, episodeIds: List<Long>, discreet: Boolean = false, automatic: Boolean = false) {
        if (episodeIds.isEmpty()) return
        val changed = synchronized(queueLock) {
            val existingIds = _queue.value.mapTo(HashSet()) { it.episodeId }
            val updated = enqueueQueueItems(_queue.value, _metas.value.keys, animeId, episodeIds, discreet, automatic, control)
            if (updated == _queue.value) return@synchronized false
            if (!automatic && _queue.value.indices.any { _queue.value[it].paused && !updated[it].paused }) {
                DownloadKind.ANIME.dismissPaused(context)
            }
            updated.forEach { if (it.episodeId !in existingIds) episodeGenerations.next(it.episodeId) }
            _queue.value = updated
            saveQueueLocked()
            publishStateLocked()
            true
        }
        if (changed) start()
    }

    fun pause(episodeId: Long) = setPaused(episodeId, true)
    fun resume(episodeId: Long) = setPaused(episodeId, false)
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
                active.filterKeys { id == null || id == it }.values.forEach { it.cancelAll() }
            } else {
                DownloadKind.ANIME.dismissPaused(context)
            }
            saveQueueLocked()
            publishStateLocked()
        }
        if (!paused) start() else if (!hasPendingWork()) AnimeDownloadScheduler.cancelWork(context)
        return true
    }

    fun retry(episodeId: Long) {
        val changed = synchronized(queueLock) {
            val updated = clearQueueError(_queue.value, episodeId)
            if (updated == _queue.value) return@synchronized false
            DownloadKind.ANIME.dismissPaused(context)
            episodeGenerations.next(episodeId)
            _queue.value = updated
            saveQueueLocked()
            publishStateLocked()
            true
        }
        if (changed) start()
    }

    fun retryAll() {
        val changed = synchronized(queueLock) {
            val erroredIds = _queue.value.filter { it.error != null }.map { it.episodeId }
            val updated = clearAllQueueErrors(_queue.value)
            if (updated == _queue.value) return@synchronized false
            DownloadKind.ANIME.dismissPaused(context)
            erroredIds.forEach { episodeGenerations.next(it) }
            _queue.value = updated
            saveQueueLocked()
            publishStateLocked()
            true
        }
        if (changed) start()
    }

    fun cancel(episodeId: Long) {
        val (generation, act) = synchronized(queueLock) {
            if (_queue.value.none { it.episodeId == episodeId }) return
            DownloadKind.ANIME.dismissPaused(context)
            _queue.value = _queue.value.filter { it.episodeId != episodeId }
            progressByEpisode.remove(episodeId)
            activeTitles.remove(episodeId)
            val gen = episodeGenerations.next(episodeId)
            saveQueueLocked()
            publishStateLocked()
            gen to active[episodeId]?.also { it.cancelAll() }
        }

        scheduleCancelCleanup(episodeId, act, generation)

        if (!hasPendingWork()) {
            AnimeDownloadScheduler.cancelWork(context)
        }
    }

    fun cancelAll() {
        val idGens = synchronized(queueLock) {
            DownloadKind.ANIME.dismissPaused(context)
            val old = _queue.value.map { it.episodeId }
            _queue.value = emptyList()
            progressByEpisode.clear()
            activeTitles.clear()
            val pairs = old.map { id ->
                Triple(id, active[id]?.also { it.cancelAll() }, episodeGenerations.next(id))
            }
            saveQueueLocked()
            publishStateLocked()
            pairs
        }
        AnimeDownloadScheduler.cancelWork(context)
        idGens.forEach { (id, act, gen) ->
            scheduleCancelCleanup(id, act, gen)
        }
    }

    private fun scheduleCancelCleanup(episodeId: Long, act: ActiveDownload?, generation: Long) {
        val initialRequests = act?.requests?.toList().orEmpty()
        if (released) return
        cleanupScope.launch {
            // Wait until the cancelled episode coroutine (and SegmentDownloader's active
            // segment runnables) have completely stopped so late writes cannot survive cleanup.
            act?.job?.join()
            // Fast-path: if the episode was already re-enqueued, completed, or superseded, skip.
            if (!canCleanupGeneration(episodeId, generation)) return@launch
            val finalRequests = (initialRequests + act?.requests?.toList().orEmpty()).distinctBy { it.id }
            episodeLocks.withLock(episodeId) {
                if (!canCleanupGeneration(episodeId, generation)) return@withLock
                cleanupPartialFiles(episodeId, finalRequests)
            }
        }
    }

    fun delete(episodeIds: List<Long>) {
        if (episodeIds.isEmpty()) return
        val toDelete = episodeIds.distinct()
        val removedMetas = LinkedHashMap<Long, EpisodeDownloadMeta?>()
        val generations = LinkedHashMap<Long, Long>()
        val activeToCancel = LinkedHashMap<Long, ActiveDownload?>()
        synchronized(queueLock) {
            // Deleting a finished episode says nothing about the queue: its notice stays.
            if (_queue.value.any { it.episodeId in toDelete }) DownloadKind.ANIME.dismissPaused(context)
            toDelete.forEach { episodeId ->
                activeToCancel[episodeId] = active[episodeId]?.also { it.cancelAll() }
                _queue.value = _queue.value.filter { it.episodeId != episodeId }
                progressByEpisode.remove(episodeId)
                activeTitles.remove(episodeId)
                removedMetas[episodeId] = _metas.value[episodeId] ?: readMetaFile(episodeId)
                generations[episodeId] = episodeGenerations.next(episodeId)
                // Remove metadata synchronously before returning so immediate close/restart cannot
                // resurrect a deleted download and rapid re-enqueue never sees stale meta on disk.
                metaFile(context, episodeId).delete()
                tempMetaFile(episodeId).delete()
            }
            _metas.value = _metas.value - toDelete.toSet()
            saveQueueLocked()
            publishStateLocked()
        }
        if (!hasPendingWork()) {
            AnimeDownloadScheduler.cancelWork(context)
        }
        if (released) return
        toDelete.forEach { episodeId ->
            val act = activeToCancel[episodeId]
            val initialRequests = act?.requests?.toList().orEmpty()
            val knownMeta = removedMetas[episodeId]
            val generation = generations[episodeId] ?: return@forEach
            cleanupScope.launch {
                act?.job?.join()
                if (!canCleanupGeneration(episodeId, generation)) return@launch
                episodeLocks.withLock(episodeId) {
                    if (!canCleanupGeneration(episodeId, generation)) return@withLock
                    val finalRequests = (initialRequests + act?.requests?.toList().orEmpty()).distinctBy { it.id }
                    if (knownMeta != null) {
                        removeFromCache(knownMeta)
                    }
                    cleanupPartialFiles(episodeId, finalRequests)
                }
            }
        }
    }

    /** Finished episodes of a series and the space they take. */
    fun seriesFiles(animeId: Long): io.github.cascodombra.sumika.download.SeriesFiles =
        _metas.value.values.filter { it.animeId == animeId }
            .let { io.github.cascodombra.sumika.download.SeriesFiles(it.size, it.sumOf { m -> m.bytes }) }

    fun deleteAnime(animeId: Long) {
        val (queuedIds, doneIds) = synchronized(queueLock) {
            _queue.value.filter { it.animeId == animeId }.map { it.episodeId } to
                _metas.value.values.filter { it.animeId == animeId }.map { it.episodeId }
        }
        delete(queuedIds + doneIds)
    }

    /** Enqueues the unique WorkManager job if there are pending items without errors. */
    fun start() {
        if (!hasPendingWork()) return
        AnimeDownloadScheduler.enqueueWork(context)
    }

    /**
     * Drains all pending (non-errored) items in the queue using up to [parallel] concurrent
     * workers. Called by [AnimeDownloadRun]. Returns true if it stopped because the internet connection
     * is gone: the episodes stay in the queue, without an error, for when it is back.
     */
    internal suspend fun drainQueue(
        parallel: Int,
        onProgress: suspend (DownloadProgressSummary?) -> Unit,
    // Two jobs may overlap for a moment while one takes over from the other.
    ): Boolean = oneDrain.withLock { coroutineScope {
        val offline = java.util.concurrent.atomic.AtomicBoolean(false)
        val progressTrigger = Channel<Unit>(Channel.CONFLATED)

        fun buildSummary(): DownloadProgressSummary? {
            val pending = _queue.value.filter { it.canRun }
            val items = pending.filter { active[it.episodeId]?.job?.isActive == true }
            if (items.isEmpty()) return null
            val avg = items.map { progressByEpisode[it.episodeId] ?: it.progress }.average().toInt().coerceIn(0, 100)
            val singleId = items.singleOrNull()?.episodeId
            val title = singleId?.let { activeTitles[it] }
            return DownloadProgressSummary(
                title?.first ?: context.getString(R.string.anime_downloads_title), title?.second.orEmpty(), avg, items.size,
                pauseActions(items.map { it.episodeId }, pending.size),
            )
        }

        val reporter = launch {
            var lastSent: DownloadProgressSummary? = null
            var lastSentAt = 0L
            for (@Suppress("UNUSED_VARIABLE") unit in progressTrigger) {
                val summary = buildSummary()
                if (summary != lastSent) {
                    val waitMs = PROGRESS_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastSentAt)
                    if (lastSentAt > 0L && waitMs > 0L) delay(waitMs)
                    val latest = buildSummary()
                    if (latest != lastSent) {
                        lastSent = latest
                        lastSentAt = SystemClock.elapsedRealtime()
                        onProgress(latest)
                    }
                }
            }
        }

        draining.incrementAndGet()
        val drain = currentCoroutineContext().job
        activeJobs.add(drain)
        try {
            drainEpisodes(parallel, queueChanged, candidates = {
                progressTrigger.trySend(Unit)
                if (released || offline.get()) emptyList() else _queue.value
            }) { next ->
                val attempt = ActiveDownload(currentCoroutineContext().job)
                synchronized(queueLock) {
                    if (released || _queue.value.none { it.episodeId == next.episodeId && it.canRun }) return@drainEpisodes
                    active[next.episodeId] = attempt
                }
                progressTrigger.trySend(Unit)
                try {
                    episodeLocks.withLock(next.episodeId) {
                        ensureStillQueued(next.episodeId)
                        downloadEpisode(next, attempt, onOffline = { offline.set(true) }) {
                            progressTrigger.trySend(Unit)
                        }
                    }
                } finally {
                    active.remove(next.episodeId, attempt)
                    activeTitles.remove(next.episodeId)
                    progressTrigger.trySend(Unit)
                }
            }
        } finally {
            withContext(NonCancellable) {
                activeJobs.remove(drain)
                progressTrigger.close()
                reporter.cancelAndJoin()
                val last = draining.decrementAndGet() == 0
                if (last && cache != null) maybeCleanupOrphans()
            }
        }
        offline.get()
    } }

    private suspend fun downloadEpisode(
        item: QueuedEpisode,
        activeDownload: ActiveDownload,
        onOffline: () -> Unit,
        onProgressTick: () -> Unit,
    ) {
        val episodeId = item.episodeId
        val startedAtMs = SystemClock.elapsedRealtime()
        var lastReportedPct = item.progress
        var phase = "resolve video"
        var currentUrl: String? = null
        var urlRefreshes = 0
        val failedUrls = HashSet<String>()
        var downloadMode = "unknown"

        fun reportPct(pct: Int) {
            val clamped = pct.coerceIn(0, 100)
            if (clamped > lastReportedPct) {
                lastReportedPct = clamped
                updateProgress(episodeId, clamped)
                onProgressTick()
            }
        }

        try {
            val episode = engine.library.episode(episodeId) ?: error("Episode not found")
            val anime = engine.library.animeOnce(item.animeId) ?: error("Anime not found")
            // Asked now: it may have been hidden while it waited.
            val discreet = item.discreet || item.animeId in io.github.cascodombra.sumika.download.AutoDownload.hiddenAnime((context.applicationContext as io.github.cascodombra.sumika.SumikaApplication).library.db)
            activeTitles[episodeId] = if (discreet) context.getString(R.string.anime_downloads_title) to "" else anime.title to episode.name
            onProgressTick()

            val source = engine.library.source(anime.source) ?: throw MissingSourceException()
            val rawClient = (source as? AnimeHttpSource)?.client ?: SourceRuntime.network.client
            val dlClient = engine.downloadClient(rawClient).forAttempt(activeDownload.job, activeDownload::stopDownloaders)
            val preferredQuality = PlayerSettings.downloadQuality(context)

            while (true) {
                ensureStillQueued(episodeId)
                try {
                    phase = "resolve video"
                    val videos = io.github.cascodombra.sumika.download.timeoutsAsErrors { engine.downloadVideos(episode, anime) }
                    if (videos.isEmpty()) error("No playable video found")

                    val chosen = selectDownloadVideo(videos, preferredQuality, failedUrls)
                    val video = chosen.video
                    currentUrl = video.videoUrl
                    phase = "main video"

                    val headers = video.headers?.toMultimap()?.mapValues { it.value.joinToString(", ") }.orEmpty()
                    val upstream = DefaultDataSource.Factory(
                        context,
                        OkHttpDataSource.Factory(dlClient).setDefaultRequestProperties(headers),
                    )
                    val mime = resolveMimeWithoutExtraProbes(video, dlClient)
                    val uri = Uri.parse(video.videoUrl)
                    val contentType = Util.inferContentTypeForUriAndMimeType(uri, mime)
                    val isAdaptive = contentType == C.CONTENT_TYPE_HLS || contentType == C.CONTENT_TYPE_DASH

                    val mainRequest = if (isAdaptive) {
                        prepareAdaptiveRequestWithRetry(episodeId, uri, mime, upstream, preferredQuality)
                    } else {
                        DownloadRequest.Builder(episodeId.toString(), uri)
                            .setMimeType(mime)
                            .build()
                    }

                    ensureStillQueued(episodeId)
                    val epCache = downloadCache()
                    val keyFactory = episodeCacheKeyFactory(episodeId)
                    val cacheDataSourceFactory = CacheDataSource.Factory()
                        .setCache(epCache)
                        .setCacheKeyFactory(keyFactory)
                        .setUpstreamDataSourceFactory(upstream)
                    val episodeExecutor = segmentExecutor.executorFor(MAX_EPISODE_SEGMENT_THREADS) {
                        released || !isQueued(episodeId)
                    }
                    val downloaderFactory = DefaultDownloaderFactory(cacheDataSourceFactory, episodeExecutor)

                    activeDownload.requests.add(mainRequest)

                    if (isAdaptive) {
                        downloadMode = if (contentType == C.CONTENT_TYPE_HLS) "hls" else "dash"
                        downloadAdaptiveWithVerify(
                            episodeId = episodeId,
                            phase = phase,
                            request = mainRequest,
                            contentType = contentType,
                            cache = epCache,
                            keyFactory = keyFactory,
                            downloaderFactory = downloaderFactory,
                            activeDownload = activeDownload,
                            onPercent = ::reportPct,
                        )
                    } else {
                        downloadMode = downloadProgressiveWithFallback(
                            episodeId = episodeId,
                            phase = phase,
                            request = mainRequest,
                            videoHeaders = video.headers,
                            client = dlClient,
                            cache = epCache,
                            keyFactory = keyFactory,
                            cacheDataSourceFactory = cacheDataSourceFactory,
                            downloaderFactory = downloaderFactory,
                            activeDownload = activeDownload,
                            onPercent = ::reportPct,
                        )
                    }

                    ensureStillQueued(episodeId)

                    // Download external audio tracks into the download cache and verify them.
                    val audioMetas = ArrayList<AudioTrackMeta>()
                    video.audioTracks.filter { it.url.isNotBlank() }.forEachIndexed { index, track ->
                        ensureStillQueued(episodeId)
                        phase = "audio track $index"
                        currentUrl = track.url
                        val audioHint = AnimeEngine.inferMimeHint(track.url)
                        val audioMime = if (!audioHint.needsProbe) {
                            audioHint.mime
                        } else {
                            AnimeEngine.probeStreamMime(track.url, video.headers, dlClient)
                        }
                        val audioUri = Uri.parse(track.url)
                        val audioType = Util.inferContentTypeForUriAndMimeType(audioUri, audioMime)
                        val audioReq = DownloadRequest.Builder("${episodeId}_audio_$index", audioUri)
                            .setMimeType(audioMime)
                            .build()
                        activeDownload.requests.add(audioReq)
                        if (audioType == C.CONTENT_TYPE_HLS || audioType == C.CONTENT_TYPE_DASH) {
                            downloadAdaptiveWithVerify(
                                episodeId = episodeId,
                                phase = phase,
                                request = audioReq,
                                contentType = audioType,
                                cache = epCache,
                                keyFactory = keyFactory,
                                downloaderFactory = downloaderFactory,
                                activeDownload = activeDownload,
                                onPercent = {},
                            )
                        } else {
                            downloadProgressiveSingleAndVerify(
                                episodeId = episodeId,
                                phase = phase,
                                request = audioReq,
                                expectedRangeTotal = null,
                                cache = epCache,
                                keyFactory = keyFactory,
                                downloaderFactory = downloaderFactory,
                                activeDownload = activeDownload,
                                onPercent = {},
                            )
                        }
                        ensureStillQueued(episodeId)
                        audioMetas += AudioTrackMeta(
                            url = track.url,
                            lang = track.lang,
                            mime = audioMime,
                            customCacheKey = audioReq.customCacheKey,
                        )
                    }

                    // Download external subtitle tracks to filesDir/anime-downloads/subs/<episodeId>/<n>.<ext>.
                    val subMetas = downloadSubtitles(episodeId, video, dlClient) { subPhase, subUrl ->
                        phase = subPhase
                        currentUrl = subUrl
                    }
                    val subTotalBytes = subMetas.sumOf { File(it.path).length() }

                    ensureStillQueued(episodeId)
                    phase = "meta write"
                    currentUrl = video.videoUrl
                    // Read exact cached bytes from SimpleCache instead of ProgressNotifier (which is
                    // not synchronized when Media3 downloads segments in parallel).
                    val totalBytes = cachedBytesForEpisode(epCache, episodeId) + subTotalBytes
                    val meta = EpisodeDownloadMeta(
                        episodeId = episodeId,
                        animeId = item.animeId,
                        videoUrl = video.videoUrl,
                        mime = mime,
                        headers = headers,
                        request = DownloadRequestMeta.from(mainRequest),
                        subtitles = subMetas,
                        audioTracks = audioMetas,
                        bytes = totalBytes,
                        completedAt = System.currentTimeMillis(),
                    )
                    synchronized(queueLock) {
                        if (released || !isQueued(episodeId)) throw CancellationException("cancelled")
                        writeMetaAtomically(meta)
                        _metas.value = _metas.value + (episodeId to meta)
                        _queue.value = _queue.value.filter { it.episodeId != episodeId }
                        progressByEpisode.remove(episodeId)
                        saveQueueLocked()
                        publishStateLocked()
                    }
                    if (BuildConfig.DEBUG) {
                        val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
                        Log.d(
                            TAG,
                            "Downloaded ep=$episodeId mode=$downloadMode bytes=$totalBytes elapsedMs=$elapsedMs refreshes=$urlRefreshes subs=${subMetas.size} audio=${audioMetas.size}",
                        )
                    }
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Throwable) {
                    if (released || !isQueued(episodeId)) throw CancellationException("cancelled", e)
                    if (urlRefreshes < MAX_URL_REFRESHES && isUrlExpiredError(e)) {
                        currentUrl?.let { failedUrls.add(it) }
                        urlRefreshes++
                        engine.invalidateVideos(episodeId)
                        Log.i(TAG, "Refreshing expired video URL for ep=$episodeId (attempt $urlRefreshes/$MAX_URL_REFRESHES)")
                        delay(1_000L)
                        continue
                    }
                    throw e
                }
            }
        } catch (e: CancellationException) {
            if (shouldCleanupCancelledEpisode(episodeId, currentValidEpisodeIds())) {
                cleanupPartialFiles(episodeId, activeDownload.requests.toList())
            }
            throw e
        } catch (e: InterruptedException) {
            if (shouldCleanupCancelledEpisode(episodeId, currentValidEpisodeIds())) {
                cleanupPartialFiles(episodeId, activeDownload.requests.toList())
            }
            throw CancellationException("Download interrupted", e)
        } catch (e: Throwable) {
            if (shouldCleanupCancelledEpisode(episodeId, currentValidEpisodeIds())) {
                cleanupPartialFiles(episodeId, activeDownload.requests.toList())
                return
            }
            ensureStillQueued(episodeId)
            cleanupPartialSubtitleParts(episodeId)
            val host = currentUrl?.let { runCatching { Uri.parse(it).host }.getOrNull() }.orEmpty().ifBlank { "unknown" }
            Log.w(TAG, "Download failed ep=$episodeId phase=$phase host=$host", e)
            if (e !is MissingSourceException && !io.github.cascodombra.sumika.net.hasInternet(context)) {
                // Not the episode's fault: it stays in the queue, with what it already has.
                synchronized(queueLock) {
                    ensureStillQueued(episodeId)
                    onOffline()
                }
                return
            }
            val message = friendlyDownloadError(phase, e)
            synchronized(queueLock) {
                ensureStillQueued(episodeId)
                _queue.value = moveFailedToEnd(_queue.value, episodeId, message)
                progressByEpisode.remove(episodeId)
                saveQueueLocked()
                publishStateLocked()
            }
        }
    }

    /** Picks a stream without issuing speculative HTTP probes during candidate ranking. */
    private fun selectDownloadVideo(
        videos: List<VideoOption>,
        preferredQuality: String,
        failedUrls: Set<String>,
    ): VideoOption {
        val eligible = videos.filter { it.video.videoUrl !in failedUrls }.ifEmpty { videos }
        val candidates = eligible.mapIndexed { index, opt ->
            QualityCandidate(
                value = index to opt,
                height = QualitySelector.parseHeight(opt.label, opt.video.resolution),
                bitrate = opt.video.bitrate,
                adaptive = isLikelyAdaptiveCandidate(opt.label, opt.video.videoUrl),
            )
        }
        return QualitySelector.select(candidates, preferredQuality).second
    }

    private suspend fun resolveMimeWithoutExtraProbes(video: Video, client: OkHttpClient): String? {
        val hint = AnimeEngine.inferMimeHint(video.videoUrl)
        if (!hint.needsProbe) return hint.mime
        return AnimeEngine.probeStreamMime(video.videoUrl, video.headers, client)
    }

    private suspend fun prepareAdaptiveRequestWithRetry(
        episodeId: Long,
        uri: Uri,
        mime: String?,
        upstream: DataSource.Factory,
        preferredQuality: String,
    ): DownloadRequest {
        var attempt = 0
        while (true) {
            ensureStillQueued(episodeId)
            try {
                return prepareAdaptiveRequest(episodeId, uri, mime, upstream, preferredQuality)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (released || !isQueued(episodeId)) throw CancellationException("cancelled", e)
                if (attempt >= DOWNLOAD_RETRY_BACKOFFS_MS.size || !isRetryableDownloadError(e)) throw e
                val waitMs = retryDelayMs(attempt, e)
                Log.i(TAG, "Retrying manifest prepare ep=$episodeId attempt=${attempt + 1}/${DOWNLOAD_RETRY_BACKOFFS_MS.size} in ${waitMs}ms")
                attempt++
                delay(waitMs)
            }
        }
    }

    private suspend fun prepareAdaptiveRequest(
        episodeId: Long,
        uri: Uri,
        mime: String?,
        upstream: DataSource.Factory,
        preferredQuality: String,
    ): DownloadRequest {
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .apply { if (mime != null) setMimeType(mime) }
            .build()
        if (mediaItem.localConfiguration?.drmConfiguration != null) {
            error("DRM-protected streams are not supported")
        }
        val baseParams = DownloadHelper.getDefaultTrackSelectorParameters(context)
            .buildUpon()
            .clearVideoSizeConstraints()
            .clearViewportSizeConstraints()
            .build()

        val helper = withContext(Dispatchers.Main) {
            DownloadHelper.Factory()
                .setDataSourceFactory(upstream)
                .setRenderersFactory(DefaultRenderersFactory(context))
                .setTrackSelectionParameters(baseParams)
                .create(mediaItem)
        }
        var releasedHelper = false
        fun releaseHelperOnMain() {
            if (!releasedHelper) {
                releasedHelper = true
                runCatching { helper.release() }
            }
        }

        return try {
            suspendCancellableCoroutine<Unit> { cont ->
                cont.invokeOnCancellation {
                    Handler(Looper.getMainLooper()).post { releaseHelperOnMain() }
                }
                Handler(Looper.getMainLooper()).post {
                    if (!cont.isActive) return@post
                    helper.prepare(object : DownloadHelper.Callback {
                        override fun onPrepared(h: DownloadHelper, tracksInfoAvailable: Boolean) {
                            if (cont.isActive) cont.resume(Unit)
                        }

                        override fun onPrepareError(h: DownloadHelper, e: IOException) {
                            if (cont.isActive) cont.resumeWithException(e)
                        }
                    })
                }
            }
            withContext(Dispatchers.Main) {
                checkNotDrm(helper)
                for (periodIndex in 0 until helper.periodCount) {
                    val tracks = helper.getTracks(periodIndex)
                    val videoCandidates = tracks.groups
                        .filter { it.type == C.TRACK_TYPE_VIDEO }
                        .flatMap { group ->
                            (0 until group.length)
                                .filter { i ->
                                    val format = group.getTrackFormat(i)
                                    format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0
                                }
                                .map { i ->
                                    val format = group.getTrackFormat(i)
                                    val height = format.height.takeIf { it > 0 }
                                        ?: QualitySelector.parseHeight(format.label.orEmpty())
                                    val bitrate = format.bitrate.takeIf { it > 0 }
                                    QualityCandidate(
                                        value = group.mediaTrackGroup to i,
                                        height = height,
                                        bitrate = bitrate,
                                    )
                                }
                        }
                    if (videoCandidates.size > 1) {
                        val (trackGroup, trackIndex) = QualitySelector.select(
                            candidates = videoCandidates,
                            preferredQuality = preferredQuality,
                            preferUnknown = false,
                        )
                        val selectionParams = baseParams.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(trackGroup, trackIndex))
                            .apply {
                                PlayerSettings.audioLanguage(context)?.let { setPreferredAudioLanguage(it) }
                                when (val sub = PlayerSettings.subtitleLanguage(context)) {
                                    null, "off" -> {}
                                    else -> setPreferredTextLanguage(sub)
                                }
                            }
                            .build()
                        helper.replaceTrackSelections(periodIndex, selectionParams)
                    }
                }
                val request = helper.getDownloadRequest(episodeId.toString(), null)
                if (request.keySetId != null) error("DRM-protected streams are not supported")
                request
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                releaseHelperOnMain()
            }
        }
    }

    private fun checkNotDrm(helper: DownloadHelper) {
        val manifest = helper.manifest
        if (manifest is HlsMultivariantPlaylist && manifest.sessionKeyDrmInitData.isNotEmpty()) {
            error("DRM-protected streams are not supported")
        }
        if (manifest is HlsMediaPlaylist && manifest.protectionSchemes != null) {
            error("DRM-protected streams are not supported")
        }
        for (p in 0 until helper.periodCount) {
            val tracks = helper.getTracks(p)
            for (group in tracks.groups) {
                for (i in 0 until group.length) {
                    if (group.getTrackFormat(i).drmInitData != null) {
                        error("DRM-protected streams are not supported")
                    }
                }
            }
        }
    }

    private suspend fun downloadAdaptiveWithVerify(
        episodeId: Long,
        phase: String,
        request: DownloadRequest,
        contentType: Int,
        cache: SimpleCache,
        keyFactory: CacheKeyFactory,
        downloaderFactory: DefaultDownloaderFactory,
        activeDownload: ActiveDownload,
        onPercent: (Int) -> Unit,
    ) {
        var attempt = 0
        while (true) {
            runDownloaderWithRetry(
                episodeId = episodeId,
                phase = phase,
                request = request,
                downloaderFactory = downloaderFactory,
                activeDownload = activeDownload,
            ) { _, _, percentDownloaded ->
                if (percentDownloaded >= 0f) onPercent(percentDownloaded.toInt())
            }
            val check = verifyAdaptiveCompletion(cache, keyFactory, episodeId, request, contentType)
            if (check is CompletionCheck.Ok) return
            val reason = (check as CompletionCheck.Failed).reason
            if (attempt >= MAX_VERIFY_RETRIES) {
                throw IOException(reason)
            }
            attempt++
            Log.i(TAG, "Adaptive verification retry ep=$episodeId phase=$phase attempt=$attempt/$MAX_VERIFY_RETRIES: $reason")
            delay(DOWNLOAD_RETRY_BACKOFFS_MS[attempt - 1])
        }
    }

    private suspend fun downloadProgressiveWithFallback(
        episodeId: Long,
        phase: String,
        request: DownloadRequest,
        videoHeaders: okhttp3.Headers?,
        client: OkHttpClient,
        cache: SimpleCache,
        keyFactory: CacheKeyFactory,
        cacheDataSourceFactory: CacheDataSource.Factory,
        downloaderFactory: DefaultDownloaderFactory,
        activeDownload: ActiveDownload,
        onPercent: (Int) -> Unit,
    ): String {
        val url = request.uri.toString()
        val isHttp = url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
        val rangeTotal = if (isHttp) probeRangeTotalBytes(url, videoHeaders, client) else null
        val chunks = if (rangeTotal != null) planByteChunks(rangeTotal) else emptyList()

        if (rangeTotal != null && chunks.size > 1) {
            val cacheKey = requestCacheKey(keyFactory, request)
            try {
                downloadProgressiveParallel(
                    episodeId = episodeId,
                    phase = phase,
                    request = request,
                    cacheKey = cacheKey,
                    totalBytes = rangeTotal,
                    chunks = chunks,
                    cache = cache,
                    cacheDataSourceFactory = cacheDataSourceFactory,
                    activeDownload = activeDownload,
                    onPercent = onPercent,
                )
                return "mp4-parallel"
            } catch (e: CancellationException) {
                throw e
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Throwable) {
                if (released || !isQueued(episodeId)) throw CancellationException("cancelled", e)
                if (!isRangeFallbackError(e)) throw e
                Log.i(TAG, "Falling back to single stream ep=$episodeId: ${e.message}")
                runCatching { cache.removeResource(cacheKey) }
                downloadProgressiveSingleAndVerify(
                    episodeId = episodeId,
                    phase = phase,
                    request = request,
                    expectedRangeTotal = null,
                    cache = cache,
                    keyFactory = keyFactory,
                    downloaderFactory = downloaderFactory,
                    activeDownload = activeDownload,
                    onPercent = onPercent,
                )
                return "mp4-fallback"
            }
        }

        downloadProgressiveSingleAndVerify(
            episodeId = episodeId,
            phase = phase,
            request = request,
            expectedRangeTotal = rangeTotal,
            cache = cache,
            keyFactory = keyFactory,
            downloaderFactory = downloaderFactory,
            activeDownload = activeDownload,
            onPercent = onPercent,
        )
        return "mp4-single"
    }

    private suspend fun downloadProgressiveParallel(
        episodeId: Long,
        phase: String,
        request: DownloadRequest,
        cacheKey: String,
        totalBytes: Long,
        chunks: List<ByteRange>,
        cache: SimpleCache,
        cacheDataSourceFactory: CacheDataSource.Factory,
        activeDownload: ActiveDownload,
        onPercent: (Int) -> Unit,
    ) = coroutineScope {
        val mediaItem = request.toMediaItem(MediaItem.Builder())
        val directExecutor = Executor { it.run() }
        val chunkProgress = LongArray(chunks.size)
        val chunkLock = Any()
        val attemptDownloaders = CopyOnWriteArrayList<Downloader>()

        fun publishProgress() {
            val sum = synchronized(chunkLock) { chunkProgress.sum() }
            val pct = ((sum.toDouble() / totalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            onPercent(pct)
        }

        val jobs = chunks.mapIndexed { index, range ->
            async(Dispatchers.IO) {
                ensureStillQueued(episodeId)
                val alreadyCached = runCatching { cache.getCachedBytes(cacheKey, range.start, range.length) }.getOrDefault(0L)
                if (alreadyCached == range.length) {
                    synchronized(chunkLock) { chunkProgress[index] = range.length }
                    publishProgress()
                    return@async
                }

                var attempt = 0
                while (true) {
                    ensureStillQueued(episodeId)
                    val downloader = ProgressiveDownloader(
                        mediaItem,
                        cacheDataSourceFactory,
                        directExecutor,
                        range.start,
                        range.length,
                    )
                    attemptDownloaders.add(downloader)
                    activeDownload.downloaders.add(downloader)
                    try {
                        ensureStillQueued(episodeId)
                        downloader.download { _, bytesDownloaded, _ ->
                            if (!isQueued(episodeId) || released) {
                                downloader.cancel()
                                return@download
                            }
                            synchronized(chunkLock) {
                                if (bytesDownloaded > chunkProgress[index]) {
                                    chunkProgress[index] = bytesDownloaded.coerceAtMost(range.length)
                                }
                            }
                            publishProgress()
                        }
                        ensureStillQueued(episodeId)
                        val chunkBytes = runCatching { cache.getCachedBytes(cacheKey, range.start, range.length) }.getOrDefault(0L)
                        if (chunkBytes != range.length) {
                            throw RangeMismatchException("Chunk $index incomplete ($chunkBytes/${range.length} bytes)")
                        }
                        synchronized(chunkLock) { chunkProgress[index] = range.length }
                        publishProgress()
                        return@async
                    } catch (e: Throwable) {
                        if (released || !isQueued(episodeId)) throw CancellationException("cancelled", e)
                        if (isRangeFallbackError(e)) throw e
                        if (attempt >= DOWNLOAD_RETRY_BACKOFFS_MS.size || !isRetryableDownloadError(e)) throw e
                        val waitMs = retryDelayMs(attempt, e)
                        Log.i(
                            TAG,
                            "Retrying chunk $index ep=$episodeId phase=$phase attempt=${attempt + 1}/${DOWNLOAD_RETRY_BACKOFFS_MS.size} in ${waitMs}ms",
                        )
                        attempt++
                        delay(waitMs)
                    } finally {
                        attemptDownloaders.remove(downloader)
                        activeDownload.downloaders.remove(downloader)
                    }
                }
            }
        }
        try {
            jobs.awaitAll()
        } catch (e: Throwable) {
            attemptDownloaders.forEach { runCatching { it.cancel() } }
            jobs.forEach { it.cancel() }
            throw e
        }

        val finalCached = cache.getCachedBytes(cacheKey, 0L, totalBytes)
        val check = verifyProgressiveCompletion(finalCached, totalBytes)
        if (check is CompletionCheck.Failed) {
            throw RangeMismatchException(check.reason)
        }
    }

    private suspend fun downloadProgressiveSingleAndVerify(
        episodeId: Long,
        phase: String,
        request: DownloadRequest,
        expectedRangeTotal: Long?,
        cache: SimpleCache,
        keyFactory: CacheKeyFactory,
        downloaderFactory: DefaultDownloaderFactory,
        activeDownload: ActiveDownload,
        onPercent: (Int) -> Unit,
    ) {
        val reportedLength = AtomicLong(-1L)
        var attempt = 0
        while (true) {
            runDownloaderWithRetry(
                episodeId = episodeId,
                phase = phase,
                request = request,
                downloaderFactory = downloaderFactory,
                activeDownload = activeDownload,
            ) { contentLength, _, percentDownloaded ->
                if (contentLength > 0L) reportedLength.set(contentLength)
                if (percentDownloaded >= 0f) onPercent(percentDownloaded.toInt())
            }
            val cacheKey = requestCacheKey(keyFactory, request)
            val metaLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
            val expected = when {
                expectedRangeTotal != null && expectedRangeTotal > 0L -> expectedRangeTotal
                metaLength > 0L -> metaLength
                reportedLength.get() > 0L -> reportedLength.get()
                else -> -1L
            }
            val cachedBytes = if (expected > 0L) {
                cache.getCachedBytes(cacheKey, 0L, expected)
            } else {
                cache.getCachedSpans(cacheKey).sumOf { it.length }
            }
            val check = verifyProgressiveCompletion(cachedBytes, expected)
            if (check is CompletionCheck.Ok) return
            val reason = (check as CompletionCheck.Failed).reason
            if (attempt >= MAX_VERIFY_RETRIES) {
                throw IOException(reason)
            }
            attempt++
            Log.i(TAG, "Progressive verification retry ep=$episodeId phase=$phase attempt=$attempt/$MAX_VERIFY_RETRIES: $reason")
            delay(DOWNLOAD_RETRY_BACKOFFS_MS[attempt - 1])
        }
    }

    private suspend fun probeRangeTotalBytes(
        url: String,
        headers: okhttp3.Headers?,
        client: OkHttpClient,
    ): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(url)
                .apply { headers?.let { headers(it) } }
                .header("Range", "bytes=0-0")
                .build()
            client.newCall(request).execute().use { response ->
                parseRangeSupport(
                    statusCode = response.code,
                    contentRange = response.header("Content-Range"),
                    contentEncoding = response.header("Content-Encoding"),
                )
            }
        }.getOrNull()
    }

    private fun verifyAdaptiveCompletion(
        cache: SimpleCache,
        keyFactory: CacheKeyFactory,
        episodeId: Long,
        request: DownloadRequest,
        contentType: Int,
    ): CompletionCheck {
        val totalEpisodeBytes = cachedBytesForEpisode(cache, episodeId)
        return try {
            val (manifestBytes, baseUri) = readCachedBytes(cache, keyFactory, request.uri)
            when (contentType) {
                C.CONTENT_TYPE_HLS -> verifyHlsManifest(cache, keyFactory, manifestBytes, baseUri, request, totalEpisodeBytes)
                C.CONTENT_TYPE_DASH -> verifyDashManifest(cache, keyFactory, manifestBytes, baseUri, request, totalEpisodeBytes)
                else -> if (totalEpisodeBytes > 0L) CompletionCheck.Ok else CompletionCheck.Failed("Downloaded stream is empty")
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Could not parse cached manifest for ep=$episodeId verification", e)
            CompletionCheck.Failed("Manifest missing or unreadable")
        }
    }

    private fun verifyHlsManifest(
        cache: SimpleCache,
        keyFactory: CacheKeyFactory,
        manifestBytes: ByteArray,
        baseUri: Uri,
        request: DownloadRequest,
        totalEpisodeBytes: Long,
    ): CompletionCheck {
        val parser = HlsPlaylistParser()
        val parsed = parser.parse(baseUri, ByteArrayInputStream(manifestBytes))
        val playlists: List<HlsMediaPlaylist> = when (parsed) {
            is HlsMediaPlaylist -> listOf(parsed)
            is HlsMultivariantPlaylist -> {
                val filtered = if (request.streamKeys.isEmpty()) parsed else parsed.copy(request.streamKeys)
                val urls = filtered.mediaPlaylistUrls
                if (urls.isEmpty()) return CompletionCheck.Failed("No media playlists found")
                urls.map { mediaUri ->
                    val (bytes, mediaBase) = readCachedBytes(cache, keyFactory, mediaUri)
                    parser.parse(mediaBase, ByteArrayInputStream(bytes)) as? HlsMediaPlaylist
                        ?: return CompletionCheck.Failed("Invalid media playlist")
                }
            }
            else -> return CompletionCheck.Failed("Unsupported playlist format")
        }

        val checkedKeys = HashSet<String>()
        var total = 0
        var missing = 0

        fun checkSegment(segUri: Uri, offset: Long, length: Long) {
            val spec = DataSpec.Builder()
                .setUri(segUri)
                .setPosition(offset)
                .setLength(length)
                .build()
            val key = keyFactory.buildCacheKey(spec)
            val dedupeKey = if (length > 0L) "$key@$offset:$length" else key
            if (!checkedKeys.add(dedupeKey)) return
            total++
            val present = if (length > 0L) {
                cache.getCachedBytes(key, offset, length) == length
            } else {
                val expected = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                if (expected > 0L) {
                    cache.getCachedBytes(key, 0L, expected) == expected
                } else {
                    cache.getCachedSpans(key).sumOf { it.length } > 0L
                }
            }
            if (!present) missing++
        }

        playlists.forEach { playlist ->
            playlist.segments.forEach { segment ->
                segment.initializationSegment?.let { init ->
                    checkSegment(
                        UriUtil.resolveToUri(playlist.baseUri, init.url),
                        init.byteRangeOffset,
                        init.byteRangeLength,
                    )
                }
                segment.fullSegmentEncryptionKeyUri?.let { keyUrl ->
                    checkSegment(UriUtil.resolveToUri(playlist.baseUri, keyUrl), 0L, C.LENGTH_UNSET.toLong())
                }
                checkSegment(
                    UriUtil.resolveToUri(playlist.baseUri, segment.url),
                    segment.byteRangeOffset,
                    segment.byteRangeLength,
                )
            }
        }
        return verifySegmentCompletion(total, missing, totalEpisodeBytes)
    }

    private fun verifyDashManifest(
        cache: SimpleCache,
        keyFactory: CacheKeyFactory,
        manifestBytes: ByteArray,
        baseUri: Uri,
        request: DownloadRequest,
        totalEpisodeBytes: Long,
    ): CompletionCheck {
        val parsed = DashManifestParser().parse(baseUri, ByteArrayInputStream(manifestBytes))
        val manifest = if (request.streamKeys.isEmpty()) parsed else parsed.copy(request.streamKeys)
        var total = 0
        var missing = 0

        for (periodIndex in 0 until manifest.periodCount) {
            val period = manifest.getPeriod(periodIndex)
            val periodDurationUs = manifest.getPeriodDurationUs(periodIndex)
            for (set in period.adaptationSets) {
                for (rep in set.representations) {
                    val repBase = rep.baseUrls.firstOrNull()?.url ?: continue
                    rep.initializationUri?.let { init ->
                        total++
                        val key = keyFactory.buildCacheKey(DataSpec.Builder().setUri(init.resolveUri(repBase)).setPosition(init.start).setLength(init.length).build())
                        if (!isRangeCached(cache, key, init.start, init.length)) missing++
                    }
                    rep.indexUri?.let { idx ->
                        total++
                        val key = keyFactory.buildCacheKey(DataSpec.Builder().setUri(idx.resolveUri(repBase)).setPosition(idx.start).setLength(idx.length).build())
                        if (!isRangeCached(cache, key, idx.start, idx.length)) missing++
                    }
                    val index = rep.index ?: continue
                    if (!index.isExplicit || periodDurationUs == C.TIME_UNSET) continue
                    val count = index.getSegmentCount(periodDurationUs)
                    val first = index.firstSegmentNum
                    for (i in 0 until count) {
                        val uri = index.getSegmentUrl(first + i)
                        total++
                        val key = keyFactory.buildCacheKey(DataSpec.Builder().setUri(uri.resolveUri(repBase)).setPosition(uri.start).setLength(uri.length).build())
                        if (!isRangeCached(cache, key, uri.start, uri.length)) missing++
                    }
                }
            }
        }
        if (total == 0) {
            return if (totalEpisodeBytes > 0L) CompletionCheck.Ok else CompletionCheck.Failed("Downloaded stream is empty")
        }
        return verifySegmentCompletion(total, missing, totalEpisodeBytes)
    }

    private fun isRangeCached(cache: SimpleCache, key: String, offset: Long, length: Long): Boolean =
        if (length > 0L) {
            cache.getCachedBytes(key, offset, length) == length
        } else {
            val expected = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            if (expected > 0L) cache.getCachedBytes(key, 0L, expected) == expected
            else cache.getCachedSpans(key).sumOf { it.length } > 0L
        }

    private fun readCachedBytes(
        cache: SimpleCache,
        keyFactory: CacheKeyFactory,
        uri: Uri,
    ): Pair<ByteArray, Uri> {
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setFlags(DataSpec.FLAG_ALLOW_GZIP)
            .build()
        val key = keyFactory.buildCacheKey(spec)
        val redirected = ContentMetadata.getRedirectedUri(cache.getContentMetadata(key)) ?: uri
        val cacheMissSource = object : DataSource {
            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {}
            override fun open(dataSpec: DataSpec): Long = throw IOException("Cache miss")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri? = null
            override fun close() {}
        }
        val cacheOnly = CacheDataSource.Factory()
            .setCache(cache)
            .setCacheKeyFactory(keyFactory)
            .setUpstreamDataSourceFactory(DataSource.Factory { cacheMissSource })
            .setCacheWriteDataSinkFactory(null)
            .setFlags(0)
            .createDataSource()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        try {
            cacheOnly.open(spec)
            while (true) {
                val read = cacheOnly.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, read)
            }
        } finally {
            runCatching { cacheOnly.close() }
        }
        return out.toByteArray() to redirected
    }

    private fun requestCacheKey(keyFactory: CacheKeyFactory, request: DownloadRequest): String {
        val spec = DataSpec.Builder()
            .setUri(request.uri)
            .setKey(request.customCacheKey)
            .build()
        return keyFactory.buildCacheKey(spec)
    }

    private fun cachedBytesForEpisode(cache: SimpleCache, episodeId: Long): Long {
        val prefix = episodeCacheKeyPrefix(episodeId)
        return cache.keys.filter { it.startsWith(prefix) }.sumOf { key ->
            cache.getCachedSpans(key).sumOf { it.length }
        }
    }

    private suspend fun runDownloaderWithRetry(
        episodeId: Long,
        phase: String,
        request: DownloadRequest,
        downloaderFactory: DefaultDownloaderFactory,
        activeDownload: ActiveDownload,
        onProgress: (contentLength: Long, bytesDownloaded: Long, percentDownloaded: Float) -> Unit,
    ) {
        var attempt = 0
        while (true) {
            ensureStillQueued(episodeId)
            val downloader = downloaderFactory.createDownloader(request)
            activeDownload.downloaders.add(downloader)
            try {
                // Re-check after registering so a concurrent cancel() either sees this downloader or aborts here.
                ensureStillQueued(episodeId)
                downloader.download { contentLength, bytesDownloaded, percentDownloaded ->
                    if (!isQueued(episodeId) || released) {
                        downloader.cancel()
                        return@download
                    }
                    onProgress(contentLength, bytesDownloaded, percentDownloaded)
                }
                ensureStillQueued(episodeId)
                return
            } catch (e: Throwable) {
                if (released || !isQueued(episodeId)) {
                    throw CancellationException("Download cancelled", e)
                }
                if (attempt >= DOWNLOAD_RETRY_BACKOFFS_MS.size || !isRetryableDownloadError(e)) {
                    throw e
                }
                val nextAttempt = attempt + 1
                val backoffMs = retryDelayMs(attempt, e)
                val root = rootCause(e)
                val cause = if (root !== e) {
                    "${e.javaClass.simpleName} -> ${root.javaClass.simpleName}: ${root.message}"
                } else {
                    "${e.javaClass.simpleName}: ${e.message}"
                }
                Log.i(
                    TAG,
                    "Retrying download ep=$episodeId phase=$phase attempt=$nextAttempt/${DOWNLOAD_RETRY_BACKOFFS_MS.size} in ${backoffMs}ms: $cause",
                )
                attempt = nextAttempt
                delay(backoffMs)
            } finally {
                activeDownload.downloaders.remove(downloader)
            }
        }
    }

    private fun rootCause(error: Throwable): Throwable {
        val visited = HashSet<Throwable>()
        var current = error
        while (visited.add(current)) {
            val next = current.cause ?: return current
            current = next
        }
        return current
    }

    private suspend fun downloadSubtitles(
        episodeId: Long,
        video: Video,
        client: OkHttpClient,
        onPhase: (String, String) -> Unit,
    ): List<SubtitleMeta> {
        val tracks = video.subtitleTracks.filter { it.url.isNotBlank() }
        if (tracks.isEmpty()) return emptyList()
        val dir = episodeSubsDir(episodeId).apply { mkdirs() }
        return tracks.mapIndexedNotNull { index, track ->
            ensureStillQueued(episodeId)
            val rawUrl = track.url.trim()
            onPhase("subtitle $index", rawUrl)
            val scheme = rawUrl.substringBefore(':', "").lowercase()
            var part: File? = null
            try {
                val mime: String
                val ext: String
                val target: File
                when (scheme) {
                    "data" -> {
                        val decoded = parseDataUri(rawUrl)
                        mime = subtitleMimeFromMediaType(decoded.mediaType)
                        ext = subtitleExtension(null, mime)
                        target = File(dir, "$index.$ext")
                        part = File(dir, "$index.$ext.part")
                        part.writeBytes(decoded.bytes)
                    }
                    "file" -> {
                        mime = AnimeEngine.subtitleMime(rawUrl)
                        ext = subtitleExtension(rawUrl, mime)
                        target = File(dir, "$index.$ext")
                        part = File(dir, "$index.$ext.part")
                        val path = Uri.parse(rawUrl).path ?: error("Invalid file URI")
                        File(path).inputStream().use { input ->
                            part.outputStream().use { out -> input.copyTo(out) }
                        }
                    }
                    "content" -> {
                        mime = AnimeEngine.subtitleMime(rawUrl)
                        ext = subtitleExtension(rawUrl, mime)
                        target = File(dir, "$index.$ext")
                        part = File(dir, "$index.$ext.part")
                        val input = context.contentResolver.openInputStream(Uri.parse(rawUrl))
                            ?: error("Could not open content URI")
                        input.use { stream ->
                            part.outputStream().use { out -> stream.copyTo(out) }
                        }
                    }
                    "http", "https" -> {
                        mime = AnimeEngine.subtitleMime(rawUrl)
                        ext = subtitleExtension(rawUrl, mime)
                        target = File(dir, "$index.$ext")
                        part = File(dir, "$index.$ext.part")
                        downloadHttpSubtitleWithRetry(episodeId, rawUrl, video.headers, client, part)
                    }
                    else -> error("Unsupported subtitle URL scheme '$scheme'")
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) error("Could not save subtitle $index")
                SubtitleMeta(path = target.absolutePath, lang = track.lang, mime = mime)
            } catch (e: CancellationException) {
                part?.delete()
                throw e
            } catch (e: InterruptedException) {
                part?.delete()
                throw e
            } catch (e: Throwable) {
                part?.delete()
                if (released || !isQueued(episodeId)) {
                    throw CancellationException("cancelled", e)
                }
                Log.w(TAG, "Skipping unreadable subtitle ep=$episodeId index=$index scheme=$scheme", e)
                null
            }
        }
    }

    private suspend fun downloadHttpSubtitleWithRetry(
        episodeId: Long,
        url: String,
        headers: okhttp3.Headers?,
        client: OkHttpClient,
        part: File,
    ) {
        var attempt = 0
        while (true) {
            ensureStillQueued(episodeId)
            val request = Request.Builder().url(url)
                .apply { headers?.let { headers(it) } }
                .build()
            try {
                var retryWaitMs: Long? = null
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val code = response.code
                        if (attempt < MAX_SUBTITLE_RETRIES && isRetryableHttpStatus(code)) {
                            val retryAfter = parseRetryAfterMs(response.header("Retry-After"))
                            val base = DOWNLOAD_RETRY_BACKOFFS_MS.getOrElse(attempt) { DOWNLOAD_RETRY_BACKOFFS_MS.last() }
                            retryWaitMs = if (retryAfter != null) maxOf(base, retryAfter).coerceAtMost(MAX_RETRY_AFTER_MS) else base
                            return@use
                        }
                        error("HTTP $code")
                    }
                    part.outputStream().use { out -> response.body.byteStream().copyTo(out) }
                    return
                }
                retryWaitMs?.let { waitMs ->
                    attempt++
                    delay(waitMs)
                }
            } catch (e: IOException) {
                ensureStillQueued(episodeId)
                if (attempt >= MAX_SUBTITLE_RETRIES || !isRetryableDownloadError(e)) throw e
                val waitMs = retryDelayMs(attempt, e)
                attempt++
                delay(waitMs)
            }
        }
    }

    private fun ensureStillQueued(episodeId: Long) {
        if (released || !isQueued(episodeId)) throw CancellationException("cancelled")
    }

    // A quick resume changes the queue, but cannot revive this attempt's cancelled job.
    private fun isQueued(episodeId: Long): Boolean =
        attemptCanRun(active[episodeId]?.job, _queue.value.firstOrNull { it.episodeId == episodeId })

    private fun updateProgress(episodeId: Long, progress: Int) {
        synchronized(queueLock) {
            if (!isQueued(episodeId)) return
            progressByEpisode.merge(episodeId, progress.coerceIn(0, 100), ::maxOf)
            publishStateLocked()
        }
    }

    private fun publishStateLocked() {
        _state.value = buildState(_queue.value, _metas.value, progressByEpisode)
    }

    private fun saveQueueLocked() {
        // Snapshot progress on queue changes, not on every segment.
        _queue.value = snapshotProgress(_queue.value, progressByEpisode)
        AnimeDownloadScheduler.saveQueue(context, _queue.value, control.savedHold(_queue.value))
        queueChanged.trySend(Unit)
    }

    private fun removeFromCache(meta: EpisodeDownloadMeta) {
        val reqs = buildList {
            add(meta.request.toDownloadRequest())
            meta.audioTracks.forEachIndexed { i, audio ->
                add(
                    DownloadRequest.Builder("${meta.episodeId}_audio_$i", Uri.parse(audio.url))
                        .setMimeType(audio.mime)
                        .setCustomCacheKey(audio.customCacheKey)
                        .build(),
                )
            }
        }
        removeRequestsFromCache(meta.episodeId, reqs)
        val removed = removeEpisodePrefixFromCache(meta.episodeId)
        val c = cache
        if ((reqs.isNotEmpty() || removed > 0) && !released && c != null) {
            flushCacheIndex(c)
        }
    }

    private fun cleanupPartialFiles(episodeId: Long, requests: List<DownloadRequest>) {
        if (requests.isNotEmpty()) removeRequestsFromCache(episodeId, requests)
        val removed = removeEpisodePrefixFromCache(episodeId)
        val c = cache
        if ((requests.isNotEmpty() || removed > 0) && !released && c != null) {
            flushCacheIndex(c)
        }
        episodeSubsDir(episodeId).deleteRecursively()
        tempMetaFile(episodeId).delete()
    }

    private fun cleanupPartialSubtitleParts(episodeId: Long) {
        episodeSubsDir(episodeId).listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
    }

    private fun removeRequestsFromCache(episodeId: Long, requests: List<DownloadRequest>) {
        if (released || requests.isEmpty()) return
        val factory = DefaultDownloaderFactory(
            CacheDataSource.Factory()
                .setCache(downloadCache())
                .setCacheKeyFactory(episodeCacheKeyFactory(episodeId))
                .setUpstreamDataSourceFactory(DataSource.Factory { throw IOException("Offline removal") }),
            Executor { it.run() },
        )
        requests.forEach { req ->
            runCatching { factory.createDownloader(req).remove() }
        }
    }

    private fun removeEpisodePrefixFromCache(episodeId: Long): Int {
        if (released || (cache == null && !cacheDir.exists())) return 0
        return runCatching {
            val c = downloadCache()
            removeEpisodeRanges(episodeId, c.keys) { c.removeResource(it) }
        }.getOrDefault(0)
    }

    /**
     * SimpleCache.removeResource deletes span files and queues index removals in memory without
     * calling CachedContentIndex.store(). Applying empty metadata mutations via the public API
     * flushes those pending deletions to SQLite immediately; when the cache is now empty, it uses
     * the stable zero-byte [CACHE_INDEX_FLUSH_KEY] anchor (ignored by orphan scanning).
     */
    private fun flushCacheIndex(c: SimpleCache) {
        if (released) return
        val anchorPrefix = synchronized(queueLock) { _metas.value.keys.firstOrNull() }?.let(::episodeCacheKeyPrefix)
        synchronized(c) {
            val keys = runCatching { c.keys }.getOrNull() ?: return
            val anchorKey = (if (anchorPrefix != null) keys.firstOrNull { it.startsWith(anchorPrefix) } else null)
                ?: keys.firstOrNull()
                ?: CACHE_INDEX_FLUSH_KEY
            runCatching { c.applyContentMetadataMutations(anchorKey, ContentMetadataMutations()) }
        }
    }

    private fun writeMetaAtomically(meta: EpisodeDownloadMeta) {
        metaDir.mkdirs()
        val tmp = tempMetaFile(meta.episodeId)
        val dst = metaFile(context, meta.episodeId)
        tmp.writeText(json.encodeToString(meta))
        if (dst.exists()) dst.delete()
        if (!tmp.renameTo(dst)) error("Could not save download metadata")
    }

    private fun readMetaFile(episodeId: Long): EpisodeDownloadMeta? {
        val file = metaFile(context, episodeId)
        if (!file.isFile) return null
        return runCatching { json.decodeFromString<EpisodeDownloadMeta>(file.readText()) }.getOrNull()
    }

    private fun scanMeta(): Map<Long, EpisodeDownloadMeta> {
        val files = metaDir.listFiles()?.filter { it.isFile && it.extension == "json" }.orEmpty()
        if (files.isEmpty()) return emptyMap()
        val cachedKeys = runCatching { downloadCache().keys }.getOrNull()
        val map = LinkedHashMap<Long, EpisodeDownloadMeta>(files.size)
        files.forEach { file ->
            val meta = runCatching { json.decodeFromString<EpisodeDownloadMeta>(file.readText()) }.getOrNull()
                ?: return@forEach
            if (cachedKeys != null) {
                val prefix = episodeCacheKeyPrefix(meta.episodeId)
                if (cachedKeys.none { it.startsWith(prefix) }) {
                    Log.i(TAG, "Dropping stale download meta for ep=${meta.episodeId}: no cache entries with prefix $prefix")
                    file.delete()
                    episodeSubsDir(meta.episodeId).deleteRecursively()
                    return@forEach
                }
            }
            map[meta.episodeId] = meta
        }
        return map
    }

    private fun isDownloadRunning(): Boolean = draining.get() > 0 || active.isNotEmpty()

    private fun canCleanupGeneration(episodeId: Long, generation: Long): Boolean = synchronized(queueLock) {
        shouldCleanupGeneration(
            episodeId = episodeId,
            cleanupGeneration = generation,
            currentGeneration = episodeGenerations.current(episodeId),
            validEpisodeIds = currentValidEpisodeIds(),
        )
    }

    private fun currentValidEpisodeIds(): Set<Long> = synchronized(queueLock) {
        val ids = HashSet<Long>(_metas.value.size + _queue.value.size)
        ids.addAll(_metas.value.keys)
        _queue.value.forEach { ids.add(it.episodeId) }
        ids
    }

    private fun maybeCleanupOrphans() {
        if (released || orphanCleanupDone.get() || isDownloadRunning()) return
        if (!orphanCleanupRunning.compareAndSet(false, true)) return
        cleanupJob = cleanupScope.launch {
            try {
                cleanupOrphans()
            } finally {
                orphanCleanupRunning.set(false)
                cleanupJob = null
            }
        }
    }

    private fun cleanupOrphans() {
        if (released || orphanCleanupDone.get() || isDownloadRunning()) return
        val c = cache ?: return
        val allKeys = runCatching { c.keys.toList() }.getOrElse { e ->
            Log.w(TAG, "Failed to list download cache keys for orphan cleanup", e)
            return
        }
        val orphans = findOrphanCacheKeys(allKeys, currentValidEpisodeIds())
        if (orphans.isEmpty()) {
            orphanCleanupDone.set(true)
            return
        }
        var removed = 0
        for (key in orphans) {
            if (released || isDownloadRunning()) {
                Log.i(TAG, "Orphan cache cleanup paused after removing $removed entries")
                return
            }
            val epId = cacheKeyEpisodeId(key)
            if (epId != null && epId in currentValidEpisodeIds()) continue
            runCatching { c.removeResource(key) }
                .onSuccess { removed++ }
                .onFailure { e -> Log.w(TAG, "Failed to remove orphan cache key", e) }
        }
        orphanCleanupDone.set(true)
        if (removed > 0) {
            flushCacheIndex(c)
            Log.i(TAG, "Removed $removed orphan cache entries")
        }
    }

    private fun episodeSubsDir(episodeId: Long) = File(subsDir, episodeId.toString())
    private fun tempMetaFile(episodeId: Long) = File(metaDir, "$episodeId.json.tmp")

    fun release() {
        val jobs: List<Job>
        synchronized(this) {
            if (released) return
            released = true
            cleanupScope.cancel()
            active.values.forEach { it.cancelAll() }
            activeJobs.forEach { it.cancel() }
            val cleanupChildren = cleanupScope.coroutineContext[Job]?.children?.toList().orEmpty()
            jobs = (activeJobs.toList() + listOfNotNull(cleanupJob) + cleanupChildren).distinct()
        }
        if (jobs.isNotEmpty()) {
            runBlocking {
                withTimeoutOrNull(500L) {
                    jobs.forEach { runCatching { it.join() } }
                }
            }
        }
        synchronized(this) {
            segmentExecutor.shutdown()
            runCatching { cache?.release() }
            cache = null
            runCatching { dbProvider?.close() }
            dbProvider = null
        }
    }

    private class ActiveDownload(val job: Job) {
        val downloaders = CopyOnWriteArrayList<Downloader>()
        val requests = CopyOnWriteArrayList<DownloadRequest>()

        fun cancelAll() = job.cancel()

        fun stopDownloaders() {
            downloaders.forEach { runCatching { it.cancel() } }
        }
    }

    companion object {
        /** Shared by every engine of the process: an old one may still be finishing while a new one starts. */
        private val oneDrain = Mutex()
        private const val TAG = "AnimeDownloads"
        private const val PROGRESS_INTERVAL_MS = 1000L
        private const val MAX_VERIFY_RETRIES = 2

        fun metaFile(context: Context, episodeId: Long): File =
            File(File(File(context.filesDir, "anime-downloads"), "meta"), "$episodeId.json")

        internal fun buildState(
            queue: List<QueuedEpisode>,
            metas: Map<Long, EpisodeDownloadMeta>,
            progress: Map<Long, Int>,
        ): Map<Long, EpisodeDownload> {
            val out = LinkedHashMap<Long, EpisodeDownload>(metas.size + queue.size)
            metas.forEach { (id, meta) -> out[id] = EpisodeDownload.Done(meta.bytes) }
            queue.forEach { item ->
                out[item.episodeId] = EpisodeDownload.Queued(
                    progress = (progress[item.episodeId] ?: item.progress).coerceIn(0, 100),
                    paused = item.paused,
                    error = item.error,
                )
            }
            return out
        }

        private fun subtitleExtension(url: String?, mime: String): String {
            val withoutQuery = url?.substringBefore('#')?.substringBefore('?').orEmpty()
            val pathStart = withoutQuery.indexOf("://").let { if (it >= 0) withoutQuery.indexOf('/', it + 3) else 0 }
            val lastSegment = if (pathStart >= 0) withoutQuery.substring(pathStart).substringAfterLast('/') else ""
            val raw = lastSegment.substringAfterLast('.', "").lowercase()
            if (raw.length in 2..5 && raw.all { it.isLetterOrDigit() }) return raw
            return when (mime) {
                MimeTypes.APPLICATION_SUBRIP -> "srt"
                MimeTypes.TEXT_SSA -> "ass"
                MimeTypes.APPLICATION_TTML -> "ttml"
                else -> "vtt"
            }
        }
    }
}
