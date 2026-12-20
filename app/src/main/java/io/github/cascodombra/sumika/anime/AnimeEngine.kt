package io.github.cascodombra.sumika.anime

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import eu.kanade.tachiyomi.animesource.model.Video
import io.github.cascodombra.sumika.data.SumikaDatabase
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
    val library = AnimeLibrary(context, db, extensions)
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
    fun mediaSource(video: Video, client: OkHttpClient): MediaSource {
        val headers = video.headers?.toMultimap()?.mapValues { it.value.joinToString(", ") }.orEmpty()
        // DefaultDataSource sends http(s) through the source's client and also reads file:, content: and data: URIs.
        val upstream = androidx.media3.datasource.DefaultDataSource.Factory(
            context,
            OkHttpDataSource.Factory(client).setDefaultRequestProperties(headers),
        )
        val data = CacheDataSource.Factory()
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
            .setMimeType(videoMime(video.videoUrl))
            .setSubtitleConfigurations(subtitles)
            .build()
        val main = factory.createMediaSource(item)
        val audio = video.audioTracks.filter { it.url.isNotBlank() }.map {
            factory.createMediaSource(MediaItem.Builder().setUri(it.url).setMimeType(videoMime(it.url)).build())
        }
        return if (audio.isEmpty()) main else MergingMediaSource(main, *audio.toTypedArray())
    }

    @Synchronized
    fun release() {
        scope.cancel()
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

        fun subtitleMime(url: String): String = when (url.substringBefore('?').substringAfterLast('.').lowercase()) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml", "dfxp", "xml" -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.TEXT_VTT
        }
    }
}
