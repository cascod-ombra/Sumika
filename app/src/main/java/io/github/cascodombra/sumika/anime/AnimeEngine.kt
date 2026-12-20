package io.github.cascodombra.sumika.anime

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import io.github.cascodombra.sumika.anime.download.AnimeDownloads
import io.github.cascodombra.sumika.anime.download.episodeCacheKeyFactory
import io.github.cascodombra.sumika.data.SumikaDatabase
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import okhttp3.OkHttpClient
import io.github.cascodombra.sumika.extension.ExtensionKind
import io.github.cascodombra.sumika.extension.ExtensionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File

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
    val library = AnimeLibrary(context, db, extensions) { ids -> deleteWatchedDownloads(ids) }
    val updater = AnimeUpdater(library)

    private var cache: SimpleCache? = null

    /** Shared video cache (recently watched segments), opened on first playback. */
    @Synchronized
    fun videoCache(): SimpleCache = cache ?: SimpleCache(
        File(context.cacheDir, "video"),
        LeastRecentlyUsedCacheEvictor(VIDEO_CACHE_BYTES),
        StandaloneDatabaseProvider(context),
    ).also { cache = it }

    fun cacheBytes(): Long = cache?.cacheSpace ?: File(context.cacheDir, "video").walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Empties the video cache. Safe while no player is using it. */
    @Synchronized
    fun clearCache() {
        cache?.let { c -> c.keys.toList().forEach { c.removeResource(it) } }
            ?: File(context.cacheDir, "video").deleteRecursively()
    }

    /** A player for one screen. Media sources are built per video (headers differ between hosters). */
    fun buildPlayer(): ExoPlayer = ExoPlayer.Builder(context)
        .setSeekBackIncrementMs(SEEK_MS)
        .setSeekForwardIncrementMs(SEEK_MS)
        .setHandleAudioBecomingNoisy(true)
        .build()

    /**
     * Media source for a video: the source's own client (cookies, Cloudflare) plus the video's headers,
     * through the shared cache. External subtitle tracks become side-loaded subtitles and external
     * audio tracks are merged in, so the track menu shows them like embedded ones.
     */
    fun mediaSource(video: Video, client: OkHttpClient, mime: String? = videoMime(video.videoUrl), privatePlayback: Boolean = false): MediaSource {
        val headers = video.headers?.toMultimap()?.mapValues { it.value.joinToString(", ") }.orEmpty()
        // DefaultDataSource sends http(s) through the source's client and also reads file:, content: and data: URIs.
        val upstream = androidx.media3.datasource.DefaultDataSource.Factory(
            context,
            OkHttpDataSource.Factory(if (privatePlayback) client.newBuilder().cache(null).build() else client)
                .setDefaultRequestProperties(headers),
        )
        val data = if (privatePlayback) upstream else CacheDataSource.Factory()
            .setCache(videoCache())
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val factory = DefaultMediaSourceFactory(data)
        val subtitles = video.subtitleTracks.filter { it.url.isNotBlank() }.mapIndexed { i, t ->
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(t.url))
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
            factory.createMediaSource(MediaItem.Builder().setUri(it.url).setMimeType(videoMime(it.url)).build())
        }
        return if (audio.isEmpty()) main else MergingMediaSource(main, *audio.toTypedArray())
    }

    /**
     * Builds an offline-first [MediaSource] from a completed episode download: reads from the
     * dedicated download cache (`FLAG_IGNORE_CACHE_ON_ERROR` off, with upstream client/headers so
     * any missing segment can still stream if online), attaches local subtitle files and merges
     * cached external audio tracks. Returns null if the episode is not downloaded.
     */
    suspend fun downloadedMediaSource(episodeId: Long): MediaSource? {
        if (!downloadsLazy.isInitialized() && !AnimeDownloads.metaFile(context, episodeId).exists()) return null
        val meta = downloads.meta(episodeId) ?: return null
        val episode = library.episode(episodeId)
        val anime = episode?.let { library.animeOnce(it.animeId) }
        val source = anime?.let { library.source(it.source) }
        val client = (source as? AnimeHttpSource)?.client ?: SourceRuntime.network.client
        val upstream = androidx.media3.datasource.DefaultDataSource.Factory(
            context,
            OkHttpDataSource.Factory(client).setDefaultRequestProperties(meta.headers),
        )
        val data = CacheDataSource.Factory()
            .setCache(downloads.downloadCache())
            .setCacheKeyFactory(episodeCacheKeyFactory(episodeId))
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(0)
        val factory = DefaultMediaSourceFactory(data)
        val item = meta.request.toDownloadRequest().toMediaItem(MediaItem.Builder())
        val main = factory.createMediaSource(item)
        // Read local subtitle files directly through DefaultDataSource instead of the download
        // CacheDataSource so they never hit SimpleCache with the per-episode cache key factory.
        val localData = androidx.media3.datasource.DefaultDataSource.Factory(context)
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
                    .createMediaSource(MediaItem.fromUri(android.net.Uri.fromFile(File(sub.path))))
                    .also { ms ->
                        ms.addEventListener(
                            mainHandler,
                            object : androidx.media3.exoplayer.source.MediaSourceEventListener {
                                override fun onLoadError(
                                    windowIndex: Int,
                                    mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId?,
                                    loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                                    mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                                    error: java.io.IOException,
                                    wasCanceled: Boolean,
                                ) {
                                    if (!wasCanceled) {
                                        Log.w(TAG, "Failed to load subtitle ep=$episodeId index=$i path=${sub.path}", error)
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
     * without ".m3u8"). Reads the server's content type and the first bytes, with the video's
     * headers; null = let the player sniff a plain file.
     */
    suspend fun probeMime(video: Video, client: OkHttpClient): String? {
        videoMime(video.videoUrl)?.let { return it }
        val url = video.videoUrl
        if (!url.startsWith("http", ignoreCase = true)) return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val request = okhttp3.Request.Builder().url(url)
                    .apply { video.headers?.let { headers(it) } }
                    .header("Range", "bytes=0-2047")
                    .build()
                client.newCall(request).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    val head = r.body.source().let { src -> src.request(2048); src.buffer.snapshot().utf8().take(2048) }
                    sniffMime(r.header("Content-Type"), head)
                }
            }.getOrNull()
        }
    }

    @Synchronized
    fun release() {
        scope.cancel()
        if (downloadsLazy.isInitialized()) runCatching { downloads.release() }
        runCatching { cache?.release() }
        cache = null
        Log.i(TAG, "anime engine released")
    }

    init {
        Log.i(TAG, "anime engine created")
    }

    companion object {
        const val TAG = "AnimeEngine"
        private const val VIDEO_CACHE_BYTES = 300L * 1024 * 1024
        const val SEEK_MS = 10_000L

        fun videoMime(url: String): String? {
            val path = url.substringBefore('?').lowercase()
            return when {
                ".m3u8" in path -> MimeTypes.APPLICATION_M3U8
                path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
                else -> null
            }
        }

        /** HLS or DASH from the content type or the first bytes of the response; null for anything else. */
        fun sniffMime(contentType: String?, head: String): String? {
            val type = contentType.orEmpty().lowercase()
            val start = head.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
            return when {
                "mpegurl" in type || start.startsWith("#EXTM3U") -> MimeTypes.APPLICATION_M3U8
                "dash+xml" in type || "<MPD" in start.take(512) -> MimeTypes.APPLICATION_MPD
                else -> null
            }
        }

        fun subtitleMime(url: String): String = when (url.substringBefore('?').substringAfterLast('.').lowercase()) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml", "dfxp", "xml" -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.TEXT_VTT
        }
    }
}
