package io.github.cascodombra.sumika.anime.tv

import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.anime.AutoResume
import io.github.cascodombra.sumika.anime.EpisodeReady
import io.github.cascodombra.sumika.anime.NowPlaying
import io.github.cascodombra.sumika.anime.Patience
import io.github.cascodombra.sumika.anime.PlaybackFailure
import io.github.cascodombra.sumika.anime.Recovery
import io.github.cascodombra.sumika.anime.Segment
import io.github.cascodombra.sumika.anime.ServerFallback
import io.github.cascodombra.sumika.anime.SubtitleFile
import io.github.cascodombra.sumika.anime.VideoOption
import io.github.cascodombra.sumika.anime.isConnectionProblem
import io.github.cascodombra.sumika.anime.needsUser
import io.github.cascodombra.sumika.anime.preferredVideo
import io.github.cascodombra.sumika.anime.recovery
import io.github.cascodombra.sumika.anime.skippableAt
import io.github.cascodombra.sumika.anime.televisionFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** The television chosen by the user. */
internal data class TvTarget(val device: TvDevice)

/** What the keeper uses of a [TvPlayer]. */
internal interface TvScreen {
    var events: TvEvents?
    val resumePoint: Long
    fun getCurrentPosition(): Long
    fun getDuration(): Long
    fun isPlaying(): Boolean
    fun getPlayWhenReady(): Boolean
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun release()
}

/**
 * A television with its episode, and all that the player knows of it. It goes from the player's screen to [TvKeeper] and
 * back as it is: the television must not notice. A [privateSession] stays so to the end, whatever happens to incognito.
 */
internal class TvSession(val target: TvTarget, episodeId: Long, val privateSession: Int?) {
    var episodeId = episodeId
        private set
    var ready: EpisodeReady? = null
        private set
    var screen: TvScreen? = null
    /** Whether the television really has this episode; until then it has the one before, or nothing. */
    var onTv = false
    var show: TvShow? = null

    var videos: List<VideoOption> = emptyList()
    var index = 0
    var offline = false
    var audio: String? = null
    var subtitle: String? = null
    var file: SubtitleFile? = null
    var trackDelay = 0
    var fileDelay = 0
    val delay get() = if (file?.on == true) fileDelay else trackDelay
    var sentDelay = 0

    var sleepAt: Long? = null
    var sleepAtEnd = false
    var segments: List<Segment> = emptyList()
    var skipped: MutableSet<Long> = mutableSetOf()

    var resume = AutoResume()
    var fallback = ServerFallback()
    var everPlayed = false
    var trouble: PlaybackFailure? = null
    /** It got to its end, and the next one was about to start. */
    var upNext = false
    var duration = 0L
    var card: NowPlaying? = null

    /** The television plays it, or is paused: it can change hands as it is. */
    val settled get() = onTv && ready != null && screen != null && trouble == null && !upNext

    /** Another episode: nothing about the last one holds for it. */
    fun move(id: Long) {
        episodeId = id
        ready = null
        onTv = false
        videos = emptyList()
        segments = emptyList()
        skipped = mutableSetOf()
        resume = AutoResume()
        fallback = ServerFallback()
        everPlayed = false
        trouble = null
        upNext = false
        duration = 0
        forgetPicks()
    }

    fun opened(ready: EpisodeReady, cap: Int?) {
        this.ready = ready
        videos = ready.videos
        index = preferredVideo(videos, null, cap)
        offline = ready.offlineSource != null
        file = ready.subtitles
        duration = ready.episode.durationMs
    }

    /** Taken from the screen, which opened it. */
    fun has(ready: EpisodeReady) { this.ready = ready }

    fun forgetPicks() { audio = null; subtitle = null }
}

/** The point reached in an episode. */
internal data class Place(val episodeId: Long, val ms: Long, val lengthMs: Long)

