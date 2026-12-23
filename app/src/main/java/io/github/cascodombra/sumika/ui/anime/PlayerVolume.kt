package io.github.cascodombra.sumika.ui.anime

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import kotlin.math.roundToInt

/** The volume of this device. It follows the volume keys too, and listens only while it is on screen. */
@Composable
internal fun PhoneVolume(before: MutableFloatState, onHold: (Boolean) -> Unit, onTouch: () -> Unit) {
    val context = LocalContext.current
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    // Some devices let nobody change it (cars, some boxes).
    if (audio.isVolumeFixed) return
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    fun read() = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()
    var level by remember { mutableFloatStateOf(read()) }
    DisposableEffect(Unit) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { level = read() }
        }
        context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    VolumePill(level, before, live = true, onHold = onHold, onTouch = onTouch) {
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (it * max).roundToInt(), 0) }
        level = read()
    }
}

/**
 * A speaker to mute and a line to drag or tap. [level] is 0 to 1. With [live] every movement counts, otherwise only
 * where the finger is lifted. [onHold] tells when a finger is on it, [onTouch] that it was used. [before] is where unmuting goes back to: it lives
 * longer than this, which leaves with the controls.
 */
@Composable
internal fun VolumePill(level: Float, before: MutableFloatState, live: Boolean, onHold: (Boolean) -> Unit, onTouch: () -> Unit, onLevel: (Float) -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    // Not while dragging: on the way to nothing it passes by almost nothing.
    SideEffect { if (drag == null && level > 0f) before.floatValue = level }
    val set by rememberUpdatedState(onLevel)
    val hold by rememberUpdatedState(onHold)
    val touch by rememberUpdatedState(onTouch)
    // Gone under the finger, as when the television stops: nobody would say it was lifted.
    DisposableEffect(Unit) { onDispose { if (drag != null) hold(false) } }
    val now = drag ?: level
    val muted = now <= 0f
    // Small phones have the other buttons to fit too.
    val width = if (LocalConfiguration.current.screenWidthDp >= 720) 112.dp else 64.dp
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.14f)).height(32.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (muted) SumikaIcons.Muted else SumikaIcons.Volume, stringResource(if (muted) R.string.player_unmute else R.string.player_mute), tint = Color.White,
            modifier = Modifier.clickable { onTouch(); set(if (muted) before.floatValue else 0f) }.fillMaxHeight().padding(start = 12.dp, end = 6.dp).size(18.dp),
        )
        val name = stringResource(R.string.player_volume)
        Canvas(
            Modifier.padding(end = 6.dp).width(width + 16.dp).fillMaxHeight()
                .semantics {
                    contentDescription = name
                    progressBarRangeInfo = ProgressBarRangeInfo(now, 0f..1f)
                    setProgress { set(it.coerceIn(0f, 1f)); true }
                }
                .pointerInput(Unit) {
                    val side = 8.dp.toPx()
                    detectTapGestures { touch(); set(((it.x - side) / (size.width - 2 * side)).coerceIn(0f, 1f)) }
                }
                .pointerInput(live) {
                    val side = 8.dp.toPx()
                    fun at(x: Float) = ((x - side) / (size.width - 2 * side)).coerceIn(0f, 1f)
                    detectHorizontalDragGestures(
                        onDragStart = { hold(true); drag = at(it.x) },
                        onHorizontalDrag = { change, _ -> change.consume(); drag = at(change.position.x).also { if (live) set(it) } },
                        onDragEnd = { drag?.let { if (!live) set(it) }; drag = null; hold(false); touch() },
                        onDragCancel = { drag = null; hold(false); touch() },
                    )
                },
        ) {
            val side = 8.dp.toPx()
            val long = size.width - 2 * side
            val h = 3.dp.toPx()
            val y = size.height / 2 - h / 2
            drawRoundRect(Color.White.copy(alpha = 0.3f), Offset(side, y), Size(long, h), CornerRadius(h / 2))
            drawRoundRect(Color.White, Offset(side, y), Size(long * now, h), CornerRadius(h / 2))
            drawCircle(Color.White, (if (drag != null) 7.dp else 5.dp).toPx(), Offset(side + long * now, size.height / 2))
        }
    }
}
