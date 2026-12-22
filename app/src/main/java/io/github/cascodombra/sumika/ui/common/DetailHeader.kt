package io.github.cascodombra.sumika.ui.common

import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.components.LocalButtonGlass
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.RowScope
import dev.chrisbanes.haze.rememberHazeState
import dev.chrisbanes.haze.hazeSource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** One line under the title: an icon and a short text. */
data class HeaderLine(val icon: ImageVector, val text: String)

/**
 * Top of a series page: the cover image softly behind everything, the sharp cover with
 * rounded corners on the left, and on its right the title, a few facts and global search.
 */
@Composable
fun DetailHeader(
    title: String,
    cover: Any?,
    backdrop: Any?,
    lines: List<HeaderLine>,
    onGlobalSearch: () -> Unit,
    topBar: @Composable RowScope.() -> Unit,
) {
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val glass = rememberHazeState()
    Box(Modifier.fillMaxWidth()) {
        // Cover and veil together: what the glass buttons on top of them blur.
        Box(Modifier.matchParentSize().hazeSource(glass)) {
        AsyncImage(
            model = backdrop,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
            modifier = Modifier.matchParentSize().background(SumikaColors.cardSurface).blur(16.dp),
        )
        // A veil in the page colour keeps the picture visible and the text readable in both themes.
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(
                    // Three stops, not more: with four the software renderer of the emulator crashes when the page opens.
                    0f to SumikaColors.background.copy(alpha = 0.54f),
                    0.70f to SumikaColors.background.copy(alpha = 0.76f),
                    1f to SumikaColors.background,
                ),
            ),
        )
        }
        Column(Modifier.fillMaxWidth().statusBarsPadding()) {
            CompositionLocalProvider(LocalButtonGlass provides glass) {
                // 48 dp to touch, 42 to see: 13 dp here puts the circles on the 16 dp margin of the page.
                Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 4.dp)) { topBar() }
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp)) {
                AsyncImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(if (wide) 170.dp else 128.dp, if (wide) 250.dp else 188.dp)
                        .shadow(14.dp, RoundedCornerShape(18.dp))
                        .clip(RoundedCornerShape(18.dp))
                        .background(SumikaColors.cardSurface),
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f).padding(top = 4.dp)) {
                    Text(
                        title,
                        color = SumikaColors.textPrimary,
                        fontSize = if (title.length > 40) 22.sp else 26.sp,
                        lineHeight = if (title.length > 40) 27.sp else 31.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(12.dp))
                    lines.forEach { l ->
                        Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(l.icon, null, tint = SumikaColors.textPrimary.copy(alpha = 0.85f), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                l.text, color = SumikaColors.textPrimary.copy(alpha = 0.85f), fontSize = 14.sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onGlobalSearch)
                            .padding(vertical = 6.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(SumikaIcons.Search, null, tint = SumikaColors.textPrimary.copy(alpha = 0.85f), modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.series_global_search), color = SumikaColors.textPrimary.copy(alpha = 0.85f), fontSize = 15.sp)
                    }
                }
            }
        }
    }
}
