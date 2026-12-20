package io.github.cascodombra.sumika.ui.library

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.GlassMenu
import io.github.cascodombra.sumika.designsystem.components.GlassPopupBorder
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** One entry of the Library's ⋮ menu. */
class LibraryMenuEntry(val icon: ImageVector, val label: String, val onClick: () -> Unit)

/**
 * Header actions shared by the manga and the anime Library, so both look and behave the same:
 * filter, sort (tap again to flip the direction), History, check for new items (badge = new ones), ⋮.
 */
@Composable
fun RowScope.LibraryActions(
    filters: List<String>,
    filter: Int,
    onFilter: (Int) -> Unit,
    sorts: List<String>,
    sort: Int,
    ascending: Boolean,
    onSort: (Int) -> Unit,
    onHistory: () -> Unit,
    checkLabel: String,
    running: Boolean,
    fresh: Int,
    onCheck: () -> Unit,
    menu: List<LibraryMenuEntry>,
) {
    var filterMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Box {
        IconButton(onClick = { filterMenu = true }) {
            BadgedBox(badge = { if (filter != 0) Badge(containerColor = SumikaColors.accent) }) {
                Icon(Icons.Outlined.FilterList, stringResource(R.string.library_filter), tint = SumikaColors.textPrimary)
            }
        }
        DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }, containerColor = GlassMenu, shape = shape, border = GlassPopupBorder) {
            filters.forEachIndexed { i, label ->
                DropdownMenuItem(
                    text = { Text(label, color = if (i == filter) SumikaColors.accent else SumikaColors.textPrimary) },
                    trailingIcon = { if (i == filter) Icon(Icons.Outlined.Check, null, tint = SumikaColors.accent) },
                    onClick = { onFilter(i); filterMenu = false },
                )
            }
        }
    }
    Box {
        IconButton(onClick = { sortMenu = true }) {
            Icon(Icons.AutoMirrored.Outlined.Sort, stringResource(R.string.library_sort), tint = SumikaColors.textPrimary)
        }
        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }, containerColor = GlassMenu, shape = shape, border = GlassPopupBorder) {
            sorts.forEachIndexed { i, label ->
                DropdownMenuItem(
                    text = {
                        Text(
                            label + if (i == sort) (if (ascending) "  ↑" else "  ↓") else "",
                            color = if (i == sort) SumikaColors.accent else SumikaColors.textPrimary,
                        )
                    },
                    onClick = { onSort(i) },
                )
            }
        }
    }
    IconButton(onClick = onHistory) {
        Icon(Icons.Outlined.History, stringResource(R.string.library_history), tint = SumikaColors.textPrimary)
    }
    IconButton(onClick = onCheck) {
        if (running) {
            CircularProgressIndicator(color = SumikaColors.accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
        } else {
            BadgedBox(badge = {
                if (fresh > 0) Badge(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent) {
                    Text(if (fresh > 99) "99+" else fresh.toString())
                }
            }) { Icon(Icons.Outlined.NewReleases, checkLabel, tint = SumikaColors.textPrimary) }
        }
    }
    Box {
        IconButton(onClick = { moreMenu = true }) {
            Icon(Icons.Outlined.MoreVert, stringResource(R.string.more_options), tint = SumikaColors.textPrimary)
        }
        DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }, containerColor = GlassMenu, shape = shape, border = GlassPopupBorder) {
            menu.forEach { e ->
                DropdownMenuItem(
                    text = { Text(e.label, color = SumikaColors.textPrimary) },
                    leadingIcon = { Icon(e.icon, null, tint = SumikaColors.textPrimary) },
                    onClick = { moreMenu = false; e.onClick() },
                )
            }
        }
    }
}

/** The Library's single row of chips: All, the user's categories, and + to make a new one. */
@Composable
fun CategoryChips(categories: List<Pair<Long, String>>, selected: Long?, onSelect: (Long?) -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        item { PillChip(stringResource(R.string.categories_all), selected == null) { onSelect(null) } }
        items(categories, key = { it.first }) { (id, name) -> PillChip(name, selected == id) { onSelect(if (selected == id) null else id) } }
        item {
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .border(1.dp, SumikaColors.textPrimary.copy(alpha = 0.22f), CircleShape)
                    .clickable(onClick = onAdd),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.Add, stringResource(R.string.categories_add), tint = SumikaColors.textPrimary, modifier = Modifier.size(20.dp)) }
        }
    }
}
