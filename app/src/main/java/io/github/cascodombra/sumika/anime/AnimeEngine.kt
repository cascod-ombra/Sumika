package io.github.cascodombra.sumika.anime

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSourceEventListener
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import io.github.cascodombra.sumika.anime.download.AnimeDownloads
import io.github.cascodombra.sumika.anime.download.episodeCacheKeyFactory
import io.github.cascodombra.sumika.anime.tv.TvShow
import io.github.cascodombra.sumika.anime.tv.TvText
import io.github.cascodombra.sumika.anime.tv.TvTrack
import io.github.cascodombra.sumika.anime.tv.TvTracks
import io.github.cascodombra.sumika.anime.tv.TvMedia
import io.github.cascodombra.sumika.anime.tv.TvSound
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.data.SumikaDatabase
import io.github.cascodombra.sumika.extension.ExtensionKind
import io.github.cascodombra.sumika.extension.ExtensionManager
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit

/**
 * Everything anime, created only when it is needed: on the first switch to Anime (or when a
 * background check includes anime) and released again when the app goes back to Manga.
 *
 * Nothing here is touched while the app is in Manga mode, so Media3, the video cache, anime
 * extensions and their class loaders cost nothing until the user opens the anime side.
 */
@OptIn(UnstableApi::class)
class AnimeEngine(private val context: Context, db: SumikaDatabase) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val extensions = ExtensionManager(context, scope, ExtensionKind.ANIME).also { it.start() }
    private val downloadsLazy = lazy { AnimeDownloads(context, this) }
    val downloads: AnimeDownloads by downloadsLazy
    val library = AnimeLibrary(context, db, extensions, LocalVideoServers(scope) { extensions.animeSource(it) }) { ids -> deleteWatchedDownloads(ids) }
    val updater = AnimeUpdater(library, context, this)

    private var cache: SimpleCache? = null
    private var cacheDbProvider: StandaloneDatabaseProvider? = null

    // Shared HTTP connection pool & dispatcher across playback, probing and episode downloads.
    // Derived clients keep each source's cookieJar, interceptors, DNS and TLS config while removing
    // NetworkHelper's 2-minute callTimeout (which kills long progressive videos and downloads).
    private val streamPool = ConnectionPool(MAX_IDLE_CONNECTIONS, KEEP_ALIVE_MINUTES, TimeUnit.MINUTES)
    private val streamDispatcher = Dispatcher().apply {
        maxRequests = MAX_HTTP_REQUESTS
        maxRequestsPerHost = MAX_HTTP_REQUESTS_PER_HOST
    }
    private val clientLock = Any()
    private val playbackClients = WeakHashMap<OkHttpClient, OkHttpClient>()
    private val downloadClients = WeakHashMap<OkHttpClient, OkHttpClient>()

    // Bounded TTL cache of in-flight / completed video-list resolutions so tapping an episode or
    // approaching the end of the current one starts loading before the player screen composes.
    private val videoListCache = VideoListCache<List<VideoOption>>()

    /** Shared OkHttpClient derived from [base] for playback and lightweight probing. */
    fun playbackClient(base: OkHttpClient): OkHttpClient = synchronized(clientLock) {
        playbackClients[base] ?: base.newBuilder()
            .connectionPool(streamPool)
            .dispatcher(streamDispatcher)
            .protocols(HTTP_PROTOCOLS)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(PLAYBACK_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(0L, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .cache(null)
            .let(library.servers::join)
            .build()
            .also { playbackClients[base] = it }
    }

    /** Shared OkHttpClient derived from [base] for downloads (longer read timeout, no call cap). */
    fun downloadClient(base: OkHttpClient): OkHttpClient = synchronized(clientLock) {
        downloadClients[base] ?: base.newBuilder()
            .connectionPool(streamPool)
            .dispatcher(streamDispatcher)
            .protocols(HTTP_PROTOCOLS)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(DOWNLOAD_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(0L, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .cache(null)
            .let(library.servers::join)
            .build()
            .also { downloadClients[base] = it }
    }

    /**
     * Starts resolving the video list for [episodeId] on a background thread unless it is already
     * downloaded offline or already cached/in-flight. Safe to call on episode tap and near the end
     * of the current episode without creating a second player.
     */
    fun prefetchVideos(episodeId: Long) {
        if (isDownloadedFast(episodeId)) return
        scope.launch(Dispatchers.IO) {
            if (isDownloadedFast(episodeId)) return@launch
            val episode = runCatching { library.episode(episodeId) }.getOrNull() ?: return@launch
            val anime = runCatching { library.animeOnce(episode.animeId) }.getOrNull() ?: return@launch
            startVideoLoad(episode, anime, forceRefresh = false)
        }
    }

    /**
     * Returns the video list for [episode], joining any in-flight prefetch started on tap or during
     * the previous episode. Pass [forceRefresh] = true on manual retry or expired-link recovery.
     */
    suspend fun awaitVideos(
        episode: EpisodeEntity,
        anime: AnimeEntity,
        forceRefresh: Boolean = false,
    ): List<VideoOption> = startVideoLoad(episode, anime, forceRefresh).await()

    /** Join a player lookup, but keep a download-only lookup cancellable by its own job. */
    internal suspend fun downloadVideos(episode: EpisodeEntity, anime: AnimeEntity): List<VideoOption> {
        videoListCache.current(episode.id)?.let { return it.await() }
        val videos = library.videos(episode, anime)
        videoListCache.getOrPut(episode.id) { kotlinx.coroutines.CompletableDeferred(videos) }
        return videos
    }

    /** Drops any cached video list for [episodeId] (e.g. after detecting an expired URL). */
    fun invalidateVideos(episodeId: Long) {
        videoListCache.remove(episodeId)
    }

    private fun startVideoLoad(
        episode: EpisodeEntity,
        anime: AnimeEntity,
        forceRefresh: Boolean,
    ): kotlinx.coroutines.Deferred<List<VideoOption>> {
        if (forceRefresh) {
            videoListCache.remove(episode.id)
        }
        val (deferred, created) = videoListCache.getOrPut(episode.id) {
            scope.async(Dispatchers.IO) {
                library.videos(episode, anime)
            }
        }
        if (created) {
            deferred.invokeOnCompletion { cause ->
                if (cause != null) {
                    videoListCache.removeIfSame(episode.id, deferred)
                }
            }
        }
        return deferred
    }

    private fun isDownloadedFast(episodeId: Long): Boolean =
        (downloadsLazy.isInitialized() && downloads.isDownloaded(episodeId)) ||
            AnimeDownloads.metaFile(context, episodeId).exists()

    /** Shared video cache (recently watched segments), opened on first playback. */
    @Synchronized
    fun videoCache(): SimpleCache = cache ?: run {
        val provider = cacheDbProvider ?: StandaloneDatabaseProvider(context).also { cacheDbProvider = it }
        SimpleCache(
            File(context.cacheDir, "video"),
            LeastRecentlyUsedCacheEvictor(VIDEO_CACHE_BYTES),
            provider,
        ).also { cache = it }
    }

    fun cacheBytes(): Long = cache?.cacheSpace ?: File(context.cacheDir, "video").walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Empties the video cache. Safe while no player is using it. */
    @Synchronized
    fun clearCache() {
        cache?.let { c -> c.keys.toList().forEach { c.removeResource(it) } }
            ?: File(context.cacheDir, "video").deleteRecursively()
    }

    /** Trims lightweight in-memory caches when the system asks the app to shed memory. */
    fun trimMemory() {
        videoListCache.clear()
    }

    /**
     * Tuned [DefaultLoadControl] for fast start and seek-back while keeping memory modest:
     * small playback/rebuffer thresholds, time-based loading, and a bounded back buffer.
     */
    fun buildLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            MIN_BUFFER_MS,
            MAX_BUFFER_MS,
            BUFFER_FOR_PLAYBACK_MS,
            BUFFER_FOR_REBUFFER_MS,
        )
        .setBufferDurationsMsForLocalPlayback(
            LOCAL_MIN_BUFFER_MS,
            LOCAL_MAX_BUFFER_MS,
            LOCAL_BUFFER_FOR_PLAYBACK_MS,
            LOCAL_BUFFER_FOR_REBUFFER_MS,
        )
        .setPrioritizeTimeOverSizeThresholds(true)
        .setBackBuffer(BACK_BUFFER_MS, false)
        .build()

    /** A player for one screen. Media sources are built per video (headers differ between hosters). */
    internal fun buildPlayer(subtitles: SubtitleDelay): ExoPlayer = ExoPlayer.Builder(
        context,
        // If the phone's preferred decoder cannot start (busy, or refusing this video), the next one is tried.
        DelayedSubtitles(context, subtitles).setEnableDecoderFallback(true),
    )
        .setLoadControl(buildLoadControl())
        .setSeekBackIncrementMs(SEEK_MS)
        .setSeekForwardIncrementMs(SEEK_MS)
        .setHandleAudioBecomingNoisy(true)
        .build()

    /** Reads a video and everything around it with the source's own client and headers. */
    private fun streamData(video: Video, client: OkHttpClient, privatePlayback: Boolean): DataSource.Factory {
        val headers = video.headers?.toMultimap()?.mapValues { it.value.joinToString(", ") }.orEmpty()
        // DefaultDataSource sends http(s) through the shared client and also reads file:, content: and data: URIs.
        val upstream = DefaultDataSource.Factory(
            context,
            OkHttpDataSource.Factory(playbackClient(client)).setDefaultRequestProperties(headers),
        )
        return if (privatePlayback) upstream else CacheDataSource.Factory()
            .setCache(videoCache())
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** A video ready for a television. [audio] and [subtitle] are the names of those chosen now, if any. Blocks. */
    internal fun tvStream(video: Video, client: OkHttpClient, privatePlayback: Boolean, audio: String?, subtitle: String?, own: SubtitleChoice): TvShow {
        val data = streamData(video, client, privatePlayback)
        val sounds = video.audioTracks.filter { it.url.isNotBlank() }.map { TvSound(DataSpec(Uri.parse(it.url)), it.lang) }
        val texts = video.subtitleTracks.filter { it.url.isNotBlank() }.mapIndexed { i, t -> TvText(t.lang, t.lang, i == 0) { subtitleText(data, Uri.parse(t.url)) } }
        return tvShow(TvMedia.open(data, DataSpec(Uri.parse(video.videoUrl)), sounds = sounds, language = PlayerSettings.audioLanguage(context), picked = audio), texts, subtitle, own)
    }

    /** Called by a reader on the television server. Interrupting it also stops the wait for the list. */
    internal fun renewTvStream(
        episode: EpisodeEntity, anime: AnimeEntity, label: String, client: OkHttpClient, privatePlayback: Boolean,
        audio: String?, subtitle: String?, own: SubtitleChoice,
    ): TvMedia? = kotlinx.coroutines.runBlocking {
        invalidateVideos(episode.id)
        val option = awaitVideos(episode, anime).firstOrNull { it.label == label } ?: return@runBlocking null
        tvStream(option.video, client, privatePlayback, audio, subtitle, own).media
    }

    /** The same for a downloaded episode; null if it is not on the phone. */
    internal suspend fun tvDownload(episodeId: Long, audio: String?, subtitle: String?, own: SubtitleChoice): TvShow? {
        val meta = downloads.meta(episodeId) ?: return null
        val data = downloadedData(episodeId, meta)
        val spec = DataSpec.Builder().setUri(Uri.parse(meta.request.uri)).setKey(meta.request.customCacheKey).build()
        val sounds = meta.audioTracks.filter { it.url.isNotBlank() }.map {
            TvSound(DataSpec.Builder().setUri(Uri.parse(it.url)).setKey(it.customCacheKey).build(), it.lang)
        }
        val texts = meta.subtitles.filter { File(it.path).isFile }.mapIndexed { i, t -> TvText(t.lang, t.lang, i == 0) { File(t.path).readText() } }
        val media = TvMedia.open(data, spec, meta.request.streamKeys.map { it.toStreamKey() }, Int.MAX_VALUE, sounds, PlayerSettings.audioLanguage(context), audio) {
            val cache = downloads.downloadCache()
            val key = episodeCacheKeyFactory(episodeId).buildCacheKey(spec)
            // With a hole in it, what is here is not all of it.
            val here = cache.getCachedLength(key, 0, C.LENGTH_UNSET.toLong())
            if (here == cache.getCachedSpans(key).sumOf { span -> span.length }) here else C.LENGTH_UNSET.toLong()
        }
        return tvShow(media, texts, subtitle, own)
    }

    private fun tvShow(media: TvMedia, files: List<TvText>, picked: String?, own: SubtitleChoice): TvShow {
        val parts = media as? TvMedia.Parts
        val added = own.file?.let { TvText(it.name, null, false) { it.text } }
        val texts = listOfNotNull(added) + files + parts?.texts.orEmpty()
        val labels = TvTracks.labels(texts.map { it.label to it.language })
        val chosen = if (own.file?.on == true) 0 else TvTracks.subtitle(texts, labels, picked, PlayerSettings.subtitleLanguage(context))
        val text = texts.getOrNull(chosen)?.let { t -> runCatching { t.read() }.onFailure { Log.w(TAG, "No subtitles for the TV", it) }.getOrNull() }
        val late = if (added != null && chosen == 0) own.fileDelay else own.trackDelay
        return TvShow(media, parts?.audio.orEmpty(), texts.mapIndexed { i, t -> TvTrack(labels[i], t.language, i == chosen, t === added) }, text, late)
    }

    private fun subtitleText(data: DataSource.Factory, uri: Uri): String? =
        runCatching { String(TvMedia.readAll(data, DataSpec(uri)), Charsets.UTF_8) }.onFailure { Log.w(TAG, "No subtitles for the TV", it) }.getOrNull()

    /**
     * Media source for a video: the source's own client (cookies, Cloudflare) wrapped in the shared
     * playback pool/timeouts plus the video's headers, through the shared LRU video cache. External
     * subtitle tracks become side-loaded subtitles and external audio tracks are merged in, so the
     * track menu shows them like embedded ones.
     */
    fun mediaSource(
        video: Video,
        client: OkHttpClient,
        mime: String? = videoMime(video.videoUrl),
        privatePlayback: Boolean = false,
        audioMimes: Map<String, String?> = emptyMap(),
    ): MediaSource {
        val data = streamData(video, client, privatePlayback)
        val factory = DefaultMediaSourceFactory(data)
        val subtitles = video.subtitleTracks.filter { it.url.isNotBlank() }.mapIndexed { i, t ->
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(t.url))
                .setMimeType(subtitleMime(t.url))
                .setLabel(t.lang.ifBlank { "Track ${i + 1}" })
                .setLanguage(t.lang)
                .setSelectionFlags(if (i == 0) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }
        val item = MediaItem.Builder()
            .setUri(video.videoUrl)
            .setMimeType(mime)
            .setSubtitleConfigurations(subtitles)
            .build()
        val main = factory.createMediaSource(item)
        val audio = video.audioTracks.filter { it.url.isNotBlank() }.map {
            factory.createMediaSource(MediaItem.Builder().setUri(it.url).setMimeType(audioMimes[it.url] ?: videoMime(it.url)).build())
        }
        return if (audio.isEmpty()) main else MergingMediaSource(main, *audio.toTypedArray())
    }

    /** Reads a download from the phone, and from the network only what is missing. */
    private suspend fun downloadedData(episodeId: Long, meta: io.github.cascodombra.sumika.anime.download.EpisodeDownloadMeta): CacheDataSource.Factory {
        val episode = library.episode(episodeId)
        val anime = episode?.let { library.animeOnce(it.animeId) }
        val source = anime?.let { library.source(it.source) }
        val client = playbackClient((source as? AnimeHttpSource)?.client ?: SourceRuntime.network.client)
        val upstream = DefaultDataSource.Factory(
            context,
            OkHttpDataSource.Factory(client).setDefaultRequestProperties(meta.headers),
        )
        return CacheDataSource.Factory()
            .setCache(downloads.downloadCache())
            .setCacheKeyFactory(episodeCacheKeyFactory(episodeId))
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(0)
    }

    /**
     * Builds an offline-first [MediaSource] from a completed episode download: reads from the
     * dedicated download cache (with shared upstream client/headers so any missing segment can
     * still stream if online), attaches local subtitle files and merges cached external audio
     * tracks. Returns null if the episode is not downloaded.
     */
    suspend fun downloadedMediaSource(episodeId: Long): MediaSource? {
        if (!downloadsLazy.isInitialized() && !AnimeDownloads.metaFile(context, episodeId).exists()) return null
        val meta = downloads.meta(episodeId) ?: return null
        val factory = DefaultMediaSourceFactory(downloadedData(episodeId, meta))
        val item = meta.request.toDownloadRequest().toMediaItem(MediaItem.Builder())
        val main = factory.createMediaSource(item)
        // Read local subtitle files directly through DefaultDataSource instead of the download
        // CacheDataSource so they never hit SimpleCache with the per-episode cache key factory.
        val localData = DefaultDataSource.Factory(context)
        val subParserFactory = DefaultSubtitleParserFactory()
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val subs = meta.subtitles
            .filter { sub ->
                File(sub.path).isFile && subParserFactory.supportsFormat(
                    Format.Builder().setSampleMimeType(sub.mime).build(),
                )
            }
            .mapIndexed { i, sub ->
                val format = Format.Builder()
                    .setSampleMimeType(sub.mime)
                    .setLanguage(sub.lang)
                    .setLabel(sub.lang.ifBlank { "Track ${i + 1}" })
                    .setSelectionFlags(if (i == 0) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
                val extractors = ExtractorsFactory {
                    arrayOf(SubtitleExtractor(subParserFactory.create(format), format))
                }
                ProgressiveMediaSource.Factory(localData, extractors)
                    .createMediaSource(MediaItem.fromUri(Uri.fromFile(File(sub.path))))
                    .also { ms ->
                        ms.addEventListener(
                            mainHandler,
                            object : MediaSourceEventListener {
                                override fun onLoadError(
                                    windowIndex: Int,
                                    mediaPeriodId: MediaSource.MediaPeriodId?,
                                    loadEventInfo: LoadEventInfo,
                                    mediaLoadData: MediaLoadData,
                                    error: IOException,
                                    wasCanceled: Boolean,
                                ) {
                                    if (!wasCanceled) {
                                        Log.w(TAG, "Failed to load subtitle ep=$episodeId index=$i", error)
                                    }
                                }
                            },
                        )
                    }
            }
        val audio = meta.audioTracks.filter { it.url.isNotBlank() }.map { track ->
            factory.createMediaSource(
                MediaItem.Builder()
                    .setUri(track.url)
                    .setMimeType(track.mime ?: videoMime(track.url))
                    .apply { if (track.customCacheKey != null) setCustomCacheKey(track.customCacheKey) }
                    .build(),
            )
        }
        val extra = subs + audio
        return if (extra.isEmpty()) main else MergingMediaSource(main, *extra.toTypedArray())
    }

    private fun deleteWatchedDownloads(ids: List<Long>) {
        if (ids.isEmpty()) return
        if (downloadsLazy.isInitialized() || ids.any { AnimeDownloads.metaFile(context, it).exists() }) {
            downloads.delete(ids)
        }
    }

    /**
     * Format of a video whose link does not say it (many hosters serve HLS playlists from links
     * without ".m3u8"). Skips the network completely when the URL extension already identifies the
     * stream type; otherwise reads the server's content type and up to 2 KiB over the shared
     * playback client.
     */
    suspend fun probeMime(video: Video, client: OkHttpClient): String? {
        val hint = inferMimeHint(video.videoUrl)
        if (!hint.needsProbe) return hint.mime
        val sharedClient = playbackClient(client)
        return probeStreamMime(video.videoUrl, video.headers, sharedClient)
    }

    @Synchronized
    fun release() {
        scope.cancel()
        videoListCache.clear()
        library.servers.close()
        if (downloadsLazy.isInitialized()) runCatching { downloads.release() }
        runCatching { cache?.release() }
        cache = null
        runCatching { cacheDbProvider?.close() }
        cacheDbProvider = null
        runCatching { streamPool.evictAll() }
        synchronized(clientLock) {
            playbackClients.clear()
            downloadClients.clear()
        }
        Log.i(TAG, "anime engine released")
    }

    init {
        Log.i(TAG, "anime engine created")
    }

    companion object {
        const val TAG = "AnimeEngine"
        private const val VIDEO_CACHE_BYTES = 300L * 1024 * 1024
        const val SEEK_MS = 10_000L

        private const val MAX_IDLE_CONNECTIONS = 10
        private const val KEEP_ALIVE_MINUTES = 5L
        private const val MAX_HTTP_REQUESTS = 64
        private const val MAX_HTTP_REQUESTS_PER_HOST = 12
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val PLAYBACK_READ_TIMEOUT_SECONDS = 20L
        private const val DOWNLOAD_READ_TIMEOUT_SECONDS = 30L
        private val HTTP_PROTOCOLS = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)

        // DefaultLoadControl tuning: fast start, modest memory footprint, no stutter.
        internal const val MIN_BUFFER_MS = 15_000
        internal const val MAX_BUFFER_MS = 30_000
        internal const val BUFFER_FOR_PLAYBACK_MS = 750
        internal const val BUFFER_FOR_REBUFFER_MS = 1_500
        internal const val LOCAL_MIN_BUFFER_MS = 5_000
        internal const val LOCAL_MAX_BUFFER_MS = 20_000
        internal const val LOCAL_BUFFER_FOR_PLAYBACK_MS = 500
        internal const val LOCAL_BUFFER_FOR_REBUFFER_MS = 1_000
        internal const val BACK_BUFFER_MS = 15_000

        private const val PROBE_PREFIX_BYTES = 2048

        fun videoMime(url: String): String? = inferAdaptiveMime(url)

        fun inferMimeHint(url: String): MimeHint =
            io.github.cascodombra.sumika.anime.inferMimeHint(url)

        /** HLS or DASH from the content type or the first bytes of the response; null for anything else. */
        fun sniffMime(contentType: String?, head: String): String? =
            sniffStreamMime(contentType, head)

        /**
         * Pure OkHttp MIME probe usable from both Android runtime and JVM MockWebServer tests.
         * Never issues an HTTP request if [url] already identifies its container/manifest.
         */
        internal suspend fun probeStreamMime(
            url: String,
            headers: okhttp3.Headers?,
            client: OkHttpClient,
        ): String? {
            val hint = inferMimeHint(url)
            if (!hint.needsProbe) return hint.mime
            return withContext(Dispatchers.IO) {
                try {
                    val request = Request.Builder().url(url)
                        .apply { headers?.let { headers(it) } }
                        .header("Range", "bytes=0-${PROBE_PREFIX_BYTES - 1}")
                        .build()
                    client.newCall(request).execute().use { r ->
                        if (!r.isSuccessful) return@use null
                        val contentType = r.header("Content-Type")
                        // Avoid reading body bytes when Content-Type already identifies HLS/DASH.
                        sniffStreamMime(contentType, "")?.let { return@use it }
                        val source = r.body.source()
                        val buf = ByteArray(PROBE_PREFIX_BYTES)
                        var total = 0
                        while (total < buf.size) {
                            val n = source.read(buf, total, buf.size - total)
                            if (n <= 0) break
                            total += n
                        }
                        sniffStreamMime(contentType, String(buf, 0, total, Charsets.UTF_8))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            }
        }

        fun subtitleMime(url: String): String = when (url.substringBefore('#').substringBefore('?').substringAfterLast('.').lowercase()) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml", "dfxp", "xml" -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.TEXT_VTT
        }
    }
}
