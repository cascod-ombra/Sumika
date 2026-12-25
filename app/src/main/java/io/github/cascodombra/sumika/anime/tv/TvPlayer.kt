package io.github.cascodombra.sumika.anime.tv

import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why the television stopped being ours. */
enum class TvEnd { STOPPED_THERE, LOST, REFUSED }

/**
 * The television as a player, so that the screen and the system's media controls treat it like the one on the phone.
 * It asks the television how it is going once a second. Main thread only.
 */
@OptIn(UnstableApi::class)
internal class TvPlayer(private val remote: TvRemote, private val server: TvServer, private val onNoSeek: () -> Unit, private val onEnd: (TvEnd) -> Unit) : SimpleBasePlayer(Looper.getMainLooper()) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var media: TvMedia? = null
    private var title = ""
    private var subtitles: String? = null
    private var subtitlesLate = 0
    private var play = false

    /** Setting it starts the stream again from about where it was. */
    var shape = TvShape.FIT
        set(value) {
            if (field == value) return
            field = value
            if (canChange && phase != Player.STATE_ENDED && phase != Player.STATE_IDLE) send(spotNow())
        }

    private val canChange get() = aspect?.let { !TsShape.fills(it) } == true

    /** How wide the picture is for its height; null if its shape cannot be changed. */
    val aspect: Double? get() = (media as? TvMedia.Parts)?.aspect
    private var phase = Player.STATE_IDLE
    private var length = 0L
    /** Where the stream now on the television starts in the episode. */
    private var base = 0L
    private var spot = 0L
    private var spotAt = 0L
    private var volume = 0
    private var hasVolume = false
    private var volumeAt = 0L

    private var loading: Job? = null
    private var started = false
    private var loadedAt = 0L
    private var pendingSeek = -1L
    private var seekTries = 0
    /** Where the episode was left, until the television gets there; -1 = nothing to protect. */
    private var leftAt = -1L

    /** What to remember as the point reached: not the start, if the television could not jump to where the episode was. */
    val resumePoint: Long get() = maxOf(spotNow(), leftAt)

    /** The television takes a moment to obey: until then what it says is old. */
    private var askedAt = 0L
    private var heardAt = 0L
    private var said: String? = null
    private var ended = false

    init {
        scope.launch {
            hearVolume()
            var turn = 0
            while (isActive) {
                delay(POLL_MS)
                poll()
                if (++turn % VOLUME_EVERY == 0) hearVolume()
            }
        }
    }

    /** Its own remote changes it too. What was just asked from here counts until the television has had time to obey. */
    private suspend fun hearVolume() {
        if (hasVolume && now() - volumeAt < 2_500) return
        val before = volumeAt
        val heard = ask { remote.volume() } ?: return
        if (before != volumeAt || hasVolume && heard == volume) return
        volume = heard
        hasVolume = true
        invalidateState()
    }

    /**
     * Puts a video on the television, with [subtitles] shown [lateMs] later (below zero = earlier).
     * [lengthMs] is the duration if already known, or 0.
     */
    fun load(media: TvMedia, title: String, subtitles: String?, lateMs: Int, startMs: Long, lengthMs: Long, play: Boolean) {
        this.media = media
        this.title = title
        this.subtitles = subtitles
        subtitlesLate = lateMs
        this.play = play
        length = (media as? TvMedia.Parts)?.durationMs ?: lengthMs
        leftAt = if (media is TvMedia.File && startMs > 3_000) startMs else -1
        send(startMs)
    }

    private fun send(from: Long, atLeast: Int = 0) {
        val media = media ?: return
        val first = if (media is TvMedia.Parts) maxOf(media.indexAt(from), atLeast) else 0
        base = if (media is TvMedia.Parts) media.parts[first].startMs else 0
        moveTo(if (media is TvMedia.Parts) base else from)
        pendingSeek = if (media is TvMedia.File && from > 3_000) from else -1
        seekTries = 0
        started = false
        phase = Player.STATE_BUFFERING
        loadedAt = now()
        askedAt = now()
        invalidateState()
        loading?.cancel()
        loading = scope.launch {
            try {
                val shift = base - subtitlesLate
                val shape = if (canChange) shape else TvShape.FIT
                val (video, subs) = withContext(Dispatchers.IO) { server.serve(media, first, subtitles?.let { TvSubtitles.toSrt(it, shift) }, shape) }
                withContext(line) {
                    // Many televisions refuse a new video while one is on.
                    runCatching { remote.stop() }
                    try {
                        remote.load(video, TvServer.didl(title, media, video, subs))
                    } catch (e: TvRefused) {
                        Log.w(TAG, "Again without details: ${e.message}")
                        remote.load(video, "")
                    }
                }
                val asked = play
                if (asked) startPlaying()
                loadedAt = now()
                askedAt = now()
                heardAt = now()
                // Paused while the television was still opening the video.
                if (asked && !play) withContext(line) { runCatching { remote.pause() } } else if (!asked && play) startPlaying()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // An answer to a request that has been replaced: it says nothing about the new one.
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Load failed: $e")
                end(if (e is TvRefused) TvEnd.REFUSED else TvEnd.LOST)
            }
        }
    }

    /** "Not now" (701) is common right after a new video. */
    private suspend fun startPlaying() {
        repeat(4) { i ->
            try {
                return withContext(line) { remote.play() }
            } catch (e: TvRefused) {
                if (e.code != 701 || i == 3) throw e
                delay(1_000)
            }
        }
    }

    private suspend fun poll() {
        if (media == null || ended || loading?.isActive == true) return
        val before = loadedAt
        val state = ask { remote.state() }
        val at = if (state == null) null else ask { remote.position() }
        if (before != loadedAt || loading?.isActive == true || ended) return
        if (state == null || at == null) {
            if (now() - heardAt > SILENCE_MS) end(TvEnd.LOST)
            return
        }
        heardAt = now()
        if (state != said) { said = state; Log.i(TAG, "Television: $state at ${at.positionMs / 1000} s, ${now() - loadedAt} ms after the start") }
        if (started && at.uri.startsWith("http") && !server.owns(at.uri)) return end(TvEnd.STOPPED_THERE, leaveAlone = true)
        val settled = now() - askedAt > 2_500
        // Until it settles, this phone knows better where the video is.
        val here = spotNow()
        when (state) {
            "PLAYING" -> {
                started = true
                if (length <= 0 || media is TvMedia.File && at.durationMs > 0) length = maxOf(length, at.durationMs)
                if (pendingSeek >= 0) return seekWhenReady()
                phase = Player.STATE_READY
                if (settled) play = true
                moveTo(if (settled) tvToEpisode(at.positionMs, base, here) else here)
                if (settled && at.positionMs >= leftAt - 5_000) leftAt = -1
            }
            "PAUSED_PLAYBACK" -> if (started) {
                phase = Player.STATE_READY
                if (settled) play = false
                moveTo(if (settled) tvToEpisode(at.positionMs, base, here) else here)
            }
            "TRANSITIONING" -> if (play && settled) { moveTo(spotNow()); phase = Player.STATE_BUFFERING }
            "STOPPED", "NO_MEDIA_PRESENT" -> when {
                !started -> {
                    // Loaded while paused: nothing is wrong, it waits.
                    if (!play) phase = Player.STATE_READY
                    else if (now() - loadedAt > 30_000) return end(TvEnd.REFUSED)
                }
                !settled -> {}
                nearEnd(spotNow(), length) -> { moveTo(length); phase = Player.STATE_ENDED }
                else -> return end(TvEnd.STOPPED_THERE)
            }
        }
        invalidateState()
    }

    private suspend fun seekWhenReady() {
        val target = pendingSeek
        try {
            withContext(line) { remote.seek(target) }
            if (pendingSeek == target) pendingSeek = -1
            askedAt = now()
        } catch (e: IOException) {
            // Refused until the television has read enough of the file; after a while, better from the start than never.
            if (++seekTries > 10 && pendingSeek == target) {
                pendingSeek = -1
                onNoSeek()
            }
        }
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        moveTo(spotNow())
        play = playWhenReady
        askedAt = now()
        if (phase == Player.STATE_ENDED && playWhenReady) send(0)
        else if (loading?.isActive != true) tell { if (playWhenReady) { loadedAt = now(); remote.play() } else remote.pause() }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val target = if (positionMs == C.TIME_UNSET) 0 else positionMs.coerceIn(0, if (length > 0) length else Long.MAX_VALUE)
        leftAt = -1
        val parts = media as? TvMedia.Parts
        if (parts != null || phase == Player.STATE_ENDED) {
            // Only the start of a piece can be reached: going forward must never land behind.
            val here = spotNow()
            val short = parts != null && phase != Player.STATE_ENDED && target > here && parts.parts[parts.indexAt(target)].startMs <= here
            val next = if (short) parts.indexAt(target) + 1 else 0
            // Already in the last piece: there is nothing further on to jump to.
            if (!short || next <= parts.parts.lastIndex) send(target, next)
        } else {
            moveTo(target)
            askedAt = now()
            pendingSeek = target
            seekTries = 0
            if (started) scope.launch { seekWhenReady() }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        volume = deviceVolume.coerceIn(0, MAX_VOLUME)
        volumeAt = now()
        val wanted = volume
        tell { remote.volume(wanted) }
        return Futures.immediateVoidFuture()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> = handleSetDeviceVolume(volume + 2, flags)
    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> = handleSetDeviceVolume(volume - 2, flags)
    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleStop(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleRelease(): ListenableFuture<*> {
        close(stopThere = !ended || !left)
        return Futures.immediateVoidFuture()
    }

    private var left = false
    private var closed = false

    private fun end(why: TvEnd, leaveAlone: Boolean = false) {
        if (ended) return
        moveTo(spotNow())
        ended = true
        left = leaveAlone
        play = false
        invalidateState()
        onEnd(why)
    }

    private fun close(stopThere: Boolean) {
        if (closed) return
        closed = true
        ended = true
        scope.cancel()
        // Outlives this player: the television must not go on with a video that is no longer served.
        @kotlin.OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        kotlinx.coroutines.GlobalScope.launch(line) {
            if (stopThere) runCatching { remote.stop() }
            server.close()
        }
    }

    override fun getState(): State {
        val commands = Player.Commands.Builder()
            .addAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD)
            .addAll(Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA, Player.COMMAND_STOP, Player.COMMAND_RELEASE)
            .addIf(Player.COMMAND_GET_DEVICE_VOLUME, hasVolume)
            .addIf(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, hasVolume)
            .addIf(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS, hasVolume)
            .build()
        val state = State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(play, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(MAX_VOLUME).build())
            .setDeviceVolume(volume)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
        if (media == null) return state.setPlaybackState(Player.STATE_IDLE).build()
        return state
            .setPlaylist(listOf(MediaItemData.Builder("tv").setMediaItem(MediaItem.EMPTY).setIsSeekable(true).setDurationUs(if (length > 0) length * 1000 else C.TIME_UNSET).build()))
            .setPlaybackState(phase)
            .setContentPositionMs { spotNow() }
            .build()
    }

    private fun running() = play && phase == Player.STATE_READY && !ended
    private fun spotNow(): Long = if (running()) (spot + now() - spotAt).let { if (length > 0) minOf(it, length) else it } else spot
    private fun moveTo(ms: Long) { spot = ms; spotAt = now() }
    private fun now() = SystemClock.elapsedRealtime()

    private suspend fun <T> ask(question: () -> T): T? = withContext(line) { runCatching(question).onFailure { Log.d(TAG, "No answer: $it") }.getOrNull() }
    private fun tell(command: () -> Unit) { scope.launch { ask(command) } }

    internal companion object {
        private const val TAG = "TvPlayer"

        /** One command at a time, in order, also across episodes: the "stop" of one must not land on the next. */
        private val line = Dispatchers.IO.limitedParallelism(1)
        private const val POLL_MS = 1_000L
        private const val VOLUME_EVERY = 5
        private const val SILENCE_MS = 18_000L
        private const val MAX_VOLUME = 100

        /**
         * Time in the episode from what the television says. A stream that starts halfway is counted from its own
         * beginning by most, and by the times written inside it by some: the one closer to [expected] is right.
         */
        fun tvToEpisode(tv: Long, base: Long, expected: Long): Long =
            if (base == 0L || kotlin.math.abs(tv + base - expected) <= kotlin.math.abs(tv - expected)) tv + base else tv

        /** Televisions say "stopped" both at the end and when someone stops them. */
        fun nearEnd(at: Long, length: Long): Boolean = length > 0 && at >= length - maxOf(10_000L, length / 50)
    }
}
