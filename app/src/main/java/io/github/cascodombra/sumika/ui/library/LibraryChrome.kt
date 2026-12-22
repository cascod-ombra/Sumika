package io.github.cascodombra.sumika.ui.library

import io.github.cascodombra.sumika.designsystem.components.SheetTitle
import io.github.cascodombra.sumika.designsystem.components.OptionRow
import io.github.cascodombra.sumika.designsystem.components.GlassSheet
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Column
import io.github.cascodombra.sumika.designsystem.components.GlassDropdownMenu
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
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
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** One entry of the Library's ⋮ menu. */
class LibraryMenuEntry(val icon: ImageVector, val label: String, val count: Int = 0, val onClick: () -> Unit)

/**
 * Header actions shared by the manga and the anime Library, so both look and behave the same: one button
 * for filter and sort, and ⋮ with Updates first (badge = new items) and History.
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
    running: Boolean,
    fresh: Int,
    menu: List<LibraryMenuEntry>,
) {
    var arrange by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    IconButton(onClick = { arrange = true }) {
        BadgedBox(badge = { if (filter != 0) Badge(containerColor = SumikaColors.accent) }) {
            Icon(Icons.Outlined.Tune, stringResource(R.string.library_arrange), tint = SumikaColors.textPrimary)
        }
    }
    if (arrange) GlassSheet(onDismissRequest = { arrange = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            SheetTitle(stringResource(R.string.library_filter))
            filters.forEachIndexed { i, label -> OptionRow(label, i == filter) { onFilter(i) } }
            Spacer(Modifier.height(18.dp))
            SheetTitle(stringResource(R.string.library_sort), stringResource(R.string.library_sort_hint))
            sorts.forEachIndexed { i, label ->
                OptionRow(
                    label, i == sort,
                    trailing = {
                        Icon(
                            if (ascending) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward,
                            stringResource(if (ascending) R.string.library_sort_ascending else R.string.library_sort_descending),
                            tint = SumikaColors.accent, modifier = Modifier.size(22.dp),
                        )
                    },
                ) { onSort(i) }
            }
        }
    }
    Box {
        IconButton(onClick = { moreMenu = true }) {
            if (running) {
                CircularProgressIndicator(color = SumikaColors.accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            } else {
                // New chapters or episodes show as a number on ⋮; Updates inside it opens them.
                BadgedBox(badge = {
                    if (fresh > 0) Badge(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent) {
                        Text(if (fresh > 99) "99+" else fresh.toString())
                    }
                }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more_options), tint = SumikaColors.textPrimary) }
            }
        }
        GlassDropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
            val history = LibraryMenuEntry(Icons.Outlined.History, stringResource(R.string.library_history), onClick = onHistory)
            (menu.take(1) + history + menu.drop(1)).forEach { e ->
                DropdownMenuItem(
                    text = { Text(if (e.count > 0) "${e.label} (${e.count})" else e.label, color = SumikaColors.textPrimary) },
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
                Modifier.size(40.dp).clip(CircleShape).background(SumikaColors.cardSurface)
                    .clickable(onClick = onAdd),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.Add, stringResource(R.string.categories_add), tint = SumikaColors.textPrimary, modifier = Modifier.size(20.dp)) }
        }
    }
}
