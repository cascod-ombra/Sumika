package io.github.cascodombra.sumika.designsystem.components

import android.graphics.drawable.AnimatedVectorDrawable
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import io.github.cascodombra.sumika.designsystem.R
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlinx.coroutines.delay

/** Sumika mark: a rounded comic page cut into panels. Filled with white; tinted when drawn. */
val SumikaMark: ImageVector by lazy {
    ImageVector.Builder(
        name = "SumikaMark",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = MARK_SIZE,
        viewportHeight = MARK_SIZE,
    ).addGroup(translationX = -MARK_START, translationY = -MARK_START)
        .addPath(pathData = addPathNodes(MARK_PATH), fill = SolidColor(Color.White))
        .clearGroup()
        .build()
}

/** Square logo, in the accent of the theme unless [tint] says otherwise. */
@Composable
fun SumikaLogo(size: Dp, modifier: Modifier = Modifier, tint: Color = SumikaColors.accent) {
    Image(SumikaMark, contentDescription = "Sumika", colorFilter = ColorFilter.tint(tint), modifier = modifier.size(size))
}

/**
 * Logo per circa un secondo all'apertura: compare con un leggero ingrandimento e poi sfuma.
 * [onDone] lo toglie dalla composizione.
 */
@Composable
fun LaunchSplash(onDone: () -> Unit) {
    val scale = remember { Animatable(BEAT_START) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        // While the first screen is being built behind the logo, frames come late and an animation
        // started at once would stutter. Hold still until three smooth frames in a row (at most 0.7 s).
        val first = withFrameNanos { it }
        var previous = first
        var smooth = 0
        while (smooth < 3 && previous - first < 700_000_000L) {
            val now = withFrameNanos { it }
            smooth = if (now - previous < 20_000_000L) smooth + 1 else 0
            previous = now
        }
        // Two beats like a real heart, a strong one and a softer echo; the fade starts while the
        // second beat settles, so there is no still pause before the app shows.
        val up = CubicBezierEasing(0.35f, 0f, 0.25f, 1f)
        val down = CubicBezierEasing(0.33f, 0f, 0.15f, 1f)
        coroutineScope {
            launch {
                scale.animateTo(1.02f, keyframes {
                    durationMillis = BEAT_MS
                    BEAT_START at 0 using down
                    1f at 240 using up
                    1.085f at 350 using down
                    0.985f at 510 using up
                    1.05f at 615 using down
                    1f at 860 using LinearEasing
                })
            }
            launch {
                alpha.animateTo(0f, keyframes {
                    durationMillis = BEAT_MS
                    1f at 740 using FastOutLinearInEasing
                })
            }
        }
        onDone()
    }
    // Read only in the graphics layer: the animation redraws without recomposing.
    Box(
        Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }.background(SumikaColors.background),
        contentAlignment = Alignment.Center,
    ) {
        SumikaLogo(96.dp, Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value })
    }
}

private const val BEAT_MS = 1040
private const val BEAT_START = 0.86f

/** One beat of [BeatVeil], the time it stays on screen at least. */
const val VEIL_BEAT_MS = 620L

/**
 * The logo beating over a page that is being built. Unlike [LaunchSplash] it beats on the render thread, so
 * it does not stop while the main thread is busy with that page, which is exactly when it is needed.
 */
@Composable
fun BeatVeil(modifier: Modifier = Modifier) {
    val tint = SumikaColors.accent.toArgb()
    Box(modifier.background(SumikaColors.background).pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                ImageView(context).apply {
                    setImageResource(R.drawable.sumika_beat)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    // Before start(): the first tint makes a private copy of the drawing, and an animation already started would stay on the old one.
                    setColorFilter(tint)
                    (drawable as? AnimatedVectorDrawable)?.start()
                }
            },
            update = { it.setColorFilter(tint) },
            onRelease = { (it.drawable as? AnimatedVectorDrawable)?.stop() },
            modifier = Modifier.size(96.dp),
        )
    }
}
