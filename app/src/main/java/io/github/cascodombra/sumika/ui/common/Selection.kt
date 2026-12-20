package io.github.cascodombra.sumika.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.GlassMenu
import io.github.cascodombra.sumika.designsystem.components.GlassPopup
import io.github.cascodombra.sumika.designsystem.components.GlassPopupBorder
import io.github.cascodombra.sumika.designsystem.components.GlassPopupShape
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** One command of a row menu or of the selection bar. */
data class ListAction(val icon: ImageVector, val label: String, val onClick: () -> Unit)

/** The ⋮ button at the end of a chapter or episode row. */
@Composable
fun RowMenu(actions: List<ListAction>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Outlined.MoreVert, stringResource(R.string.more_options), tint = SumikaColors.textSecondary)
        }
        DropdownMenu(
            expanded = open, onDismissRequest = { open = false },
            containerColor = GlassMenu, shape = RoundedCornerShape(18.dp), border = GlassPopupBorder,
        ) {
            actions.forEach { a ->
                DropdownMenuItem(
                    text = { Text(a.label, color = SumikaColors.textPrimary) },
                    leadingIcon = { Icon(a.icon, null, tint = SumikaColors.textPrimary) },
                    onClick = { open = false; a.onClick() },
                )
            }
        }
    }
}

/** The round tick at the start of a row while selecting; slides in from the left. */
@Composable
fun SelectTick(visible: Boolean, checked: Boolean, accent: Color, onAccent: Color) {
    AnimatedVisibility(
        visible,
        enter = expandHorizontally(spring(stiffness = 500f)) + fadeIn(),
        exit = shrinkHorizontally(spring(stiffness = 500f)) + fadeOut(),
    ) {
        Row {
            Box(
                Modifier.size(24.dp).clip(CircleShape)
                    .background(if (checked) accent else Color.Transparent)
                    .then(if (checked) Modifier else Modifier.border(2.dp, SumikaColors.textSecondary, CircleShape)),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.animation.AnimatedVisibility(checked, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                    Icon(Icons.Rounded.Check, null, tint = onAccent, modifier = Modifier.size(16.dp))
                }
            }
            Spacer(Modifier.width(14.dp))
        }
    }
}

/**
 * Glass bar shown while chapters or episodes are selected: how many, select or clear all,
 * and the commands that act on all of them at once.
 */
@Composable
fun SelectionBar(
    visible: Boolean,
    count: Int,
    allSelected: Boolean,
    accent: Color,
    onToggleAll: () -> Unit,
    onClose: () -> Unit,
    actions: List<ListAction>,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible, modifier = modifier,
        enter = slideInVertically(spring(stiffness = 400f)) { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        Surface(
            color = GlassPopup, shape = GlassPopupShape, border = GlassPopupBorder, shadowElevation = 10.dp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        ) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, stringResource(R.string.close), tint = SumikaColors.textPrimary) }
                    Text(
                        pluralStringResource(R.plurals.selection_count, count, count),
                        color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onToggleAll) {
                        Text(
                            stringResource(if (allSelected) R.string.selection_none else R.string.selection_all),
                            color = accent, fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    actions.forEach { a ->
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                                .clickable(enabled = count > 0, onClick = a.onClick)
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val tint = if (count > 0) SumikaColors.textPrimary else SumikaColors.textSecondary.copy(alpha = 0.5f)
                            Icon(a.icon, null, tint = tint)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                a.label, color = tint, fontSize = 12.sp, textAlign = TextAlign.Center,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
