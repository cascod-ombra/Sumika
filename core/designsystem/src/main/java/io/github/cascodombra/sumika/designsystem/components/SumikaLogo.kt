package io.github.cascodombra.sumika.designsystem.components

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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlinx.coroutines.delay

/** Sumika mark: an open book drawn with one brush stroke. Filled with white; tinted when drawn. */
val SumikaMark: ImageVector by lazy {
    ImageVector.Builder(
        name = "SumikaMark",
        defaultWidth = MARK_VIEWPORT_W.dp / 20,
        defaultHeight = MARK_VIEWPORT_H.dp / 20,
        viewportWidth = MARK_VIEWPORT_W,
        viewportHeight = MARK_VIEWPORT_H,
    ).addPath(
        pathData = addPathNodes(MARK_PATH),
        pathFillType = PathFillType.EvenOdd,
        fill = SolidColor(Color.White),
    ).build()
}

/** Colour of the logo inside the app. INK is the original off-white artwork. */
enum class LogoColor(val key: String, val color: Color?) {
    INK("ink", Color(0xFFF4F1EA)),
    ACCENT("accent", null),
    CRIMSON("crimson", Color(0xFFEE2A4A)),
    AMBER("amber", Color(0xFFF59E0B)),
    GREEN("green", Color(0xFF1DB954)),
    INDIGO("indigo", Color(0xFF8B8EF8)),
    LAVENDER("lavender", Color(0xFFA78BFA)),
    CYAN("cyan", Color(0xFF06B6D4));

    companion object {
        fun fromKey(key: String?): LogoColor = entries.firstOrNull { it.key == key } ?: INK
    }
}

/** Current logo colour as Compose state, so changing it in settings redraws every logo at once. */
object LogoState {
    var color by mutableStateOf(LogoColor.INK)
    /** INK is off-white on the black theme and near-black ink on the white one. */
    val tint: Color get() = when {
        color == LogoColor.INK && io.github.cascodombra.sumika.designsystem.theme.ThemeState.light -> Color(0xFF1C1B19)
        else -> color.color ?: SumikaColors.accent
    }
}

/** Logo [width] wide; the height follows the artwork's proportions. */
@Composable
fun SumikaLogo(width: Dp, modifier: Modifier = Modifier, tint: Color = LogoState.tint) {
    Image(
        SumikaMark,
        contentDescription = "Sumika",
        colorFilter = ColorFilter.tint(tint),
        modifier = modifier.width(width).aspectRatio(MARK_VIEWPORT_W / MARK_VIEWPORT_H),
    )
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
        SumikaLogo(150.dp, Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value })
    }
}

private const val BEAT_MS = 1040
private const val BEAT_START = 0.86f
