package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.image.NOTE_MAX_LENGTH
import io.github.cascodombra.sumika.image.clampNoteInput
import io.github.cascodombra.sumika.image.normalizeNote

/** Compact card showing a series' saved note under its description; tap to edit. */
@Composable
fun SeriesNoteCard(
    note: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(SumikaColors.cardSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            Icons.Outlined.EditNote,
            contentDescription = stringResource(R.string.series_note_edit),
            tint = accent,
            modifier = Modifier.padding(top = 1.dp).size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.series_note_title),
                color = SumikaColors.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                note,
                color = SumikaColors.textPrimary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Glass dialog for creating, editing, or deleting a personal note on a manga or anime series. */
@Composable
fun SeriesNoteDialog(
    initialNote: String?,
    onDismiss: () -> Unit,
    onSave: (String?) -> Unit,
    onDelete: () -> Unit,
) {
    var draft by remember(initialNote) { mutableStateOf(clampNoteInput(initialNote.orEmpty())) }
    val hasExistingNote = !initialNote.isNullOrBlank()
    val destructive = if (ThemeState.light) Color(0xFFB3261E) else Color(0xFFFF8A80)
    val atLimit = draft.length >= NOTE_MAX_LENGTH

    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.series_note_edit), color = SumikaColors.textPrimary) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = clampNoteInput(it) },
                    placeholder = {
                        Text(
                            stringResource(R.string.series_note_hint),
                            color = SumikaColors.textSecondary,
                        )
                    },
                    minLines = 3,
                    maxLines = 8,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = SumikaColors.textPrimary,
                        unfocusedTextColor = SumikaColors.textPrimary,
                        focusedBorderColor = SumikaColors.accent,
                        unfocusedBorderColor = SumikaColors.textSecondary.copy(alpha = 0.6f),
                        cursorColor = SumikaColors.accent,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.series_note_counter, draft.length, NOTE_MAX_LENGTH),
                    color = if (atLimit) destructive else SumikaColors.textSecondary,
                    fontSize = 12.sp,
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (hasExistingNote) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(
                        onClick = onDelete,
                        modifier = Modifier.align(Alignment.Start),
                    ) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = null,
                            tint = destructive,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.series_note_delete),
                            color = destructive,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(normalizeNote(draft)) }) {
                Text(
                    stringResource(R.string.save),
                    color = SumikaColors.accent,
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary)
            }
        },
    )
}
