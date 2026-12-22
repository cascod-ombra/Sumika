package io.github.cascodombra.sumika.ui.anime

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.theme.DarkColors
import io.github.cascodombra.sumika.ui.format.TimeFormat
import kotlinx.coroutines.delay

/** Which part of the settings sheet to show. */
internal enum class SheetMode { ALL, SUBTITLES, SPEED, EPISODES }

/** What the overlay shows and the actions it can ask the player for. */
internal class OverlayState(
    val title: String,
    val episode: String,
    val quality: String,
    val isPlaying: Boolean,
    val buffering: Boolean,
    val position: Long,
    val buffered: Long,
    val duration: Long,
    val speed: Float,
    val inPip: Boolean,
    val hasPrev: Boolean,
    val nextName: String?,
    val upNext: Boolean,
    val cues: String,
    val error: String?,
    val canChooseQuality: Boolean,
    val segments: List<io.github.cascodombra.sumika.anime.Segment> = emptyList(),
    val skip: io.github.cascodombra.sumika.anime.Segment? = null,
    val notice: String? = null,
    val seekSeconds: Int = 10,
    val introSeconds: Int = 85,
    val swapGestures: Boolean = false,
    val sub: SubStyle = SubStyle(19, 40, true, false),
    val sleeping: Boolean = false,
)

internal class OverlayActions(
    val back: () -> Unit,
    val playPause: () -> Unit,
    /** Loads the video again after an error, from where it stopped. */
    val retry: () -> Unit,
    val seekTo: (Long) -> Unit,
    val seekBy: (Long) -> Unit,
    val toggleFill: () -> Unit,
    val pip: (() -> Unit)?,
    val sheet: (SheetMode) -> Unit,
    val prev: () -> Unit,
    val next: () -> Unit,
    val cancelUpNext: () -> Unit,
    val skipSegment: () -> Unit = {},
)

private const val UP_NEXT_SECONDS = 5

/**
 * Everything drawn over the video: gradients, top bar, centre controls, seek bar, the action row,
 * gestures (tap, double tap to skip, vertical drags for brightness and volume), screen lock,
 * subtitles and the "Up next" card.
 */
