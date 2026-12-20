package io.github.cascodombra.sumika.designsystem.components

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** Glass veil: 15 % white on the black theme, 60 % white on the white one. */
val GlassTint: Color get() = if (io.github.cascodombra.sumika.designsystem.theme.ThemeState.light) Color.White.copy(alpha = 0.6f) else Color.White.copy(alpha = 0.15f)

/** Thin edge, like the light on the rim of a glass pane. */
val GlassEdge: Color get() = if (io.github.cascodombra.sumika.designsystem.theme.ThemeState.light) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.14f)

private val GlassFallback: Color get() = if (io.github.cascodombra.sumika.designsystem.theme.ThemeState.light) Color(0xF2F6F6F8) else Color(0xF02A2A2C)

/**
 * Vetro flottante (barra delle schede, pannelli): ombra morbida, il contenuto sotto sfocato e
 * velato, bordo chiaro sottile. Dove la sfocatura non c'è il velo diventa quasi pieno, così il
 * testo resta leggibile. La sfocatura si calcola a risoluzione ridotta: sotto un vetro sfocato la
 * differenza non si vede e la GPU lavora molto meno mentre si scorre.
 */
fun Modifier.sumikaGlass(
    state: HazeState,
    shape: Shape = RoundedCornerShape(50),
): Modifier = this
    .shadow(20.dp, shape, ambientColor = Color.Black.copy(alpha = 0.18f), spotColor = Color.Black.copy(alpha = 0.18f))
    .clip(shape)
    .hazeBlur(
        input = HazeInput.Sources(state),
        style = HazeBlurStyle {
            backgroundColor(SumikaColors.background)
            blurRadius(18.dp)
            noiseFactor(0f)
            colorEffects(listOf(HazeColorEffect.tint(GlassTint)))
            fallbackColorEffect(HazeColorEffect.tint(GlassFallback))
        },
        performanceMode = HazePerformanceMode.Fixed(0.5f),
    )
    .border(0.6.dp, GlassEdge, shape)
