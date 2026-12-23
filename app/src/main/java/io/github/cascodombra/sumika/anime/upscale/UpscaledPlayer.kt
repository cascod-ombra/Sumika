package io.github.cascodombra.sumika.anime.upscale

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener

/**
 * The player as the screen sees it. The screen hands over its SurfaceView as always; this decides whether the decoder
 * writes on it directly (nothing else exists then) or through [UpscaleRenderer]. The change happens while playing,
 * without loading the video again. Main thread only; [close] before the player is released.
 */
@OptIn(UnstableApi::class)
class UpscaledPlayer(private val context: Context, private val player: ExoPlayer) : ForwardingPlayer(player) {
    /** What is in use now, for the player's menu. */
    var decision by mutableStateOf(UpscaleDecision(false, UpscaleLevel.OFF, UpscaleLimit.NONE))
        private set

    var choice: UpscaleLevel = UpscaleLevel.OFF
        set(value) {
            if (field == value) return
            field = value
            // Asked again on purpose: tried again on purpose.
            endurance.forget()
            supported = true
            watchPower(value != UpscaleLevel.OFF)
            update()
        }

    var pictureInPicture = false
        set(value) { if (field != value) { field = value; update() } }

    private val endurance = Endurance()
    private var supported = true
    private var view: SurfaceView? = null
    private var width = 0
    private var height = 0
    private var hasSurface = false
    private var renderer: UpscaleRenderer? = null
    private var video = VideoSize.UNKNOWN
    private var speed = 1f
    private var hintedRate = 0f
    private var switchedAt = -SWITCH_MS
    private var closed = false