@Composable
internal fun PlayerOverlay(
    s: OverlayState,
    a: OverlayActions,
    controls: Boolean,
    onControls: (Boolean) -> Unit,
    activity: Activity?,
) {
    val context = LocalContext.current
    var locked by remember { mutableStateOf(false) }
    var lockHint by remember { mutableStateOf(false) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var showRemaining by remember { mutableStateOf(false) }
    // Double-tap feedback: side (-1 left, 1 right), accumulated seconds, a key to restart the timer.
    var seekSide by remember { mutableIntStateOf(0) }
    var seekSeconds by remember { mutableIntStateOf(0) }
    var seekKey by remember { mutableIntStateOf(0) }
    // Vertical drag feedback.
    var gesture by remember { mutableStateOf<GestureKind?>(null) }
    var gestureLevel by remember { mutableFloatStateOf(0f) }
    val controlsNow by rememberUpdatedState(controls)

    LaunchedEffect(seekKey) { if (seekKey > 0) { delay(750); seekSide = 0; seekSeconds = 0 } }
    LaunchedEffect(lockHint) { if (lockHint) { delay(2_000); lockHint = false } }

    Box(
        Modifier.fillMaxSize()
            .pointerInput(locked, s.seekSeconds) {
                detectTapGestures(
                    onTap = { if (locked) lockHint = !lockHint else onControls(!controlsNow) },
                    onDoubleTap = { o ->
                        if (locked) return@detectTapGestures
                        val side = if (o.x < size.width / 2) -1 else 1
                        seekSeconds = if (seekSide == side) seekSeconds + s.seekSeconds else s.seekSeconds
                        seekSide = side
                        seekKey++
                        a.seekBy(side * s.seekSeconds * 1000L)
                    },
                )
            }
            .pointerInput(locked, s.inPip, s.swapGestures) {
                if (locked || s.inPip) return@pointerInput
                var kind: GestureKind? = null
                detectVerticalDragGestures(
                    onDragStart = { o ->
                        val left = o.x < size.width / 2
                        kind = if (left != s.swapGestures) GestureKind.BRIGHTNESS else GestureKind.VOLUME
                        gesture = kind
                        gestureLevel = kind!!.read(context, activity)
                    },
                    onVerticalDrag = { change, dy ->
                        change.consume()
                        val k = kind ?: return@detectVerticalDragGestures
                        gestureLevel = (gestureLevel - dy / (size.height * 0.8f)).coerceIn(0f, 1f)
                        k.write(context, activity, gestureLevel)
                    },
                    onDragEnd = { kind = null; gesture = null },
                    onDragCancel = { kind = null; gesture = null },
                )
            },
    ) {
        // Subtitles: lifted above the controls while they are visible.
        val subBottom by animateDpAsState(if (controls && !locked && !s.inPip) 150.dp else 28.dp, label = "subs")
        if (s.cues.isNotBlank()) {
            Text(
                s.cues,
                style = TextStyle(
                    color = if (s.sub.yellow) Color(0xFFFFE066) else Color.White,
                    fontSize = if (s.inPip) 10.sp else s.sub.size.sp,
                    fontWeight = if (s.sub.bold) FontWeight.Bold else FontWeight.Normal,
                    textAlign = TextAlign.Center, shadow = Shadow(Color.Black, blurRadius = 8f),
                ),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = subBottom, start = 48.dp, end = 48.dp)
                    .background(Color.Black.copy(alpha = s.sub.background / 100f), RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }

        if (s.buffering && s.error == null && !(controls && !locked)) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.align(Alignment.Center).size(52.dp))
        }

        SeekFeedback(seekSide, seekSeconds)
        gesture?.let { GestureIndicator(it, gestureLevel) }

        s.error?.let {
            Column(
                Modifier.align(Alignment.Center).padding(32.dp).widthIn(max = 420.dp)
                    .background(DarkColors.darkSurface.copy(alpha = 0.92f), RoundedCornerShape(18.dp)).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(it, color = Color.White, textAlign = TextAlign.Center, fontSize = 14.sp)
                Spacer(Modifier.height(12.dp))
                ActionPill(Icons.Rounded.Refresh, stringResource(R.string.update_retry), accent = !s.canChooseQuality) { a.retry() }
                if (s.canChooseQuality) {
                    Spacer(Modifier.height(8.dp))
                    ActionPill(Icons.Outlined.Tune, stringResource(R.string.player_try_other), accent = true) { a.sheet(SheetMode.ALL) }
                }
            }
        }

        // Locked: only a small unlock button, shown when the screen is tapped.
        AnimatedVisibility(locked && lockHint, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.CenterStart)) {
            Box(
                Modifier.padding(start = 28.dp).size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
                    .clickable { locked = false; lockHint = false; onControls(true) },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.LockOpen, stringResource(R.string.player_unlock), tint = Color.White) }
        }

        AnimatedVisibility(
            visible = controls && !locked && !s.inPip,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize()) {
                // Gradients instead of a flat grey veil: the picture stays readable in the middle.
                Box(Modifier.fillMaxWidth().height(150.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent))))
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(210.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))),
                )
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.15f)))

                TopBar(s, a)

                // Centre: big time while scrubbing, otherwise rewind / play / forward.
                if (scrub != null) {
                    val t = (scrub!! * s.duration).toLong()
                    Text(
                        TimeFormat.clock(t) + "  /  " + TimeFormat.clock(s.duration),
                        color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.Center)
                            .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(14.dp)).padding(horizontal = 18.dp, vertical = 8.dp),
                    )
                } else {
                    Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                        PlainControl(Icons.Rounded.Replay10, stringResource(R.string.player_rewind)) { a.seekBy(-s.seekSeconds * 1000L) }
                        Box(
                            Modifier.size(76.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.16f))
                                .clickable(onClick = a.playPause),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (s.buffering && s.error == null) {
                                CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(44.dp))
                            } else {
                                Icon(
                                    if (s.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    stringResource(if (s.isPlaying) R.string.player_pause else R.string.player_play),
                                    tint = Color.White, modifier = Modifier.size(50.dp),
                                )
                            }
                        }
                        PlainControl(Icons.Rounded.Forward10, stringResource(R.string.player_forward)) { a.seekBy(s.seekSeconds * 1000L) }
                    }
                }

                // Bottom: times, seek bar, action row.
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val shown = scrub?.let { (it * s.duration).toLong() } ?: s.position
                        Text(TimeFormat.clock(shown), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.weight(1f))
                        Text(
                            if (showRemaining && s.duration > 0) "-" + TimeFormat.clock((s.duration - shown).coerceAtLeast(0)) else TimeFormat.clock(s.duration),
                            color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { showRemaining = !showRemaining }.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    SeekBar(
                        position = s.position, buffered = s.buffered, duration = s.duration, segments = s.segments,
                        onScrub = { scrub = it; if (it != null) onControls(true) },
                        onSeek = a.seekTo,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionPill(Icons.Rounded.Lock, stringResource(R.string.player_lock)) { locked = true; lockHint = true; onControls(false) }
                        ActionPill(Icons.Rounded.Speed, formatSpeed(s.speed)) { a.sheet(SheetMode.SPEED) }
                        ActionPill(Icons.Outlined.AspectRatio, stringResource(R.string.player_resize_short), onClick = a.toggleFill)
                        if (s.skip == null) ActionPill(Icons.Rounded.FastForward, "+${s.introSeconds}s") { a.seekBy(s.introSeconds * 1000L) }
                        if (s.sleeping) Icon(Icons.Rounded.Bedtime, stringResource(R.string.player_sleep), tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(20.dp))
                        Spacer(Modifier.weight(1f))
                        if (s.hasPrev) {
                            IconButton(onClick = a.prev) { Icon(Icons.Rounded.SkipPrevious, stringResource(R.string.player_previous), tint = Color.White) }
                        }
                        if (s.nextName != null) {
                            ActionPill(Icons.Rounded.SkipNext, stringResource(R.string.player_next), accent = true, onClick = a.next)
                        }
                    }
                }
            }
        }

        // "Skip opening" stays reachable even with the controls hidden, as on streaming apps.
        val skipBottom by animateDpAsState(if (controls && !locked) 128.dp else 36.dp, label = "skip")
        AnimatedVisibility(
            visible = s.skip != null && !locked && !s.inPip && !s.upNext,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 28.dp, bottom = skipBottom),
        ) {
            val seg = s.skip
            Row(
                Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White).clickable(onClick = a.skipSegment)
                    .padding(horizontal = 18.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.SkipNext, null, tint = Color.Black, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (seg != null) skipLabel(seg) else "", color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
        AnimatedVisibility(
            visible = s.notice != null, enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 28.dp),
        ) {
            Text(
                s.notice.orEmpty(), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(50)).padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        AnimatedVisibility(
            visible = s.upNext && s.nextName != null && !s.inPip,
            enter = fadeIn() + scaleIn(initialScale = 0.9f), exit = fadeOut() + scaleOut(targetScale = 0.9f),
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(24.dp),
        ) {
            UpNextCard(s.nextName.orEmpty(), onPlay = a.next, onCancel = a.cancelUpNext)
        }
    }
}

