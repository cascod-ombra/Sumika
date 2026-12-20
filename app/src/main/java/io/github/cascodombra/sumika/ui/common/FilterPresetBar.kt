package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.BorderStroke
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.GlassMenu
import io.github.cascodombra.sumika.designsystem.components.GlassPopupBorder
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.library.NameDialog

/**
 * Row of saved filter presets at the top of a filter sheet (manga and anime).
 * Includes the "Save" action button and a horizontal list of [PillChip] presets:
 * tap applies a preset, long press opens Rename / Delete / Set as default.
 */
@Composable
fun FilterPresetBar(
    presets: List<FilterPreset>,
    activePreset: String?,
    onSave: (String) -> Unit,
    onApply: (FilterPreset) -> Unit,
    onRename: (oldName: String, newName: String) -> Unit,
    onDelete: (String) -> Unit,
    onSetDefault: (name: String, isDefault: Boolean) -> Unit,
) {
    var saving by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<FilterPreset?>(null) }

    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "_save") {
            OutlinedButton(
                onClick = { saving = true },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, SumikaColors.textPrimary.copy(alpha = 0.25f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = SumikaColors.textPrimary),
            ) {
                Icon(Icons.Outlined.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.filters_save), fontSize = 13.sp)
            }
        }
        items(presets, key = { it.name }) { preset ->
            var menuOpen by remember(preset.name) { mutableStateOf(false) }
            Box {
                val label = if (preset.isDefault) "★ ${preset.name}" else preset.name
                PillChip(
                    label = label,
                    selected = activePreset != null && preset.name.equals(activePreset, ignoreCase = true),
                    onLongClick = { menuOpen = true },
                    onClick = { onApply(preset) },
                )
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    containerColor = GlassMenu,
                    shape = RoundedCornerShape(18.dp),
                    border = GlassPopupBorder,
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(if (preset.isDefault) R.string.filters_preset_unset_default else R.string.filters_preset_set_default),
                                color = SumikaColors.textPrimary,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                if (preset.isDefault) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                null,
                                tint = if (preset.isDefault) SumikaColors.accent else SumikaColors.textPrimary,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onSetDefault(preset.name, !preset.isDefault)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.filters_preset_rename), color = SumikaColors.textPrimary) },
                        leadingIcon = { Icon(Icons.Outlined.Edit, null, tint = SumikaColors.textPrimary) },
                        onClick = {
                            menuOpen = false
                            renaming = preset
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.filters_preset_delete), color = SumikaColors.textPrimary) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = SumikaColors.textPrimary) },
                        onClick = {
                            menuOpen = false
                            onDelete(preset.name)
                        },
                    )
                }
            }
        }
    }

    if (saving) {
        NameDialog(
            title = stringResource(R.string.filters_save_title),
            initial = activePreset.orEmpty(),
            onDismiss = { saving = false },
            onDone = { name ->
                saving = false
                onSave(name)
            },
        )
    }

    renaming?.let { target ->
        NameDialog(
            title = stringResource(R.string.filters_rename_title),
            initial = target.name,
            onDismiss = { renaming = null },
            onDone = { newName ->
                renaming = null
                onRename(target.name, newName)
            },
        )
    }
}