    private val power = context.getSystemService(PowerManager::class.java)
    private var watching = false
    private var thermalListener: Any? = null
    private val saver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = update()
    }

    private val events = object : Player.Listener {
        override fun onVideoSizeChanged(size: VideoSize) {
            if (size.width <= 0 || size.height <= 0) return
            video = size
            renderer?.video(size.width, size.height)
            update()
        }
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { renderer?.calm() }
        override fun onPlaybackParametersChanged(parameters: PlaybackParameters) {
            speed = parameters.speed
            renderer?.calm()
            update()
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) { renderer?.calm() }
    }

    private val surface = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = Unit
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            val fresh = !hasSurface
            if (fresh) hintedRate = 0f
            hasSurface = true
            width = w
            height = h
            renderer?.let { if (fresh) it.attach(holder.surface, w, h) else it.resize(w, h) }
            update()
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            hasSurface = false
            renderer?.detach()
        }
    }

    /** What the player sent to the screen. Frames the decoder was late with are not the GPU's fault. Read from the drawing thread. */
    @Volatile private var counters: DecoderCounters? = player.videoDecoderCounters
    private val decoder = object : AnalyticsListener {
        override fun onVideoEnabled(time: AnalyticsListener.EventTime, now: DecoderCounters) { counters = now }
    }

    init {
        player.addListener(events)
        player.addAnalyticsListener(decoder)
    }

    override fun setVideoSurfaceView(surfaceView: SurfaceView?) {
        if (surfaceView == null) return clearVideoSurfaceView(view)
        if (view === surfaceView) return
        forgetView()
        view = surfaceView
        surfaceView.holder.addCallback(surface)
        val frame = surfaceView.holder.surfaceFrame
        hasSurface = surfaceView.holder.surface?.isValid == true && frame.width() > 0
        if (hasSurface) { width = frame.width(); height = frame.height() }
        val r = renderer
        if (r == null) player.setVideoSurfaceView(surfaceView) else if (hasSurface) r.attach(surfaceView.holder.surface, width, height)
        update()
    }

    override fun clearVideoSurfaceView(surfaceView: SurfaceView?) {
        if (surfaceView == null || surfaceView !== view) return
        stopStage(backToView = false)
        player.clearVideoSurfaceView(surfaceView)
        forgetView()
    }

    private fun forgetView() {
        view?.holder?.removeCallback(surface)
        view = null
        hasSurface = false
    }

    private fun update() {
        if (closed) return
        endurance.load = video.width.toFloat() * video.height * speed
        val next = decideUpscale(
            UpscaleConditions(
                choice = choice,
                videoWidth = video.width,
                videoHeight = video.height,
                screenWidth = width,
                screenHeight = height,
                hdr = when (player.videoFormat?.colorInfo?.colorTransfer) {
                    C.COLOR_TRANSFER_ST2084, C.COLOR_TRANSFER_HLG -> true
                    else -> false
                },
                supported = supported,
                pictureInPicture = pictureInPicture,
                batterySaver = choice != UpscaleLevel.OFF && power?.isPowerSaveMode == true,
                thermal = if (watching && Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: 0 else 0,
                ceiling = endurance.ceiling,
            ),
        )
        if (next.attached && renderer == null) startStage() else if (!next.attached && renderer != null) stopStage(backToView = true)
        renderer?.level(next.level)
        // Starting may have failed: then [supported] is false and another update already said so.
        if (next.attached == (renderer != null)) decision = next
        hintFrameRate()
    }

    /** What Media3 does for the surface it writes on: here the screen would not know the video's rhythm. */
    private fun hintFrameRate() {
        if (Build.VERSION.SDK_INT < 30 || !hasSurface) return
        val fps = if (renderer == null) 0f else player.videoFormat?.frameRate?.takeIf { it > 0 }?.times(speed) ?: 0f
        if (fps == hintedRate) return
        hintedRate = fps
        val to = view?.holder?.surface?.takeIf { it.isValid } ?: return
        runCatching { to.setFrameRate(fps, if (fps == 0f) Surface.FRAME_RATE_COMPATIBILITY_DEFAULT else Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
    }

    /**
     * Some decoders refuse to change surface while playing, and playback stops. True: it was that, the stage is gone
     * for this player and the same video starts again from where it was.
     */
    fun recovers(error: PlaybackException): Boolean {
        val decoder = error.errorCode in 4000..4999 || error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_UNSPECIFIED || error.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK
        if (closed || !supported || !decoder || SystemClock.elapsedRealtime() - switchedAt > SWITCH_MS) return false
        Log.w("Upscaler", "The decoder refused the change", error)
        supported = false
        update()
        player.prepare()
        return true
    }

    private fun startStage() {
        val v = view ?: return
        switchedAt = SystemClock.elapsedRealtime()
        val r = UpscaleRenderer(context.assets, askedSoFar = { counters?.run { ensureUpdated(); renderedOutputBufferCount } ?: 0 }, onFailed = ::failed) { slow ->
            // Unless something else has changed the level since.
            if (decision.level == slow) { endurance.failed(slow); update() }
        }
        val input = r.open()
        if (input == null) {
            r.release()
            supported = false
            update()
            return
        }
        renderer = r
        r.video(video.width, video.height)
        // Returns when the decoder has left the view's surface, which can then be drawn on.
        player.setVideoSurface(input)
        if (hasSurface) r.attach(v.holder.surface, width, height)
    }

    private fun stopStage(backToView: Boolean) {
        val r = renderer ?: return
        renderer = null
        switchedAt = SystemClock.elapsedRealtime()
        val free = r.detach()
        val v = view
        if (backToView && v != null && free) {
            player.setVideoSurfaceView(v)
            r.release()
        } else {
            player.clearVideoSurface(r.input)
            // The view's surface is still held: handed over once it no longer is.
            r.release { if (backToView && !closed && renderer == null && view === v) player.setVideoSurfaceView(v) }
        }
    }

    private fun failed(level: UpscaleLevel) {
        // The heavier network may ask for more than this GPU has; the lighter one is tried before giving up.
        if (level == UpscaleLevel.HIGH) endurance.never(level) else supported = false
        stopStage(backToView = true)
        update()
    }

    private fun watchPower(on: Boolean) {
        if (on == watching) return
        watching = on
        if (on) {
            ContextCompat.registerReceiver(context, saver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        } else {
            context.unregisterReceiver(saver)
        }
        if (Build.VERSION.SDK_INT < 29) return
        if (on) {
            val listener = PowerManager.OnThermalStatusChangedListener { update() }
            power?.addThermalStatusListener(context.mainExecutor, listener)
            thermalListener = listener
        } else {
            (thermalListener as? PowerManager.OnThermalStatusChangedListener)?.let { power?.removeThermalStatusListener(it) }
            thermalListener = null
        }
    }

    private companion object {
        /** How long after a change of surface an error is taken as its fault. */
        const val SWITCH_MS = 5_000L
    }

    /** Before the player itself is released. */
    fun close() {
        if (closed) return
        closed = true
        watchPower(false)
        stopStage(backToView = false)
        player.removeListener(events)
        player.removeAnalyticsListener(decoder)
        forgetView()
    }
}