@Composable
private fun TopBar(s: OverlayState, a: OverlayActions) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = a.back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), tint = Color.White) }
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(s.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.episode, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (s.quality.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        s.quality, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        modifier = Modifier.border1().padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
        IconButton(onClick = { a.sheet(SheetMode.EPISODES) }) { Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, stringResource(R.string.player_episodes), tint = Color.White) }
        IconButton(onClick = { a.sheet(SheetMode.SUBTITLES) }) { Icon(Icons.Outlined.ClosedCaption, stringResource(R.string.player_subtitles), tint = Color.White) }
        a.pip?.let { pip -> IconButton(onClick = pip) { Icon(Icons.Outlined.PictureInPictureAlt, stringResource(R.string.player_pip), tint = Color.White) } }
        IconButton(onClick = { a.sheet(SheetMode.ALL) }) { Icon(Icons.Outlined.Tune, stringResource(R.string.player_settings), tint = Color.White) }
    }
}

private fun Modifier.border1() = this
    .clip(RoundedCornerShape(4.dp))
    .background(Color.White.copy(alpha = 0.18f))

/** Thin seek bar with the buffered part; it grows while dragged. Tap or drag to seek. */
@Composable
private fun SeekBar(
    position: Long,
    buffered: Long,
    duration: Long,
    segments: List<io.github.cascodombra.sumika.anime.Segment>,
    onScrub: (Float?) -> Unit,
    onSeek: (Long) -> Unit,
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val active = drag != null
    val track by animateDpAsState(if (active) 6.dp else 3.dp, label = "track")
    val thumb by animateDpAsState(if (active) 18.dp else 12.dp, label = "thumb")
    val accent = DarkColors.accent
    val durationNow by rememberUpdatedState(duration)
    Box(
        Modifier.fillMaxWidth().height(32.dp)
            .pointerInput(Unit) {
                detectTapGestures { o ->
                    if (durationNow > 0) onSeek((o.x / size.width).coerceIn(0f, 1f).times(durationNow).toLong())
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> drag = (o.x / size.width).coerceIn(0f, 1f); onScrub(drag) },
                    onHorizontalDrag = { change, _ -> change.consume(); drag = (change.position.x / size.width).coerceIn(0f, 1f); onScrub(drag) },
                    onDragEnd = { drag?.let { if (durationNow > 0) onSeek((it * durationNow).toLong()) }; drag = null; onScrub(null) },
                    onDragCancel = { drag = null; onScrub(null) },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val played = drag ?: if (duration > 0) (position / duration.toFloat()).coerceIn(0f, 1f) else 0f
        val loaded = if (duration > 0) (buffered / duration.toFloat()).coerceIn(0f, 1f) else 0f
        Canvas(Modifier.fillMaxSize()) {
            val h = track.toPx()
            val y = size.height / 2 - h / 2
            val r = CornerRadius(h / 2)
            drawRoundRect(Color.White.copy(alpha = 0.25f), Offset(0f, y), Size(size.width, h), r)
            drawRoundRect(Color.White.copy(alpha = 0.45f), Offset(0f, y), Size(size.width * loaded, h), r)
            // Openings, endings and recaps: amber stretches with small gaps at their edges.
            if (duration > 0) segments.filter { it.skippable }.forEach { seg ->
                val x0 = size.width * (seg.startMs / duration.toFloat()).coerceIn(0f, 1f)
                val x1 = size.width * (seg.endMs / duration.toFloat()).coerceIn(0f, 1f)
                drawRect(Color(0xFFFFC857).copy(alpha = 0.75f), Offset(x0, y), Size((x1 - x0).coerceAtLeast(1f), h))
            }
            drawRoundRect(accent, Offset(0f, y), Size(size.width * played, h), r)
            if (duration > 0) segments.forEach { seg ->
                listOf(seg.startMs, seg.endMs).forEach { t ->
                    val x = size.width * (t / duration.toFloat())
                    if (x > 2f && x < size.width - 2f) drawRect(Color.Black, Offset(x - 1.5f, y - 1f), Size(3f, h + 2f))
                }
            }
            drawCircle(accent, thumb.toPx() / 2, Offset(size.width * played, size.height / 2))
        }
    }
}

/** Ripple-like badge on the side that was double tapped, with the seconds skipped so far. */
@Composable
private fun SeekFeedback(side: Int, seconds: Int) {
    val visible = side != 0
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible, enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(if (side < 0) Alignment.CenterStart else Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.32f),
        ) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(
                        if (side < 0) listOf(Color.White.copy(alpha = 0.16f), Color.Transparent)
                        else listOf(Color.Transparent, Color.White.copy(alpha = 0.16f)),
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (side < 0) Icons.Rounded.FastRewind else Icons.Rounded.FastForward, null, tint = Color.White, modifier = Modifier.size(36.dp))
                    Text(stringResource(R.string.player_seconds, seconds), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

internal enum class GestureKind {
    BRIGHTNESS, VOLUME;

    fun read(context: Context, activity: Activity?): Float = when (this) {
        BRIGHTNESS -> activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0 }
            ?: runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
        VOLUME -> context.audio().let { it.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / it.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
    }

    fun write(context: Context, activity: Activity?, level: Float) {
        when (this) {
            BRIGHTNESS -> activity?.window?.let { w ->
                w.attributes = w.attributes.apply { screenBrightness = level.coerceIn(0.01f, 1f) }
            }
            VOLUME -> context.audio().let {
                val max = it.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                it.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max).toInt().coerceIn(0, max), 0)
            }
        }
    }
}

