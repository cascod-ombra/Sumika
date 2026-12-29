package io.github.cascodombra.sumika.anime.tv

import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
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

internal interface TvEvents {
    fun noSeek()
    fun ended(why: TvEnd)
    fun trouble(e: Throwable)
}

/** Why the television stopped being ours. */
enum class TvEnd { STOPPED_THERE, LOST, REFUSED }

/**
 * The television as a player, so that the screen and the system's media controls treat it like the one on the phone.
 * It asks the television how it is going once a second. Main thread only.
 */
@OptIn(UnstableApi::class)
internal class TvPlayer(
    private val remote: TvRemote, private val server: TvServer, watch: ((HomeNetwork?) -> Unit) -> AutoCloseable,
) : SimpleBasePlayer(Looper.getMainLooper()), TvScreen {
    private var missed: TvEnd? = null
    private var missedTrouble: Throwable? = null
    override var events: TvEvents? = null
        set(value) {
            field = value
            if (value == null) return
            missedTrouble?.let { missedTrouble = null; if (missed == null) value.trouble(it) }
            missed?.let { missed = null; value.ended(it) }
        }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var media: TvMedia? = null
    private var title = ""
    private var subtitles: String? = null
    private var subtitlesLate = 0
    private var play = false
    private var renew: (() -> TvMedia?)? = null
    private val attempts = TvAttempts()
    @Volatile private var online = true
    private var checking = false
    private var changedAt = 0L
    private var silent = false
    private var coast = false
    private var silentAt = 0L
    private var cameBackEmpty = false
    private var againAt = 0L
    private var askedAgain = false
    private var stoppedAt = 0L
    private var pausedAt = 0L
    /** When the television last said that this video was playing. */
    private var playingAt = 0L
    private var tryPlayAt = 0L
    private var recovering = false
    private var needsSend = false
    private val clock = TvClock()
    /** Whether this television says what it is playing: some never do. */
    private var names = false
    private var otherAt = 0L
    @Volatile private var version = 0
    private var offer = 0
    private var reopening: Job? = null
    private var wantedVolume: Int? = null
    private var settingVolume: Job? = null

    val healing get() = !ended && (!online || silent || checking || recovering || needsSend)


    /** Setting it starts the stream again from about where it was. */
    var shape = TvShape.FIT
        set(value) {
            if (field == value) return
            field = value
            if (canChange && phase != Player.STATE_ENDED && phase != Player.STATE_IDLE) send(resumePoint)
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
    @Volatile private var pendingSeek = -1L
    private var seekTries = 0
    private var seeking = false
    /** Where the episode was left, until the television gets there; -1 = nothing to protect. */
    private var leftAt = -1L

    /** What to remember as the point reached: not the start, if the television could not jump to where the episode was. */
    override val resumePoint: Long get() = maxOf(spotNow(), leftAt)

    /** The television takes a moment to obey: until then what it says is old. */
    private var askedAt = 0L
    private var heardAt = 0L
    private var said: String? = null
    private var ended = false
    /** No longer ours, whoever asked for it. */
    val over get() = ended

    private val watch = watch(::networkChanged)

    init {
        scope.launch {
            hearVolume()
            var turn = 0
            var asked = now()
            while (isActive) {
                val interval = if (silent && now() - heardAt >= 20_000) 5_000 else POLL_MS
                delay(if (silent) maxOf(1, interval - (now() - asked)) else interval)
                asked = now()
                if (ended) break
                if (media == null || phase == Player.STATE_ENDED) continue
                if ((!online || silent) && now() - heardAt >= SILENCE_MS) { end(TvEnd.LOST); continue }
                if (!online || reopening?.isActive == true) continue
                poll()
                if (online && !silent && !ended) {
                    if (wantedVolume != null) setVolume() else if (++turn % VOLUME_EVERY == 0) hearVolume()
                }
            }
        }
    }

    private fun networkChanged(home: HomeNetwork?) {
        if (ended) return
        val here = resumePoint
        online = home != null
        silent = false
        changedAt = now()
        checking = true
        stoppedAt = 0
        coast = false
        if (loading?.isActive == true || tryPlayAt != 0L) needsSend = true
        tryPlayAt = 0
        version++
        loading?.cancel()
        reopening?.cancel()
        remote.interrupt()
        if (media != null && phase != Player.STATE_ENDED) buffer(here)
        if (home == null) return
        remote.network = home
        // What failed without it does not count.
        attempts.reset()
        reopening = scope.launch {
            val same = withContext(line) { server.reopen(home.address) }
            if (!same) needsSend = true
        }
    }

    private fun buffer(at: Long) {
        moveTo(at)
        phase = Player.STATE_BUFFERING
        invalidateState()
    }

    /** Its own remote changes it too. What was just asked from here counts until the television has had time to obey. */
    private suspend fun hearVolume() {
        if (!online || wantedVolume != null || hasVolume && now() - volumeAt < 2_500) return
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
    fun load(media: TvMedia, title: String, subtitles: String?, lateMs: Int, startMs: Long, lengthMs: Long, play: Boolean, renew: (() -> TvMedia?)? = null) {
        this.renew = renew
        missedTrouble = null
        attempts.reset()
        againAt = 0
        silentAt = 0
        pausedAt = if (play) 0 else now()
        heardAt = now()
        this.media = media
        this.title = title
        this.subtitles = subtitles
        subtitlesLate = lateMs
        this.play = play
        length = (media as? TvMedia.Parts)?.durationMs ?: lengthMs
        leftAt = if (media is TvMedia.File && startMs > 3_000) startMs else -1
        send(startMs)
    }

    private fun heal() {
        if (ended) return
        val from = resumePoint
        askedAgain = false
        if (!play || !online) {
            needsSend = true
            buffer(from)
            return
        }
        val wait = attempts.nextDelayMs() ?: return end(TvEnd.LOST)
        send(from, wait = wait)
    }

    private fun send(from: Long, atLeast: Int = 0, wait: Long = 0) {
        val media = media ?: return
        if (ended) return
        if (loading?.isActive == true) {
            loading?.cancel()
            remote.interrupt()
        }
        version++
        val turn = ++offer
        val first = if (media is TvMedia.Parts) maxOf(media.indexAt(from), atLeast) else 0
        base = if (media is TvMedia.Parts) media.parts[first].startMs else 0
        pendingSeek = if (media is TvMedia.File && from > 3_000) from else -1
        seekTries = 0
        tryPlayAt = 0
        stoppedAt = 0
        playingAt = 0
        askedAgain = false
        cameBackEmpty = false
        clock.start(base)
        otherAt = 0
        started = false
        recovering = wait > 0
        coast = false
        silent = false
        needsSend = !online || reopening?.isActive == true
        checking = needsSend
        buffer(if (media is TvMedia.Parts && !recovering) base else from)
        if (needsSend) return
        val shift = base - subtitlesLate
        val shape = if (canChange) shape else TvShape.FIT
        val text = subtitles
        val renew = renew
        val title = title
        loading = scope.launch {
            if (recovering) {
                delay(wait)
                if (renew != null) sourceBack()
                if (!play) { needsSend = true; return@launch }
                // Somebody may have found something else to watch meanwhile.
                val showing = ask { remote.position() }?.uri
                if (showing != null && !nothing(showing) && !server.owns(showing)) return@launch end(TvEnd.STOPPED_THERE, leaveAlone = true)
                attempts.tried()
            }
            var retries = 0
            while (true) {
                try {
                    val srt = withContext(Dispatchers.IO) { text?.let { TvSubtitles.toSrt(it, shift) } }
                    putOnTv(media, title, length, first, srt, shape, renew, turn)
                    val asked = play
                    if (asked) startPlaying()
                    loadedAt = now()
                    askedAt = now()
                    heardAt = now()
                    // Paused while the television was still opening the video.
                    if (asked && !play) withContext(line) { runCatching { remote.pause() } } else if (!asked && play) startPlaying()
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    Log.w(TAG, "Load failed: $e")
                    if (recovering) {
                        if (e is NotListening && now() - heardAt < SILENCE_MS) attempts.spared()
                        return@launch heal()
                    }
                    if (e is TvRefused) return@launch end(TvEnd.REFUSED)
                    if (e !is IOException || ++retries > 2) return@launch end(TvEnd.LOST)
                    delay(2_000)
                }
            }
        }
    }

    /** Without the internet an attempt would be wasted. After a while it is made anyway: some networks never look right. */
    private suspend fun sourceBack() {
        val until = now() + SILENCE_MS
        while (play && now() < until && !withContext(Dispatchers.IO) { server.internet() }) delay(2_000)
    }

    private fun stopTelevision() {
        try { remote.stop() } catch (e: Exception) { Log.d(TAG, "Not stopped: $e") }
    }

    private suspend fun putOnTv(
        media: TvMedia, title: String, lengthMs: Long, first: Int, srt: String?, shape: TvShape, renew: (() -> TvMedia?)?, turn: Int,
    ) = withContext(line) {
        var offered: Triple<Long, String, String?>? = null
        plain.offer(remote.device.id, lengthMs) { told, details ->
            ensureActive()
            if (!details) Log.w(TAG, "Again without details")
            val (_, video, subs) = offered?.takeIf { it.first == told } ?: server.serve(media, first, srt, shape, renew, onTrouble = { e ->
                scope.launch { if (!ended && media === this@TvPlayer.media) events?.trouble(e) ?: run { missedTrouble = e } }
            }, onAskedAgain = {
                scope.launch { if (!ended && turn == offer) { askedAgain = true; againAt = now() } }
            }, lengthMs = told, clock = clock, onJumped = { at ->
                scope.launch { if (!ended && turn == offer) jumped(at) }
            }).let { (video, subs) -> Triple(told, video, subs) }.also {
                offered = it
                // Many televisions refuse a new video while one is on.
                ensureActive()
                stopTelevision()
                ensureActive()
            }
            remote.load(video, if (details) TvServer.didl(title, media, video, subs, told) else "")
        }
    }

    /** Its own remote went to another point of the stream, which now starts [at] there. */
    private fun jumped(at: Long) {
        // Before the first picture it only looks around.
        if (!started || phase == Player.STATE_ENDED || loading?.isActive == true) return
        Log.i(TAG, "Jumped to ${at / 1000} s")
        attempts.movedTo(-1)
        // The subtitles it has are counted from where the stream started.
        if (subtitles != null && base > 0) return send(at)
        base = at
        leftAt = -1
        clock.jumped(at)
        askedAt = now()
        stoppedAt = 0
        playingAt = 0
        askedAgain = false
        buffer(at)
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
        if (ended || phase == Player.STATE_ENDED || loading?.isActive == true) return
        val before = version
        val patience = if (silent) 1_000 else 5_000
        val state = ask { remote.state(patience) }
        val at = if (state == null || before != version) null else ask { remote.position(patience) }
        if (before != version || ended || !online) return
        if (state == null || at == null) return noAnswer()
        update(state, at)
    }

    private fun noAnswer() {
        stoppedAt = 0
        if (!silent) {
            coast = running() && !checking
            silent = true
            phase = Player.STATE_BUFFERING
            invalidateState()
        }
        if (now() - heardAt >= SILENCE_MS) end(TvEnd.LOST)
    }

    private suspend fun update(state: String, at: TvPosition) {
        val here = spotNow()
        val ours = server.owns(at.uri)
        val empty = nothing(at.uri)
        if (ours) names = true
        // One that never says what it plays is believed.
        val mine = ours || empty && !names
        val current = server.current(at.uri) || empty && !names
        server.heard()
        if (checking) changedAt = now()
        if (silent && !checking) {
            if (now() - heardAt > 5_000) silentAt = now()
            cameBackEmpty = !ours
        }
        silent = false
        coast = false
        heardAt = now()
        if (state != said) { said = state; Log.i(TAG, "Television: $state at ${at.positionMs / 1000} s, ${now() - loadedAt} ms after the start") }
        val stopped = state == "STOPPED" || state == "NO_MEDIA_PRESENT"
        val playing = state == "PLAYING"
        val paused = state == "PAUSED_PLAYBACK" || state == "PAUSED"
        val settled = now() - askedAt > 2_500
        if (playing && mine) playingAt = now()
        if (!stopped || !settled) stoppedAt = 0
        if (!stopped && started && !mine && (!empty || cameBackEmpty)) return end(TvEnd.STOPPED_THERE, leaveAlone = true)
        if (!stopped) cameBackEmpty = false

        if (checking && !(started && stopped)) {
            checking = false
            if (!empty && !ours && started) return end(TvEnd.STOPPED_THERE, leaveAlone = true)
            if (needsSend || !current || !playing && !paused) {
                if (!play && playing && mine) tell { remote.pause() }
                return heal()
            }
        }
        if (needsSend && !checking) {
            if (play) heal()
            else if (playing && mine && settled) { askedAt = now(); tell { remote.pause() } }
            else if (stopped && pausedFor() > 1_800_000) end(TvEnd.STOPPED_THERE)
            return
        }
        if (tryPlayAt != 0L) {
            if (playing || state == "TRANSITIONING") tryPlayAt = 0
            else if (now() - tryPlayAt >= 6_000) return send(here) else return
        }
        if (askedAgain && (!stopped || !started)) return heal()
        // Some take a while to say that the video has changed.
        if (!started || stopped || current || !ours) otherAt = 0
        else if (otherAt == 0L) otherAt = now()
        else if (now() - otherAt >= 10_000) return heal()
        // Until it settles, this phone knows better where the video is.
        when {
            playing -> return onPlaying(at, here, settled)
            paused && started -> {
                recovering = false
                phase = Player.STATE_READY
                if (settled) { play = false; if (pausedAt == 0L) pausedAt = now() }
                moveTo(if (settled) clock.episode(at.positionMs, here) else here)
            }
            state == "TRANSITIONING" && play && settled -> {
                if (!started && recovering && now() - loadedAt > 30_000) return heal()
                buffer(here)
            }
            stopped && !started -> {
                if (!play) phase = Player.STATE_READY
                else if (now() - loadedAt > 10_000 && plain.length(remote.device.id, length) > 0 &&
                    !recovering && !askedAgain && server.brokenAt == 0L && server.hungry == 0L
                ) {
                    Log.w(TAG, "Again without the length")
                    plain.remember(remote.device.id)
                    return send(resumePoint)
                } else if (now() - loadedAt > 30_000) {
                    if (recovering || askedAgain || server.brokenAt != 0L || server.hungry != 0L) return heal()
                    return end(TvEnd.REFUSED)
                }
            }
            // Many leave a video by themselves when the pause is long.
            stopped && settled && pausedFor() > 60_000 && (ours || empty) -> {
                checking = false
                needsSend = true
                phase = Player.STATE_READY
                moveTo(here)
            }
            stopped && settled -> return confirmStop(here, ours, empty)
        }
        invalidateState()
    }

    private suspend fun onPlaying(at: TvPosition, here: Long, settled: Boolean) {
        started = true
        recovering = false
        if (length <= 0 || media is TvMedia.File && at.durationMs > 0) length = maxOf(length, at.durationMs)
        if (pendingSeek >= 0) return seekWhenReady()
        phase = Player.STATE_READY
        if (settled) {
            play = true
            pausedAt = 0
            attempts.movedTo(at.positionMs)
            if (at.positionMs >= leftAt - 5_000) leftAt = -1
        }
        moveTo(if (settled) clock.episode(at.positionMs, here) else here)
        invalidateState()
    }

    private fun confirmStop(here: Long, ours: Boolean, empty: Boolean) {
        val decision = stopped(
            now(), here, length, server.finished, ours, empty, server.hungry, server.fedAt,
            server.brokenAt, server.cutAt, changedAt, silentAt, againAt, cameBackEmpty, stoppedAt,
            brokeAlone(media is TvMedia.Parts, server.sending, server.finished, server.cutAt, playingAt),
        )
        if (decision != TvStop.WAIT) checking = false
        when (decision) {
            TvStop.ENDED -> {
                if (length <= 0) length = here
                moveTo(length)
                phase = Player.STATE_ENDED
                invalidateState()
            }
            TvStop.LEAVE -> end(TvEnd.STOPPED_THERE, leaveAlone = true)
            TvStop.HEAL -> heal()
            TvStop.WAIT -> if (stoppedAt == 0L) { stoppedAt = now(); buffer(here) }
        }
    }

    private suspend fun seekWhenReady() {
        if (seeking || !online) return
        seeking = true
        try { seekFile() } finally { seeking = false }
    }

    private suspend fun seekFile() {
        val before = version
        val target = pendingSeek
        try {
            withContext(line) { if (online && before == version && pendingSeek == target) remote.seek(target) }
            if (before != version || pendingSeek != target) return
            pendingSeek = -1
            askedAt = now()
        } catch (e: IOException) {
            // Refused until the television has read enough of the file; after a while, better from the start than never.
            if (before != version) return
            if (++seekTries > 10 && pendingSeek == target) {
                pendingSeek = -1
                events?.noSeek()
            }
        }
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val here = resumePoint
        moveTo(here)
        coast = false
        val longPause = pausedFor() > 600_000
        play = playWhenReady
        askedAt = now()
        stoppedAt = 0
        pausedAt = if (play) 0 else now()
        tryPlayAt = 0
        when {
            phase == Player.STATE_ENDED && play -> send(0)
            !online || checking || silent -> needsSend = true
            loading?.isActive == true -> {}
            !play -> tell { remote.pause() }
            needsSend || askedAgain -> heal()
            media is TvMedia.Parts && (longPause || !server.sending && !server.finished) -> send(here)
            else -> {
                loadedAt = now()
                val probe = media is TvMedia.File && (longPause || !server.sending && !server.finished)
                if (probe) { tryPlayAt = now(); buffer(here) }
                tell { remote.play(if (probe) 5_000 else 30_000) }
            }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val target = if (positionMs == C.TIME_UNSET) 0 else positionMs.coerceIn(0, if (length > 0) length else Long.MAX_VALUE)
        leftAt = -1
        val parts = media as? TvMedia.Parts
        attempts.movedTo(-1)
        if (parts != null || phase == Player.STATE_ENDED || healing || loading?.isActive == true) {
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
        wantedVolume = volume
        setVolume()
        return Futures.immediateVoidFuture()
    }

    private fun setVolume() {
        if (!online || settingVolume?.isActive == true) return
        settingVolume = scope.launch {
            while (online) {
                val wanted = wantedVolume ?: return@launch
                ask { remote.volume(wanted) } ?: return@launch
                if (wantedVolume == wanted) wantedVolume = null
            }
        }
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
        Log.i(TAG, "Ended: $why")
        moveTo(spotNow())
        ended = true
        left = leaveAlone
        play = false
        invalidateState()
        events?.ended(why) ?: run { missed = why }
    }

    /** Somebody asked for it on this phone: like a stop from its own remote, and it is told so when released. */
    fun quit() = end(TvEnd.STOPPED_THERE)

    private fun close(stopThere: Boolean) {
        if (closed) return
        closed = true
        ended = true
        events = null
        watch.close()
        scope.cancel()
        remote.interrupt()
        server.close()
        // Outlives this player: the television must not go on with a video that is no longer served.
        @kotlin.OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        kotlinx.coroutines.GlobalScope.launch(line) {
            if (stopThere) stopTelevision()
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

    private fun pausedFor() = if (play || pausedAt == 0L) 0 else now() - pausedAt
    private fun nothing(uri: String) = uri.isBlank() || uri == "NOT_IMPLEMENTED"

    private fun running() = play && phase == Player.STATE_READY && !ended
    private fun spotNow(): Long {
        val until = when {
            running() -> now()
            coast && play && !ended -> minOf(now(), heardAt + 15_000)
            else -> return spot
        }
        val at = spot + (until - spotAt).coerceAtLeast(0)
        return if (length > 0) minOf(at, length) else at
    }
    private fun moveTo(ms: Long) { spot = ms; spotAt = now() }
    private fun now() = SystemClock.elapsedRealtime()

    private suspend fun <T> ask(question: () -> T): T? {
        if (!online || ended) return null
        val home = remote.network
        return withContext(line) {
            if (!online || remote.network !== home) null else runCatching(question).onFailure { Log.d(TAG, "No answer: $it") }.getOrNull()
        }
    }
    private fun tell(command: () -> Unit) {
        val before = version
        scope.launch { ask { if (before == version) command() } }
    }

    internal companion object {
        private const val TAG = "TvPlayer"
        private val plain = TvPlain<String>()

        /** One command at a time, in order, also across episodes: the "stop" of one must not land on the next. */
        private val line = Dispatchers.IO.limitedParallelism(1)
        private const val POLL_MS = 1_000L
        private const val VOLUME_EVERY = 5
        private const val SILENCE_MS = 600_000L
        private const val MAX_VOLUME = 100

        /** Televisions say "stopped" both at the end and when someone stops them. */
        fun nearEnd(at: Long, length: Long): Boolean = length > 0 && at >= length - maxOf(10_000L, length / 50)
    }
}
