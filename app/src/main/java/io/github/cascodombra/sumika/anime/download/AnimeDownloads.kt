package io.github.cascodombra.sumika.anime.download

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.data.MissingSourceException
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asExecutor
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Summary passed to [AnimeDownloadWorker] to update the foreground progress notification. */
data class DownloadProgressSummary(
    val animeTitle: String,
    val episodeName: String,
    val progress: Int,
    val activeCount: Int,
)

/**
 * Engine for downloading anime episodes for offline playback.
 *
 * Uses its own [SimpleCache] under `filesDir/anime-downloads/cache` with [NoOpCacheEvictor] so
 * downloaded episodes are never evicted by the streaming cache, plus per-episode subtitle files and
 * JSON metadata written only upon completion.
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
    private var dbProvider: StandaloneDatabaseProvider? = null
    private var cache: SimpleCache? = null

    @Volatile
    private var released = false

    private val active = ConcurrentHashMap<Long, ActiveDownload>()
    private val activeJobs = CopyOnWriteArrayList<Job>()
    private val progressByEpisode = ConcurrentHashMap<Long, Int>()
    private val activeTitles = ConcurrentHashMap<Long, Pair<String, String>>()

    private val _queue = MutableStateFlow(AnimeDownloadScheduler.loadQueue(context))
    /** Ordered download queue (with any failure error messages) for the Downloads UI. */
    val queue: StateFlow<List<QueuedEpisode>> = _queue.asStateFlow()
    private val _metas = MutableStateFlow(scanMeta())
    private val _state = MutableStateFlow(buildState(_queue.value, _metas.value, progressByEpisode))

    /** Current state of every queued or completed episode download, keyed by episodeId. */
    val state: StateFlow<Map<Long, EpisodeDownload>> = _state.asStateFlow()

    init {
        if (_queue.value.any { it.error == null }) {
            start()
        }
    }

    /** Dedicated non-evicting download cache, opened lazily on first use. */
    @Synchronized
    fun downloadCache(): SimpleCache {
        check(!released) { "AnimeDownloads has been released" }
        return cache ?: run {
            cacheDir.mkdirs()
            val provider = dbProvider ?: StandaloneDatabaseProvider(context).also { dbProvider = it }
            SimpleCache(cacheDir, NoOpCacheEvictor(), provider).also { cache = it }
        }
    }

    fun isDownloaded(episodeId: Long): Boolean = episodeId in _metas.value

    fun meta(episodeId: Long): EpisodeDownloadMeta? = _metas.value[episodeId] ?: readMetaFile(episodeId)

    fun downloadedIds(animeId: Long): Flow<Set<Long>> =
        _metas.map { metas ->
            metas.values.filter { it.animeId == animeId }.mapTo(HashSet()) { it.episodeId }
        }.distinctUntilChanged()

    fun totalBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun enqueue(animeId: Long, episodeIds: List<Long>) {
        if (episodeIds.isEmpty()) return
        val changed = synchronized(queueLock) {
            val updated = enqueueQueueItems(_queue.value, _metas.value.keys, animeId, episodeIds)
            if (updated == _queue.value) return@synchronized false
            _queue.value = updated
            saveQueueLocked()
            publishStateLocked()
            true
        }
        if (changed) start()
    }

    fun retry(episodeId: Long) {
        val changed = synchronized(queueLock) {
            val updated = clearQueueError(_queue.value, episodeId)
            if (updated == _queue.value) return@synchronized false
            _queue.value = updated
            saveQueueLocked()
            publishStateLocked()
            true
        }
        if (changed) start()
    }

    fun retryAll() {
        val changed = synchronized(queueLock) {
            val updated = clearAllQueueErrors(_queue.value)
            if (updated == _queue.value) return@synchronized false
            _queue.value = updated
            saveQueueLocked()
            publishStateLocked()
            true
        }
        if (changed) start()
    }

    fun cancel(episodeId: Long) {
        val empty = synchronized(queueLock) {
            _queue.value = _queue.value.filter { it.episodeId != episodeId }
            progressByEpisode.remove(episodeId)
            activeTitles.remove(episodeId)
            saveQueueLocked()
            publishStateLocked()
            _queue.value.isEmpty()
        }

        active.remove(episodeId)?.let { act ->
            act.cancelAll()
            cleanupPartialFiles(episodeId, act.requests.toList())
        } ?: cleanupPartialFiles(episodeId, emptyList())

        if (empty) {
            AnimeDownloadScheduler.cancelWork(context)
        }
    }

    fun cancelAll() {
        val ids = synchronized(queueLock) {
            val old = _queue.value.map { it.episodeId }
            _queue.value = emptyList()
            progressByEpisode.clear()
            activeTitles.clear()
            saveQueueLocked()
            publishStateLocked()
            old
        }
        AnimeDownloadScheduler.cancelWork(context)
        ids.forEach { id ->
            active.remove(id)?.let { act ->
                act.cancelAll()
                cleanupPartialFiles(id, act.requests.toList())
            } ?: cleanupPartialFiles(id, emptyList())
        }
    }

    fun delete(episodeIds: List<Long>) {
        if (episodeIds.isEmpty()) return
        val toDelete = episodeIds.distinct()
        toDelete.forEach { episodeId ->
            if (isQueued(episodeId)) {
                cancel(episodeId)
            }
            val meta = synchronized(queueLock) { _metas.value[episodeId] } ?: readMetaFile(episodeId)
            if (meta != null) {
                removeFromCache(meta)
                synchronized(queueLock) { _metas.value = _metas.value - episodeId }
            }
            episodeSubsDir(episodeId).deleteRecursively()
            metaFile(context, episodeId).delete()
            tempMetaFile(episodeId).delete()
        }
        synchronized(queueLock) { publishStateLocked() }
    }

    fun deleteAnime(animeId: Long) {
        val (queuedIds, doneIds) = synchronized(queueLock) {
            _queue.value.filter { it.animeId == animeId }.map { it.episodeId } to
                _metas.value.values.filter { it.animeId == animeId }.map { it.episodeId }
        }
        delete(queuedIds + doneIds)
    }

    /** Enqueues the unique WorkManager job if there are pending items without errors. */
    fun start() {
        if (_queue.value.none { it.error == null }) return
        AnimeDownloadScheduler.enqueueWork(context)
    }

    /**
     * Drains all pending (non-errored) items in the queue using up to [parallel] concurrent
     * workers. Called by [AnimeDownloadWorker].
     */
    internal suspend fun drainQueue(
        parallel: Int,
        onProgress: suspend (DownloadProgressSummary?) -> Unit,
    ) = coroutineScope {
        val workers = parallel.coerceIn(1, 3)
        val inFlight = HashSet<Long>()
        val progressTrigger = Channel<Unit>(Channel.CONFLATED)

        fun buildSummary(): DownloadProgressSummary? {
            val titles = activeTitles.entries.toList()
            if (titles.isEmpty()) return null
            val avg = titles.map { progressByEpisode[it.key] ?: 0 }.average().toInt().coerceIn(0, 100)
            val first = titles.first().value
            return DownloadProgressSummary(first.first, first.second, avg, titles.size)
        }

        val reporter = launch {
            for (@Suppress("UNUSED_VARIABLE") unit in progressTrigger) {
                onProgress(buildSummary())
                delay(400L)
            }
        }

        val jobs = (0 until workers).map {
            launch(Dispatchers.IO) {
                while (!released) {
                    val next = synchronized(queueLock) {
                        val candidate = _queue.value.firstOrNull { it.error == null && it.episodeId !in inFlight }
                        if (candidate != null) inFlight.add(candidate.episodeId)
                        candidate
                    } ?: break

                    val activeDownload = ActiveDownload()
                    active[next.episodeId] = activeDownload
                    val episodeJob = launch {
                        downloadEpisode(next, activeDownload) {
                            progressTrigger.trySend(Unit)
                        }
                    }
                    activeDownload.job = episodeJob
                    try {
                        episodeJob.join()
                    } finally {
                        active.remove(next.episodeId)
                        activeTitles.remove(next.episodeId)
                        synchronized(queueLock) { inFlight.remove(next.episodeId) }
                        progressTrigger.trySend(Unit)
                    }
                }
            }.also { activeJobs.add(it) }
        }
        try {
            jobs.forEach { it.join() }
        } finally {
            activeJobs.removeAll(jobs.toSet())
            progressTrigger.close()
            reporter.join()
            onProgress(null)
        }
    }

    private suspend fun downloadEpisode(
        item: QueuedEpisode,
        activeDownload: ActiveDownload,
        onProgressTick: () -> Unit,
    ) {
        val episodeId = item.episodeId
        var lastReportedPct = -1

        try {
            val episode = engine.library.episode(episodeId) ?: error("Episode not found")
            val anime = engine.library.animeOnce(item.animeId) ?: error("Anime not found")
            activeTitles[episodeId] = anime.title to episode.name
            updateProgress(episodeId, 0)
            onProgressTick()

            val source = engine.library.source(anime.source) ?: throw MissingSourceException()
            val videos = engine.library.videos(episode, anime)
            if (videos.isEmpty()) error("No playable video found")

            val preferredQuality = PlayerSettings.downloadQuality(context)
            val chosen = QualitySelector.select(
                candidates = videos.map { opt ->
                    QualityCandidate(
                        value = opt,
                        height = QualitySelector.parseHeight(opt.label, opt.video.resolution),
                        bitrate = opt.video.bitrate,
                    )
                },
                preferredQuality = preferredQuality,
            )
            val video = chosen.video
            val client = (source as? AnimeHttpSource)?.client ?: SourceRuntime.network.client
            val headers = video.headers?.toMultimap()?.mapValues { it.value.joinToString(", ") }.orEmpty()
            val upstream = DefaultDataSource.Factory(
                context,
                OkHttpDataSource.Factory(client).setDefaultRequestProperties(headers),
            )
            val mime = engine.probeMime(video, client)
            val uri = Uri.parse(video.videoUrl)
            val contentType = Util.inferContentTypeForUriAndMimeType(uri, mime)

            val mainRequest = if (contentType == C.CONTENT_TYPE_HLS || contentType == C.CONTENT_TYPE_DASH) {
                prepareAdaptiveRequest(episodeId, uri, mime, upstream, preferredQuality)
            } else {
                DownloadRequest.Builder(episodeId.toString(), uri)
                    .setMimeType(mime)
                    .build()
            }

            ensureStillQueued(episodeId)
            val cacheDataSourceFactory = CacheDataSource.Factory()
                .setCache(downloadCache())
                .setUpstreamDataSourceFactory(upstream)
            val downloaderFactory = DefaultDownloaderFactory(cacheDataSourceFactory, Dispatchers.IO.asExecutor())

            val mainDownloader = downloaderFactory.createDownloader(mainRequest)
            activeDownload.requests.add(mainRequest)
            activeDownload.downloaders.add(mainDownloader)

            var mainBytes = 0L
            mainDownloader.download { contentLength, bytesDownloaded, percentDownloaded ->
                if (!isQueued(episodeId) || released) {
                    mainDownloader.cancel()
                    return@download
                }
                if (bytesDownloaded > mainBytes) mainBytes = bytesDownloaded
                if (contentLength > 0 && bytesDownloaded == 0L) mainBytes = contentLength
                val pct = if (percentDownloaded >= 0f) percentDownloaded.toInt().coerceIn(0, 100) else 0
                if (pct != lastReportedPct) {
                    lastReportedPct = pct
                    updateProgress(episodeId, pct)
                    onProgressTick()
                }
            }
            ensureStillQueued(episodeId)

            // Download external audio tracks into the download cache.
            val audioMetas = ArrayList<AudioTrackMeta>()
            var audioTotalBytes = 0L
            video.audioTracks.filter { it.url.isNotBlank() }.forEachIndexed { index, track ->
                ensureStillQueued(episodeId)
                val audioMime = AnimeEngine.videoMime(track.url) ?: probeUrlMime(track.url, video, client)
                val audioReq = DownloadRequest.Builder("${episodeId}_audio_$index", Uri.parse(track.url))
                    .setMimeType(audioMime)
                    .build()
                val audioDownloader = downloaderFactory.createDownloader(audioReq)
                activeDownload.requests.add(audioReq)
                activeDownload.downloaders.add(audioDownloader)
                var trackBytes = 0L
                audioDownloader.download { contentLength, bytesDownloaded, _ ->
                    if (!isQueued(episodeId) || released) {
                        audioDownloader.cancel()
                        return@download
                    }
                    if (bytesDownloaded > trackBytes) trackBytes = bytesDownloaded
                    if (contentLength > 0 && bytesDownloaded == 0L) trackBytes = contentLength
                }
                audioTotalBytes += trackBytes
                audioMetas += AudioTrackMeta(
                    url = track.url,
                    lang = track.lang,
                    mime = audioMime,
                    customCacheKey = audioReq.customCacheKey,
                )
            }

            // Download external subtitle tracks to filesDir/anime-downloads/subs/<episodeId>/<n>.<ext>.
            val subMetas = downloadSubtitles(episodeId, video, client)
            val subTotalBytes = subMetas.sumOf { File(it.path).length() }

            ensureStillQueued(episodeId)
            val totalBytes = mainBytes + audioTotalBytes + subTotalBytes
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
            writeMetaAtomically(meta)

            synchronized(queueLock) {
                _metas.value = _metas.value + (episodeId to meta)
                _queue.value = _queue.value.filter { it.episodeId != episodeId }
                progressByEpisode.remove(episodeId)
                saveQueueLocked()
                publishStateLocked()
            }
        } catch (e: CancellationException) {
            if (!isQueued(episodeId)) {
                cleanupPartialFiles(episodeId, activeDownload.requests.toList())
            }
            throw e
        } catch (e: InterruptedException) {
            if (!isQueued(episodeId)) {
                cleanupPartialFiles(episodeId, activeDownload.requests.toList())
            }
            throw CancellationException("Download interrupted", e)
        } catch (e: Throwable) {
            if (!isQueued(episodeId)) {
                cleanupPartialFiles(episodeId, activeDownload.requests.toList())
                return
            }
            cleanupPartialSubtitleParts(episodeId)
            val message = generateSequence(e) { it.cause }.last().message?.takeIf { it.isNotBlank() }
                ?: e.javaClass.simpleName
            synchronized(queueLock) {
                _queue.value = moveFailedToEnd(_queue.value, episodeId, message)
                progressByEpisode.remove(episodeId)
                saveQueueLocked()
                publishStateLocked()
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
                        val (trackGroup, trackIndex) = QualitySelector.select(videoCandidates, preferredQuality)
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

    private fun downloadSubtitles(
        episodeId: Long,
        video: Video,
        client: OkHttpClient,
    ): List<SubtitleMeta> {
        val tracks = video.subtitleTracks.filter { it.url.isNotBlank() }
        if (tracks.isEmpty()) return emptyList()
        val dir = episodeSubsDir(episodeId).apply { mkdirs() }
        return tracks.mapIndexed { index, track ->
            ensureStillQueued(episodeId)
            val mime = AnimeEngine.subtitleMime(track.url)
            val ext = subtitleExtension(track.url, mime)
            val target = File(dir, "$index.$ext")
            val part = File(dir, "$index.$ext.part")
            val request = Request.Builder().url(track.url)
                .apply { video.headers?.let { headers(it) } }
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("Subtitle download failed: HTTP ${response.code}")
                part.outputStream().use { out -> response.body.byteStream().copyTo(out) }
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) error("Could not save subtitle $index")
            SubtitleMeta(path = target.absolutePath, lang = track.lang, mime = mime)
        }
    }

    private suspend fun probeUrlMime(url: String, video: Video, client: OkHttpClient): String? =
        engine.probeMime(video.copy(videoUrl = url), client)

    private fun ensureStillQueued(episodeId: Long) {
        if (released || !isQueued(episodeId)) throw CancellationException("cancelled")
    }

    private fun isQueued(episodeId: Long): Boolean = _queue.value.any { it.episodeId == episodeId }

    private fun updateProgress(episodeId: Long, progress: Int) {
        progressByEpisode[episodeId] = progress.coerceIn(0, 100)
        synchronized(queueLock) { publishStateLocked() }
    }

    private fun publishStateLocked() {
        _state.value = buildState(_queue.value, _metas.value, progressByEpisode)
    }

    private fun saveQueueLocked() {
        AnimeDownloadScheduler.saveQueue(context, _queue.value)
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
        removeRequestsFromCache(reqs)
    }

    private fun cleanupPartialFiles(episodeId: Long, requests: List<DownloadRequest>) {
        if (requests.isNotEmpty()) removeRequestsFromCache(requests)
        episodeSubsDir(episodeId).deleteRecursively()
        tempMetaFile(episodeId).delete()
    }

    private fun cleanupPartialSubtitleParts(episodeId: Long) {
        episodeSubsDir(episodeId).listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
    }

    private fun removeRequestsFromCache(requests: List<DownloadRequest>) {
        if (released || requests.isEmpty()) return
        val factory = DefaultDownloaderFactory(
            CacheDataSource.Factory()
                .setCache(downloadCache())
                .setUpstreamDataSourceFactory(DataSource.Factory { throw IOException("Offline removal") }),
            Executor { it.run() },
        )
        requests.forEach { req ->
            runCatching { factory.createDownloader(req).remove() }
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
        val map = LinkedHashMap<Long, EpisodeDownloadMeta>(files.size)
        files.forEach { file ->
            runCatching { json.decodeFromString<EpisodeDownloadMeta>(file.readText()) }.getOrNull()?.let {
                map[it.episodeId] = it
            }
        }
        return map
    }

    private fun episodeSubsDir(episodeId: Long) = File(subsDir, episodeId.toString())
    private fun tempMetaFile(episodeId: Long) = File(metaDir, "$episodeId.json.tmp")

    @Synchronized
    fun release() {
        if (released) return
        released = true
        active.values.forEach { it.cancelAll() }
        activeJobs.forEach { it.cancel() }
        val jobs = activeJobs.toList()
        if (jobs.isNotEmpty()) {
            runBlocking {
                withTimeoutOrNull(500L) {
                    jobs.forEach { runCatching { it.join() } }
                }
            }
        }
        runCatching { cache?.release() }
        cache = null
        runCatching { dbProvider?.close() }
        dbProvider = null
    }

    private class ActiveDownload {
        @Volatile var job: Job? = null
        val downloaders = CopyOnWriteArrayList<Downloader>()
        val requests = CopyOnWriteArrayList<DownloadRequest>()

        fun cancelAll() {
            downloaders.forEach { runCatching { it.cancel() } }
            job?.cancel()
        }
    }

    companion object {
        const val WORK = AnimeDownloadScheduler.WORK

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
                    progress = (progress[item.episodeId] ?: 0).coerceIn(0, 100),
                    error = item.error,
                )
            }
            return out
        }

        private fun subtitleExtension(url: String, mime: String): String {
            val raw = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
            if (raw.length in 2..5 && raw.all { it.isLetterOrDigit() }) return raw
            return when (mime) {
                androidx.media3.common.MimeTypes.APPLICATION_SUBRIP -> "srt"
                androidx.media3.common.MimeTypes.TEXT_SSA -> "ass"
                androidx.media3.common.MimeTypes.APPLICATION_TTML -> "ttml"
                else -> "vtt"
            }
        }
    }
}
