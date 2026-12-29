package io.github.cascodombra.sumika.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import io.github.cascodombra.sumika.designsystem.theme.SumikaPalette
import io.github.cascodombra.sumika.designsystem.theme.ThemeState

/**
 * What glass is made of, in one place, so the tab bar, menus, dialogs, sheets and round buttons look
 * like the same material: the page behind blurred, a veil in the theme colour, light falling from the top
 * and a rim that is bright above and faint below. The colours behind are left as they are: made more vivid,
 * they stained the bar under every bright cover.
 */
class GlassLook(palette: SumikaPalette, val light: Boolean) {
    /** Colour of the pane where nothing can be blurred. */
    val solid: Color = palette.cardSurface
    val page: Color = palette.background

    /** Veil over the blur: dense enough to read small text even above a white cover. */
    val veil: Color = solid.copy(alpha = if (light) 0.78f else 0.82f)

    /** Veil of a menu: a little denser, its rows are read one by one. */
    val menu: Color = solid.copy(alpha = 0.84f)

    /** Pane of a dialog or a sheet: the system blurs and dims the app behind it. */
    val pane: Color = solid.copy(alpha = if (light) 0.90f else 0.82f)

    /** Same pane where the system does not blur (older phones, battery saver). */
    val paneSolid: Color = solid.copy(alpha = 0.98f)

    val sheen: Brush = Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (light) 0.45f else 0.09f),
        0.55f to Color.Transparent,
    )
    val rim: Brush = Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (light) 0.95f else 0.34f),
        0.5f to (if (light) palette.textPrimary.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.10f)),
        1f to (if (light) palette.textPrimary.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.06f)),
    )
    /** Pill under the open tab, and its icon: a coloured accent on its own tint is too faint on dark glass. */
    val pill: Color = palette.accent.copy(alpha = if (light) 0.13f else 0.22f)
    val onPill: Color = if (light) palette.accent else palette.textPrimary
    val shadow: Color = Color.Black.copy(alpha = if (light) 0.16f else 0.45f)
}

private val looks = HashMap<SumikaPalette, GlassLook>()

/** Glass of the current theme. */
val Glass: GlassLook get() = ThemeState.choice.let { c -> looks.getOrPut(c.palette) { GlassLook(c.palette, c.light) } }

/** Glass of the pages that stay dark (reader, player). */
val GlassDark: GlassLook get() = ThemeState.darkPalette.let { p -> looks.getOrPut(p) { GlassLook(p, false) } }

/** What floating glass blurs: the page under it. Null where there is no page to blur (inside a sheet or a dialog). */
val LocalGlassSource = compositionLocalOf<HazeState?> { null }

/** What the buttons of a header blur: the picture or the page under them. The source of the tab bar would include the buttons themselves. */
val LocalButtonGlass = compositionLocalOf<HazeState?> { null }

/**
 * Floating glass (tab bar, menus, round buttons). The blur is computed at half size: under blurred glass
 * the difference cannot be seen and the GPU works much less while scrolling. With no [state] the pane is
 * almost solid, so text stays readable.
 */
fun Modifier.sumikaGlass(
    state: HazeState?,
    shape: Shape = RoundedCornerShape(50),
    look: GlassLook = Glass,
    elevation: Dp = 18.dp,
    blur: Dp = 26.dp,
    veil: Color = look.veil,
): Modifier = this
    .then(if (elevation > 0.dp) Modifier.shadow(elevation, shape, ambientColor = look.shadow, spotColor = look.shadow) else Modifier)
    .clip(shape)
    .then(
        if (state == null) Modifier.drawWithContent { drawRect(look.paneSolid); drawContent() }
        else Modifier.hazeBlur(
            input = HazeInput.Sources(state),
            style = HazeBlurStyle {
                backgroundColor(look.page)
                blurRadius(blur)
                noiseFactor(0f)
                colorEffects(listOf(HazeColorEffect.tint(veil)))
                fallbackColorEffect(HazeColorEffect.tint(look.paneSolid.compositeOver(look.page)))
            },
            performanceMode = HazePerformanceMode.Fixed(0.5f),
        ),
    )
    .drawWithContent { drawRect(look.sheen); drawContent() }
    .border(0.8.dp, look.rim, shape)

/**
 * Glass for a control that sits on the page itself, with nothing behind it to blur: a see-through [tint],
 * the light from the top and the thin bright rim of [sumikaGlass].
 */
fun Modifier.tintedGlass(shape: Shape, tint: Color): Modifier = this
    .clip(shape)
    .background(tint)
    .drawWithContent { drawRect(Glass.sheen); drawContent() }
    .border(0.8.dp, Glass.rim, shape)

/** Round glass button that floats over a picture or a page (back, refresh, menu). 48 dp to touch. */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    source: HazeState? = LocalButtonGlass.current,
    look: GlassLook = Glass,
    tint: Color = ThemeState.palette.textPrimary,
    onClick: () -> Unit,
) {
    GlassButton(onClick, modifier, source, look) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/** [GlassIconButton] with anything inside it: an icon with its dot, a wheel. */
@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    source: HazeState? = LocalButtonGlass.current,
    look: GlassLook = Glass,
    content: @Composable () -> Unit,
) {
    Box(modifier.size(48.dp), contentAlignment = Alignment.Center) {
        IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
            Box(Modifier.size(42.dp).sumikaGlass(source, CircleShape, look, elevation = 0.dp, blur = 14.dp), contentAlignment = Alignment.Center) {
                content()
            }
        }
    }
}
