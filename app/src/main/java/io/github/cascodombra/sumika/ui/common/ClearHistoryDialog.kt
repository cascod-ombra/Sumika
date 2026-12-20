package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** Confirmation dialog for removing a series from reading/watch history, with an optional unread/unwatched reset. */
@Composable
fun ClearHistoryDialog(
    seriesTitle: String,
    isAnime: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (markReset: Boolean) -> Unit,
) {
    var markReset by remember { mutableStateOf(false) }
    GlassDialog(
        onDismissRequest = onDismiss,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.history_clear_confirm_title), color = SumikaColors.textPrimary) },
        text = {
            Column {
                Text(
                    stringResource(
                        if (isAnime) R.string.history_clear_confirm_anime_body else R.string.history_clear_confirm_manga_body,
                        seriesTitle,
                    ),
                    color = SumikaColors.textSecondary,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().clickable { markReset = !markReset },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = markReset,
                        onCheckedChange = { markReset = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = SumikaColors.accent,
                            checkmarkColor = SumikaColors.onAccent,
                            uncheckedColor = SumikaColors.textSecondary,
                        ),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(
                            if (isAnime) R.string.history_clear_mark_unwatched else R.string.history_clear_mark_unread,
                        ),
                        color = SumikaColors.textPrimary,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(markReset) }) {
                Text(stringResource(R.string.history_clear_confirm_action), color = SumikaColors.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = SumikaColors.textSecondary)
            }
        },
    )
}
