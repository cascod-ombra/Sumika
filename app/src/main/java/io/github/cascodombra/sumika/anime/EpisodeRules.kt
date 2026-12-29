package io.github.cascodombra.sumika.anime

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import eu.kanade.tachiyomi.network.SiteCheck
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.tv.TvPlayer
import io.github.cascodombra.sumika.anime.tv.TvService
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.data.info
import io.github.cascodombra.sumika.download.DownloadAhead
import io.github.cascodombra.sumika.net.NetworkCost
import io.github.cascodombra.sumika.net.currentNetworkCost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// What is done with an episode whoever plays it: the player's screen, or TvKeeper when a television goes on without it.

/** An episode ready to be played. [offlineSource] = it is on this device, and then [videos] is empty. */
@OptIn(UnstableApi::class)
internal data class EpisodeReady(
    val anime: AnimeEntity,
    val episode: EpisodeEntity,
    val videos: List<VideoOption>,
    val prev: EpisodeEntity?,
    val next: EpisodeEntity?,
    val offlineSource: MediaSource? = null,
    val subtitles: SubtitleFile? = null,
) {
    /** Where to go on: from the start if it was seen, or nearly. */
    val resumeMs: Long get() = episode.run { positionMs.takeIf { !seen && it > 0 && (durationMs == 0L || it < durationMs * 0.95) } ?: 0L }
}

/** The source has no video for the episode. */
internal class NoVideos : Exception()

/** An episode and what it can be played from; [again] = the list of a moment ago did not do. */
internal suspend fun AnimeEngine.openEpisode(context: Context, episodeId: Long, again: Boolean): EpisodeReady {
    val episode = library.episode(episodeId) ?: error("Episode not found")
    val anime = library.animeOnce(episode.animeId) ?: error("Anime not found")
    val (next, prev) = library.neighbours(episode)
    val offline = downloadedMediaSource(episodeId)
    val subtitles = withContext(Subtitles.io) { Subtitles.load(context, episodeId) }
    val videos = if (offline != null) emptyList() else awaitVideos(episode, anime, forceRefresh = again).ifEmpty { throw NoVideos() }
    return EpisodeReady(anime, episode, videos, prev, next, offline, subtitles)
}

/** Data saving: on a metered network streams start at most at the chosen quality; null = no limit. */
internal fun meteredCap(context: Context): Int? =
    if (currentNetworkCost(context) == NetworkCost.METERED) meteredHeightCap(PlayerSettings.meteredQuality(context)) else null

/** The stream called [label] in a list asked again, or the one an episode starts with. */
internal fun preferredVideo(videos: List<VideoOption>, label: String?, cap: Int?): Int =
    videos.indexOfFirst { it.label == label }.takeIf { it >= 0 } ?: selectInitialVideoIndex(streamChoices(videos), cap)

/** Pauses between attempts while a network is missing, until [limitMs] have gone by. */
internal class Patience(private val limitMs: Long, private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val since = now()
    private var used = 0
    val leftMs get() = limitMs - (now() - since)

    fun nextDelayMs(): Long? {
        val left = leftMs
        return if (left <= 0) null else minOf(DELAYS.getOrElse(used++) { 30_000L }, left)
    }

    companion object {
        /** For how long a source is asked again with nobody there to do it. */
        const val SOURCE_MS = 10 * 60_000L
        const val HOME_MS = 60_000L
        private val DELAYS = listOf(2_000L, 5_000L, 10_000L, 20_000L)
    }
}

/** Waits before another attempt, and for the internet too; false = it is time to give up. */
internal suspend fun Patience.await(context: Context): Boolean {
    val wait = nextDelayMs() ?: return false
    delay(wait)
    withTimeoutOrNull(leftMs.coerceAtLeast(1)) { awaitInternet(context) }
    return true
}

/** What to do about a video that stopped. */
internal sealed interface Recovery {
    /** The same stream again, after a pause and once the internet is there. */
    data class Wait(val ms: Long) : Recovery
    data object Refresh : Recovery
    data class Switch(val index: Int) : Recovery
    data object GiveUp : Recovery
}

/** [everPlayed]: a server that never played, with others to choose from, is given up sooner. */
internal fun recovery(
    why: PlaybackFailure, positionMs: Long, everPlayed: Boolean, videos: List<VideoOption>, index: Int, cap: Int?,
    resume: AutoResume, fallback: ServerFallback,
): Recovery {
    if (why == PlaybackFailure.NETWORK) {
        val wait = if (everPlayed || videos.size < 2) resume.nextDelayMs(positionMs) else resume.nextDelayMs(positionMs, limit = 1)
        if (wait != null) return Recovery.Wait(wait)
    }
    // Without a list there is nothing to choose from: the source itself did not answer.
    if (videos.isEmpty()) return Recovery.GiveUp
    return when (val step = fallback.next(serverOptions(videos), index, why, cap)) {
        FallbackStep.GiveUp -> Recovery.GiveUp
        FallbackStep.Refresh -> Recovery.Refresh
        is FallbackStep.Switch -> Recovery.Switch(step.index)
    }
}