/** Everything the keeper needs around it, so that what it decides can be tried without Android. */
internal interface KeeperWorld {
    val autoplay: Boolean
    val autoSkip: Boolean
    /** Highest quality to start with. */
    val cap: Int?
    fun clock(): Long
    fun sinceBoot(): Long
    suspend fun pause(ms: Long)
    /** Until the next look at the television. */
    suspend fun second() = pause(1_000)
    /** Waits before another attempt; false = it is time to give up. */
    suspend fun await(patience: Patience): Boolean
    suspend fun internet()
    /** Null = the network of the house did not come back. */
    suspend fun connect(target: TvTarget): TvScreen?
    suspend fun open(episodeId: Long, again: Boolean): EpisodeReady
    suspend fun videosAgain(ready: EpisodeReady): List<VideoOption>
    suspend fun put(session: TvSession, from: Long, play: Boolean)
    suspend fun segments(session: TvSession): List<Segment>
    suspend fun tick(session: TvSession)
    /** [last] = nothing plays it any more: what is deleted once watched can go. */
    fun save(place: Place, privateSession: Int?, last: Boolean)
    /** Another episode is known, or is playing or not. */
    fun changed(session: TvSession)
    /** Lets everything go; [message] = what to say, if nobody stopped it. */
    fun over(session: TvSession, message: Int?)
}

/** What comes after an episode that got to its end; null = nothing. */
internal fun afterEnd(sleepAtEnd: Boolean, autoplay: Boolean, next: Long?): Long? = next.takeIf { autoplay && !sleepAtEnd }

/** Does for a [session] what the player's screen did, with the same rules (see EpisodeRules). Main thread only. */
internal class Keeping(val session: TvSession, private val world: KeeperWorld, private val scope: CoroutineScope) : TvEvents {
    private var work: Job? = null
    private var done = false
    /** Left halfway for another one, and on the television until that arrives. */
    private var left: Place? = null

    fun start() = safely {
        session.screen?.events = this
        if (done) return@safely
        val trouble = session.trouble
        when {
            session.upNext -> atEnd()
            session.ready == null || session.screen == null -> begin { open() }
            trouble != null -> begin { recover(trouble) }
            else -> learnSegments()
        }
        world.changed(session)
        if (!done) scope.launch {
            while (true) { world.second(); tick() }
        }
    }

    /** Whatever goes wrong here has nobody to see it: the television is let go. */
    private fun safely(block: () -> Unit) {
        try { block() } catch (e: Exception) { finish(R.string.player_tv_gave_up) }
    }

