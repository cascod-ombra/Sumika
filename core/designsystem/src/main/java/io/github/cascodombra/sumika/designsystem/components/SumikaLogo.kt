package io.github.cascodombra.sumika.designsystem.components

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
    val tint: Color get() = color.color ?: SumikaColors.accent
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
    val scale = remember { Animatable(0.82f) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        scale.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
        delay(250)
        alpha.animateTo(0f, tween(300))
        onDone()
    }
    Box(
        Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }.background(SumikaColors.background),
        contentAlignment = Alignment.Center,
    ) {
        SumikaLogo(150.dp, Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value })
    }
}
