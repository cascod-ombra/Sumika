package io.github.cascodombra.sumika.ui.anime

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.common.FilterPreset
import io.github.cascodombra.sumika.ui.common.FilterPresetBar

/**
 * Editor for an anime source's own filters (copy of the manga sheet for AnimeFilter) (tags, sort, status...). The filter objects are mutated in place,
 * as extensions expect; [version] is bumped on every change so Compose redraws.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnimeFilterSheet(
    filters: AnimeFilterList,
    version: Int,
    presets: List<FilterPreset> = emptyList(),
    activePreset: String? = null,
    onSavePreset: (String) -> Unit = {},
    onApplyPreset: (FilterPreset) -> Unit = {},
    onRenamePreset: (String, String) -> Unit = { _, _ -> },
    onDeletePreset: (String) -> Unit = {},
    onSetDefaultPreset: (String, Boolean) -> Unit = { _, _ -> },
    onChanged: () -> Unit,
    onApply: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = io.github.cascodombra.sumika.designsystem.components.GlassPopup,
        contentColor = SumikaColors.textPrimary,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.filters_title), fontSize = 22.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                OutlinedButton(
                    onClick = onReset,
                    border = BorderStroke(1.dp, SumikaColors.textPrimary.copy(alpha = 0.25f)),
                ) { Text(stringResource(R.string.filters_reset), color = SumikaColors.textPrimary) }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onApply,
                    colors = ButtonDefaults.buttonColors(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent),
                ) { Text(stringResource(R.string.filters_apply), fontWeight = FontWeight.Bold) }
            }
            if (filters.isNotEmpty() || presets.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                FilterPresetBar(
                    presets = presets,
                    activePreset = activePreset,
                    onSave = onSavePreset,
                    onApply = onApplyPreset,
                    onRename = onRenamePreset,
                    onDelete = onDeletePreset,
                    onSetDefault = onSetDefaultPreset,
                )
            }
            Spacer(Modifier.height(8.dp))
            // version is a parameter: changing it recomposes the list (filters are plain mutable objects).
            if (version >= 0) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    if (filters.isEmpty()) {
                        Text(stringResource(R.string.filters_none), color = SumikaColors.textSecondary, fontSize = 14.sp)
                    }
                    filters.forEach { FilterItem(it, version, onChanged) }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterItem(filter: AnimeFilter<*>, version: Int, onChanged: () -> Unit) {
    when (filter) {
        is AnimeFilter.Header -> Text(
            filter.name,
            color = SumikaColors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
        )
        is AnimeFilter.Separator -> HorizontalDivider(Modifier.padding(vertical = 10.dp), color = SumikaColors.outline)
        is AnimeFilter.CheckBox -> CheckRow(filter.name, filter.state) { filter.state = it; onChanged() }
        is AnimeFilter.TriState -> TriRow(filter.name, filter.state) { filter.state = it; onChanged() }
        is AnimeFilter.Text -> TextRow(filter.name, filter.state) { filter.state = it; onChanged() }
        is AnimeFilter.Select<*> -> {
            Label(filter.name)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                filter.values.forEachIndexed { i, v ->
                    PillChip(v.toString(), selected = filter.state == i) { filter.state = i; onChanged() }
                }
            }
        }
        is AnimeFilter.Sort -> {
            Label(filter.name)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                filter.values.forEachIndexed { i, v ->
                    val sel = filter.state?.index == i
                    val asc = filter.state?.ascending ?: false
                    SortChip(v, sel, asc) {
                        filter.state = AnimeFilter.Sort.Selection(i, if (sel) !asc else false)
                        onChanged()
                    }
                }
            }
        }
        is AnimeFilter.Group<*> -> GroupItem(filter, version, onChanged)
    }
}

/** A group (usually genres/tags): collapsible; tri-state and checkbox children become chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupItem(group: AnimeFilter.Group<*>, version: Int, onChanged: () -> Unit) {
    val open = remember { mutableStateMapOf<String, Boolean>() }
    val expanded = open[group.name] ?: false
    val children = group.state.filterIsInstance<AnimeFilter<*>>()
    val active = children.count { (it is AnimeFilter.TriState && !it.isIgnored()) || (it is AnimeFilter.CheckBox && it.state) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { open[group.name] = !expanded }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (active > 0) "${group.name} ($active)" else group.name,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
    }
    if (!expanded) return
    val chips = children.all { it is AnimeFilter.TriState || it is AnimeFilter.CheckBox }
    if (chips) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            children.forEach { child ->
                when (child) {
                    is AnimeFilter.TriState -> TagChip(child.name, child.state) {
                        child.state = (child.state + 1) % 3
                        onChanged()
                    }
                    is AnimeFilter.CheckBox -> TagChip(child.name, if (child.state) AnimeFilter.TriState.STATE_INCLUDE else 0) {
                        child.state = !child.state
                        onChanged()
                    }
                    else -> Unit
                }
            }
        }
    } else {
        Column(Modifier.padding(start = 8.dp)) { children.forEach { FilterItem(it, version, onChanged) } }
    }
}

/** Tag chip: tap once to include (accent, tick), twice to exclude (red, crossed), again to clear. */
@Composable
private fun TagChip(label: String, state: Int, onClick: () -> Unit) {
    val (bg, fg) = when (state) {
        AnimeFilter.TriState.STATE_INCLUDE -> SumikaColors.accent to SumikaColors.onAccent
        AnimeFilter.TriState.STATE_EXCLUDE -> Color(0xFF5A1620) to Color(0xFFFF8A9A)
        else -> SumikaColors.textPrimary.copy(alpha = 0.12f) to SumikaColors.textPrimary
    }
    val edge = if (state == 0) Modifier.border(1.dp, SumikaColors.textPrimary.copy(alpha = 0.22f), RoundedCornerShape(50)) else Modifier
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(bg).then(edge).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (state) {
            AnimeFilter.TriState.STATE_INCLUDE -> Icon(Icons.Outlined.Check, null, tint = fg, modifier = Modifier.size(16.dp))
            AnimeFilter.TriState.STATE_EXCLUDE -> Icon(Icons.Outlined.Block, null, tint = fg, modifier = Modifier.size(16.dp))
            else -> Unit
        }
        if (state != 0) Spacer(Modifier.width(4.dp))
        Text(label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SortChip(label: String, selected: Boolean, ascending: Boolean, onClick: () -> Unit) {
    val bg = if (selected) SumikaColors.accent else SumikaColors.textPrimary.copy(alpha = 0.12f)
    val fg = if (selected) SumikaColors.onAccent else SumikaColors.textPrimary
    val edge = if (selected) Modifier else Modifier.border(1.dp, SumikaColors.textPrimary.copy(alpha = 0.22f), RoundedCornerShape(50))
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(bg).then(edge).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected) {
            Icon(if (ascending) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward, null, tint = fg, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Label(text: String) =
    Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onChange(!checked) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked,
            onCheckedChange = onChange,
            colors = CheckboxDefaults.colors(
                checkedColor = SumikaColors.accent,
                uncheckedColor = SumikaColors.textSecondary,
                checkmarkColor = SumikaColors.onAccent,
            ),
        )
        Text(label, fontSize = 15.sp)
    }
}

@Composable
private fun TriRow(label: String, state: Int, onChange: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { TagChip(label, state) { onChange((state + 1) % 3) } }
}

@Composable
private fun TextRow(label: String, value: String, onChange: (String) -> Unit) {
    Label(label)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(SumikaColors.textPrimary.copy(alpha = 0.08f))
            .border(1.dp, SumikaColors.textPrimary.copy(alpha = 0.22f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = SumikaColors.textPrimary, fontSize = 15.sp),
            cursorBrush = SolidColor(SumikaColors.textPrimary),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

