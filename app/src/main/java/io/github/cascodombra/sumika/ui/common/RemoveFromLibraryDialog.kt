package io.github.cascodombra.sumika.ui.common

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.download.SeriesFiles

/** Asked only when a series that leaves the library has downloads: they stay unless the box is ticked. */
@Composable
internal fun RemoveFromLibraryDialog(files: SeriesFiles, isAnime: Boolean, onDismiss: () -> Unit, onRemove: (deleteFiles: Boolean) -> Unit) {
    var deleteFiles by remember { mutableStateOf(false) }
    val size = Formatter.formatShortFileSize(LocalContext.current, files.bytes)
    GlassDialog(
        onDismissRequest = onDismiss,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.library_remove_title), color = SumikaColors.textPrimary) },
        text = {
            Column {
                Text(
                    pluralStringResource(if (isAnime) R.plurals.anime_downloads_summary else R.plurals.downloads_summary, files.count, files.count, size),
                    color = SumikaColors.textSecondary,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().toggleable(deleteFiles, role = Role.Checkbox) { deleteFiles = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = deleteFiles, onCheckedChange = { deleteFiles = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = SumikaColors.accent, checkmarkColor = SumikaColors.onAccent, uncheckedColor = SumikaColors.textSecondary,
                        ),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.library_remove_delete_files), color = SumikaColors.textPrimary)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onRemove(deleteFiles) }) {
                Text(stringResource(R.string.library_remove_action), color = SumikaColors.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = SumikaColors.textSecondary) } },
    )
}
