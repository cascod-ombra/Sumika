package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import io.github.cascodombra.sumika.designsystem.components.LocalButtonGlass
import io.github.cascodombra.sumika.designsystem.components.LocalHeaderFade
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/**
 * A tab whose [header] stays in place while the [page] scrolls under it. The glass of the header blurs the
 * page, which it is not part of. The page leaves the header's height free at its top, so at rest nothing is hidden.
 * [scroll] is the first visible item of the page and how far it has gone: from it the title fades away, so
 * only the glass floats over the covers.
 */
@Composable
fun UnderHeader(header: @Composable () -> Unit, scroll: () -> Pair<Int, Int>, page: @Composable () -> Unit) {
    val glass = rememberHazeState()
    val reach = with(LocalDensity.current) { 32.dp.toPx() }
    val fade = { scroll().let { (item, offset) -> if (item > 0) 0f else (1f - offset / reach).coerceIn(0f, 1f) } }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().hazeSource(glass)) { page() }
        val color = SumikaColors.background
        Box(
            // Only softens what arrives at the top edge.
            Modifier.fillMaxWidth().background(
                Brush.verticalGradient(0f to color.copy(alpha = 0.85f), 0.5f to color.copy(alpha = 0.45f), 1f to color.copy(alpha = 0f)),
            ),
        ) {
            CompositionLocalProvider(LocalButtonGlass provides glass, LocalHeaderFade provides fade) { header() }
        }
    }
}

/** The same soft edge under the status bar, for a page whose list runs behind it. */
@Composable
fun StatusVeil(visible: Boolean) {
    if (!visible) return
    val color = SumikaColors.background
    Box(
        Modifier.fillMaxWidth().height(steadyStatusBarHeight() + 16.dp).background(
            Brush.verticalGradient(0f to color, 0.65f to color.copy(alpha = 0.85f), 1f to color.copy(alpha = 0f)),
        ),
    )
}