private fun Context.audio() = getSystemService(Context.AUDIO_SERVICE) as AudioManager

/** Restores the system brightness when the player closes. */
internal fun Activity.resetPlayerBrightness() {
    window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
}

@Composable
private fun GestureIndicator(kind: GestureKind, level: Float) {
    val animated by animateFloatAsState(level, label = "level")
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(if (kind == GestureKind.BRIGHTNESS) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = 56.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(22.dp)).padding(vertical = 14.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                if (kind == GestureKind.BRIGHTNESS) Icons.Rounded.BrightnessMedium else Icons.AutoMirrored.Rounded.VolumeUp,
                stringResource(if (kind == GestureKind.BRIGHTNESS) R.string.player_brightness else R.string.player_volume),
                tint = Color.White, modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.height(10.dp))
            Box(Modifier.width(6.dp).height(120.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.25f)), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.fillMaxWidth().fillMaxHeight(animated).background(DarkColors.accent))
            }
            Spacer(Modifier.height(8.dp))
            Text("${(level * 100).toInt()}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** End of episode: plays the next one after a short countdown unless cancelled. */
@Composable
private fun UpNextCard(name: String, onPlay: () -> Unit, onCancel: () -> Unit) {
    var left by remember(name) { mutableIntStateOf(UP_NEXT_SECONDS) }
    LaunchedEffect(name) {
        while (left > 0) { delay(1_000); left-- }
        onPlay()
    }
    val progress by animateFloatAsState(1f - left / UP_NEXT_SECONDS.toFloat(), label = "upnext")
    Column(
        Modifier.width(300.dp).clip(RoundedCornerShape(18.dp)).background(DarkColors.darkSurface.copy(alpha = 0.95f)).padding(16.dp),
    ) {
        Text(stringResource(R.string.player_up_next_in, left), color = DarkColors.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.2f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(DarkColors.accent))
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill(Icons.Rounded.PlayArrow, stringResource(R.string.player_play_now), accent = true, onClick = onPlay)
            ActionPill(null, stringResource(R.string.cancel), onClick = onCancel)
        }
    }
}

@Composable
private fun PlainControl(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(56.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(38.dp))
    }
}

@Composable
private fun ActionPill(icon: ImageVector?, label: String, accent: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (accent) DarkColors.accent else Color.White.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (accent) DarkColors.onAccent else Color.White
        if (icon != null) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

internal fun formatSpeed(s: Float): String =
    (if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString()) + "x"

@Composable
private fun skipLabel(seg: io.github.cascodombra.sumika.anime.Segment): String = when (seg.type) {
    eu.kanade.tachiyomi.animesource.model.ChapterType.Opening, eu.kanade.tachiyomi.animesource.model.ChapterType.MixedOp -> stringResource(R.string.player_skip_opening)
    eu.kanade.tachiyomi.animesource.model.ChapterType.Ending -> stringResource(R.string.player_skip_ending)
    eu.kanade.tachiyomi.animesource.model.ChapterType.Recap -> stringResource(R.string.player_skip_recap)
    eu.kanade.tachiyomi.animesource.model.ChapterType.Other -> stringResource(R.string.player_skip_part)
}
