package io.github.cascodombra.sumika.ui.common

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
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
    onAccent: Color,
    favorite: Boolean,
    onOpen: () -> Unit,
    onFavorite: () -> Unit,
    seriesId: Long,
    kind: String,
    title: String,
) {
    val enabled = item != null
    val content = if (enabled) onAccent else SumikaColors.textSecondary
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(18.dp))
                .background(if (enabled) accent else SumikaColors.cardSurface)
                .clickable(enabled = enabled, role = Role.Button, onClick = onOpen)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(label, color = content, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                if (item != null) Text(item, color = content, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(10.dp))
        val tint by animateColorAsState(if (favorite) accent else SumikaColors.textPrimary, label = "heart")
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(SumikaColors.cardSurface)
                .toggleable(favorite, role = Role.Checkbox) { onFavorite() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                stringResource(if (favorite) R.string.manga_in_library else R.string.manga_add_library),
                tint = tint, modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(52.dp).clip(CircleShape).background(SumikaColors.cardSurface), contentAlignment = Alignment.Center) {
            TrackingButton(seriesId, kind, title)
        }
    }
}
