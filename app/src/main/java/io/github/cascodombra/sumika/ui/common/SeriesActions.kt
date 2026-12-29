package io.github.cascodombra.sumika.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import dev.chrisbanes.haze.HazeState
import io.github.cascodombra.sumika.designsystem.components.sumikaGlass
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.tintedGlass
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.tracking.TrackingButton

/**
 * Commands of a series page, the same for manga and anime: one wide button that names the chapter or
 * episode it opens ([item], null when there is nothing to open), the library heart and tracking.
 */
@Composable
fun SeriesActions(
    icon: ImageVector,
    label: String,
    item: String?,
    accent: Color,
    @Suppress("UNUSED_PARAMETER") onAccent: Color,
    favorite: Boolean,
    onOpen: () -> Unit,
    onFavorite: () -> Unit,
    seriesId: Long,
    kind: String,
    title: String,
) {
    val enabled = item != null
    val content = if (enabled) SumikaColors.textPrimary else SumikaColors.textSecondary
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 56.dp)
                .tintedGlass(RoundedCornerShape(18.dp), if (enabled) accent.copy(alpha = 0.38f) else SumikaColors.cardSurface)
                .clickable(enabled = enabled, role = Role.Button, onClick = onOpen)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = if (enabled) accent else content, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(label, color = content, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                if (item != null) Text(item, color = content, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(10.dp))
        val tint by animateColorAsState(if (favorite) accent else SumikaColors.textPrimary, label = "heart")
        Box(
            Modifier.size(52.dp).tintedGlass(CircleShape, SumikaColors.cardSurface)
                .toggleable(favorite, role = Role.Checkbox) { onFavorite() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (favorite) SumikaIcons.HeartSolid else SumikaIcons.Heart,
                stringResource(if (favorite) R.string.manga_in_library else R.string.manga_add_library),
                tint = tint, modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(52.dp).tintedGlass(CircleShape, SumikaColors.cardSurface), contentAlignment = Alignment.Center) {
            TrackingButton(seriesId, kind, title)
        }
    }
}

/** Room a series page leaves under its last row for [FloatingOpen]. */
val FloatingOpenSpace = 84.dp

/** True once item [index] of [list] has gone up past [top]: what is at its foot is no longer in sight. */
@Composable
fun rememberPassed(list: LazyListState, index: Int, top: Dp): Boolean {
    val edge = with(LocalDensity.current) { top.roundToPx() }
    val passed by remember(list, index, edge) {
        derivedStateOf {
            val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
            if (item != null) item.offset + item.size <= edge else list.firstVisibleItemIndex > index
        }
    }
    return passed
}

/** The open button of a series page again, as a glass pill over the list ([glass]), while the real one is out of sight. */
@Composable
fun FloatingOpen(
    state: MutableTransitionState<Boolean>,
    glass: HazeState,
    icon: ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(state, modifier, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        Row(
            Modifier.padding(horizontal = 16.dp).heightIn(min = 52.dp).sumikaGlass(glass)
                .clickable(enabled = state.targetState, role = Role.Button, onClick = onClick)
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                label, color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