    private fun begin(block: suspend () -> Unit) {
        work?.cancel()
        work = scope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { finish(R.string.player_tv_gave_up) }
        }
    }

    override fun noSeek() = Unit

    override fun ended(why: TvEnd) = safely {
        finish(when (why) { TvEnd.STOPPED_THERE -> null; TvEnd.LOST -> R.string.player_tv_lost; TvEnd.REFUSED -> R.string.player_tv_refused })
    }

    override fun trouble(e: Throwable) = safely {
        if (!done && session.onTv) {
            if (needsUser(e.message)) finish(R.string.player_tv_gave_up) else begin { recover(televisionFailure(e)) }
        }
    }

    /** The television got to the end of the episode. */
    fun atEnd() = safely {
        val ready = session.ready
        if (done || ready == null || !session.onTv) return@safely
        val length = length()
        if (length > 0) world.save(Place(session.episodeId, length, length), session.privateSession, last = true)
        val next = afterEnd(session.sleepAtEnd, world.autoplay, ready.next?.id)
        if (next != null) go(next, saved = true) else { session.onTv = false; finish() }
    }

    fun playing(playing: Boolean) = safely {
        if (done) return@safely
        if (!playing) keepPlace(last = false)
        world.changed(session)
    }

    fun go(id: Long) = safely { if (!done) go(id, saved = false) }

    private fun go(id: Long, saved: Boolean) {
        if (!saved && session.onTv) {
            letLeftGo()
            left = here()
            keepPlace(last = false)
        }
        // One at its end has stopped already; the other would go on until the next is there.
        session.screen?.takeIf { !saved && it.getPlayWhenReady() }?.pause()
        session.move(id)
        world.changed(session)
        begin { open() }
    }

    private suspend fun open() {
        val id = session.episodeId
        val ready = insist { again -> world.open(id, again) } ?: return finish(R.string.player_tv_gave_up)
        session.opened(ready, world.cap)
        world.changed(session)
        if (session.screen == null) {
            session.screen = world.connect(session.target) ?: return finish(R.string.player_tv_lost)
        }
        session.screen?.events = this
        if (!done) put(ready.resumeMs, play = true)
    }

    /** Asks until there is an answer, as long as only the network is missing. */
    private suspend fun <T : Any> insist(ask: suspend (again: Boolean) -> T): T? {
        val patience = Patience(Patience.SOURCE_MS, world::sinceBoot)
        var again = false
        while (true) {
            try { return ask(again) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (!isConnectionProblem(e) || !world.await(patience)) return null
                again = true
            }
        }
    }

    private suspend fun put(from: Long, play: Boolean) {
        val why = try {
            world.put(session, from, play)
            session.onTv = true
            session.trouble = null
            letLeftGo()
            world.changed(session)
            learnSegments()
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: TvUnsupported) {
            return finish(e.why.message)
        } catch (e: Exception) {
            if (needsUser(e.message)) return finish(R.string.player_tv_gave_up)
            televisionFailure(e)
        }
        recover(why, from, play)
    }

    private suspend fun recover(why: PlaybackFailure, from: Long = place(), play: Boolean = session.screen?.getPlayWhenReady() == true) {
        val ready = session.ready ?: return finish(R.string.player_tv_gave_up)
        session.trouble = why
        keepPlace(last = false)
        when (val step = recovery(why, from, session.everPlayed, session.videos, session.index, world.cap, session.resume, session.fallback)) {
            is Recovery.Wait -> { world.internet(); world.pause(step.ms) }
            Recovery.Refresh -> {
                val label = session.videos.getOrNull(session.index)?.label
                val fresh = insist { world.videosAgain(ready) }?.ifEmpty { null } ?: return finish(R.string.player_tv_gave_up)
                session.videos = fresh
                session.index = preferredVideo(fresh, label, world.cap)
            }
            is Recovery.Switch -> {
                session.index = step.index
                session.everPlayed = false
                session.resume.reset()
                session.forgetPicks()
            }
            Recovery.GiveUp -> return finish(R.string.player_tv_gave_up)
        }
        put(from, play)
    }

    private fun learnSegments() {
        val id = session.episodeId
        if (session.segments.isNotEmpty()) return
        scope.launch {
            // Nice to have: without them the episode plays all the same.
            val found = try { world.segments(session) } catch (e: CancellationException) { throw e } catch (_: Exception) { return@launch }
            if (id == session.episodeId) session.segments = found
        }
    }

    private suspend fun tick() {
        val screen = session.screen ?: return
        session.sleepAt?.let { if (world.clock() >= it) { session.sleepAt = null; screen.pause() } }
        if (!session.onTv) return
        val length = screen.getDuration()
        if (length > 0) {
            val unknown = session.duration <= 0
            session.duration = length
            if (unknown) learnSegments()
        }
        if (screen.isPlaying()) session.everPlayed = true
        world.tick(session)
        if (!world.autoSkip || done || !session.onTv || !screen.isPlaying()) return
        val part = session.segments.skippableAt(screen.getCurrentPosition())
        if (part != null && session.skipped.add(part.startMs)) screen.seekTo(part.endMs)
    }

    fun togglePlay() = safely {
        val screen = session.screen
        if (!done && screen != null && session.onTv) if (screen.getPlayWhenReady()) screen.pause() else screen.play()
    }

    private fun place() = session.screen?.resumePoint ?: 0
    private fun length() = session.screen?.getDuration()?.takeIf { it > 0 } ?: session.duration

    private fun here() = Place(session.episodeId, place(), length())

    private fun keepPlace(last: Boolean) {
        if (session.onTv && length() > 0) world.save(here(), session.privateSession, last)
    }

    private fun letLeftGo() {
        left?.let { if (it.lengthMs > 0) world.save(it, session.privateSession, last = true) }
        left = null
    }

    /** The television is told to stop; [message] = why, when nobody asked for it. */
    fun finish(message: Int? = null) {
        if (done) return
        done = true
        try { letLeftGo(); keepPlace(last = true) } finally {
            session.screen?.events = null
            scope.cancel()
            world.over(session, message)
        }
    }

    /** The screen has it again, as it is. */
    fun give() {
        if (done) return
        done = true
        session.screen?.events = null
        scope.cancel()
    }
}

/** What to say to who finds that a video cannot go to a television. */
internal val TvObstacle.message: Int get() = when (this) {
    TvObstacle.FORMAT -> R.string.player_tv_format
    TvObstacle.SEPARATE_AUDIO -> R.string.player_tv_audio
    TvObstacle.PROTECTED -> R.string.player_tv_protected
    TvObstacle.LIVE -> R.string.player_tv_live
}