/** Why a television did not get its video. */
@OptIn(UnstableApi::class)
internal fun televisionFailure(e: Throwable): PlaybackFailure {
    val status = generateSequence(e) { it.cause }.take(10).filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
    return if (status == null && isConnectionProblem(e)) PlaybackFailure.NETWORK else playbackFailure(0, status)
}

/** Only the user can pass the site's question: trying again by itself does not help. */
internal fun needsUser(message: String?) = SiteCheck.find(message) != null

/** Opening/ending/recap times: from the source, otherwise from AniSkip (needs the MyAnimeList id and the length). */
internal suspend fun findSegments(app: SumikaApplication, anime: AnimeEntity, episode: EpisodeEntity, video: VideoOption?, durationMs: Long): List<Segment> {
    val own = video?.video?.timestamps?.toSegments().orEmpty()
    if (own.isNotEmpty() || durationMs <= 0) return own
    if (!PlayerSettings.aniSkip(app) || episode.number <= 0f) return emptyList()
    val mal = anime.malId ?: try {
        anime.info().names.firstNotNullOfOrNull { app.scores.find(it, "ANIME") }?.malId
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    return if (mal == null) emptyList() else AniSkipClient { app.http }.find(mal, episode.number.toInt(), durationMs)
}

/** The part that can be skipped at this point; not worth it in its last second. */
internal fun List<Segment>.skippableAt(positionMs: Long): Segment? =
    firstOrNull { it.skippable && it.contains(positionMs) && it.endMs - positionMs > 1_000 }

/**
 * Notes down an episode while it plays: the place, the time watched, what can be got ready for the next one. [tick] is
 * called about once a second. With a [session] of incognito nothing of it reaches the database.
 */
@OptIn(UnstableApi::class)
internal class EpisodeLog(private val app: SumikaApplication, private val engine: AnimeEngine, private val ready: EpisodeReady, private val session: Int?) {
    private var awakeAt = 0L
    private var watched = 0L
    private var lastSave = 0L
    private var lastTick = System.currentTimeMillis()
    private var prefetchedNext = false
    private var playedWell = 0L
    private var watchedHere = 0L

    // "Download ahead": off, in incognito or at the last episode there is nothing to wait for.
    private var ahead = session == null && ready.next != null && PlayerSettings.downloadAhead(app) > 0

    /** [place] is what to remember; it differs from [position] while a television has not got there yet. */
    suspend fun tick(playing: Player, position: Long, place: Long, duration: Long, offline: Boolean, broken: Boolean, fallback: ServerFallback) {
        val episode = ready.episode
        val now = System.currentTimeMillis()
        val onTv = playing is TvPlayer
        if (playing.isPlaying) {
            if (onTv && SystemClock.elapsedRealtime() - awakeAt >= 29 * 60_000L) {
                TvService.stayAwake()
                awakeAt = SystemClock.elapsedRealtime()
            }
            watched += now - lastTick
            playedWell += now - lastTick
            watchedHere += now - lastTick
            // It works again: a problem later on is a new one, with new links and all servers to try.
            if (playedWell > 30_000) { fallback.reset(); playedWell = 0L }
        }
        if (broken) playedWell = 0L
        lastTick = now
        if (!prefetchedNext && shouldPrefetchNextEpisode(position, duration)) {
            ready.next?.let {
                prefetchedNext = true
                engine.prefetchVideos(it.id)
            }
        }
        if (ahead && watchedHere >= DownloadAhead.WATCHED_FOR_MS &&
            // How much a television has ready is not known: with a stream on it, nothing else takes the network.
            (offline || !onTv && duration > 0 && playing.bufferedPosition >= minOf(playing.currentPosition + DownloadAhead.STREAM_READY_MS, duration - 1_000))
        ) {
            ahead = false
            app.appScope.launch { DownloadAhead.anime(app, engine, episode.animeId, episode.id) }
        }
        if (now - lastSave > 5_000 && duration > 0) {
            lastSave = now
            engine.library.saveProgress(episode.id, place, duration, session, allowAutoDelete = false)
            if (watched > 0) { engine.library.addWatchTime(episode.id, episode.animeId, watched, session); watched = 0 }
        }
    }
}

/** What to tell when a source gives nothing. */
internal fun loadMessage(context: Context, e: Throwable): String {
    if (e is NoVideos) return context.getString(R.string.player_no_videos)
    val root = generateSequence(e) { it.cause }.last()
    return root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName
}
