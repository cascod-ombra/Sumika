package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.data.EditedInfo
import io.github.cascodombra.sumika.data.InfoField
import io.github.cascodombra.sumika.data.SeriesInfo
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

private fun SeriesInfo.text(field: InfoField): String =
    this[field].orEmpty().let { if (field == InfoField.GENRES) it.split('\n').filter(String::isNotBlank).joinToString(", ") else it }

/** Title, author, artist, description and tags of a series, to change by hand. [onSave] gets only the fields rewritten and those to restore. */
@Composable
fun EditInfoDialog(info: EditedInfo, onDismiss: () -> Unit, onSave: (Map<InfoField, String?>, Set<InfoField>) -> Unit) {
    // As they were when the dialog opened. Null follows the source, whatever a refresh ending meanwhile brings.
    val before = InfoField.entries.associateWith { f -> rememberSaveable { mutableStateOf(if (f in info.edited) info.shown.text(f) else null) }.value }
    val drafts = InfoField.entries.associateWith { f -> rememberSaveable { mutableStateOf(before.getValue(f)) } }
    val source = remember(info) { InfoField.entries.associateWith { info.source.text(it) } }
    // On a phone held sideways nothing would be left above the keyboard: there the window moves to the field instead.
    val tall = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } >= 480.dp
    val scroll = rememberScrollState()
    key(tall) {
        GlassDialog(
            onDismissRequest = onDismiss,
            aboveKeyboard = tall,
            title = { Text(stringResource(R.string.series_info_edit), color = SumikaColors.textPrimary) },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.series_info_hint), color = SumikaColors.textSecondary, fontSize = 13.sp, lineHeight = 18.sp)
                    for (field in InfoField.entries) {
                        val own = source.getValue(field)
                        Field(field, drafts.getValue(field).value, own) { drafts.getValue(field).value = it }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val touched = InfoField.entries.filter { drafts.getValue(it).value != before.getValue(it) }
                    val (restored, written) = touched.partition { drafts.getValue(it).value == null }
                    onSave(written.associateWith { drafts.getValue(it).value }, restored.toSet())
                }) { Text(stringResource(R.string.save), color = SumikaColors.accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) }
            },
        )
    }
}

@Composable
private fun Field(field: InfoField, draft: String?, own: String, onChange: (String?) -> Unit) {
    val label = stringResource(
        when (field) {
            InfoField.TITLE -> R.string.series_info_title
            InfoField.AUTHOR -> R.string.series_info_author
            InfoField.ARTIST -> R.string.series_info_artist
            InfoField.DESCRIPTION -> R.string.series_info_description
            InfoField.GENRES -> R.string.series_info_tags
        },
    )
    val long = field == InfoField.DESCRIPTION || field == InfoField.GENRES
    OutlinedTextField(
        value = draft ?: own,
        // A tap or a selection alone is not a change.
        onValueChange = { if (it != (draft ?: own)) onChange(it.take(maxOf(field.limit, own.length))) },
        label = { Text(label) },
        // An empty title follows the source again: show which one that is.
        placeholder = if (field == InfoField.TITLE) ({ Text(own, color = SumikaColors.textSecondary) }) else null,
        trailingIcon = if (draft == null) null else ({
            IconButton(onClick = { onChange(null) }) {
                Icon(SumikaIcons.Undo, stringResource(R.string.series_info_restore, label), tint = SumikaColors.accent)
            }
        }),
        minLines = if (field == InfoField.DESCRIPTION) 3 else 1,
        maxLines = if (long) 6 else 3,
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = SumikaColors.textPrimary,
            unfocusedTextColor = SumikaColors.textPrimary,
            focusedBorderColor = SumikaColors.accent,
            unfocusedBorderColor = SumikaColors.textSecondary.copy(alpha = 0.6f),
            focusedLabelColor = SumikaColors.accent,
            unfocusedLabelColor = SumikaColors.textSecondary,
            cursorColor = SumikaColors.accent,
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}
