package io.github.cascodombra.sumika.designsystem.components

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.designsystem.theme.LocalDarkPage
import io.github.cascodombra.sumika.designsystem.theme.pagePalette

/*
 * Rows shared by Settings and by the reader options. They take the colours of the page they are on, so the
 * same row is right in a light theme and in the reader, which stays dark.
 */

/** A group of rows in one rounded card, with an optional title above and a note below. */
@Composable
fun CardGroup(title: String? = null, note: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = pagePalette
    Column(modifier.fillMaxWidth().padding(bottom = 22.dp)) {
        if (title != null) Text(
            title, color = p.textSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
        )
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                // In the reader the rows sit on a glass sheet of the card colour: a light veil shows the card.
                .background(if (LocalDarkPage.current) p.textPrimary.copy(alpha = 0.07f) else p.cardSurface)
                .padding(vertical = 4.dp),
            content = content,
        )
        if (note != null) Text(note, color = p.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    }
}

@Composable
private fun RowText(title: String, hint: String?, color: Color, modifier: Modifier) {
    Column(modifier) {
        Text(title, color = color, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        if (hint != null) Text(hint, color = pagePalette.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

/** A setting with its current value always in sight; tapping opens the choices. */
@Composable
fun ValueRow(title: String, value: String, hint: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val p = pagePalette
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f)
            .heightIn(min = 54.dp).padding(start = 16.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, hint, p.textPrimary, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(
            value, color = p.textSecondary, fontSize = 15.sp, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 150.dp),
        )
        Icon(SumikaIcons.Chevron, contentDescription = null, tint = p.textSecondary, modifier = Modifier.size(22.dp))
    }
}

/** A [ValueRow] that opens the list of [options] in a glass sheet, where [hint] explains them. */
@Composable
fun <T> ChoiceValueRow(title: String, hint: String?, options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ValueRow(title, label(selected)) { open = true }
    if (open) OptionSheet(title, hint, options, selected, label, onDismiss = { open = false }) { open = false; onSelect(it) }
}

/** Sheet with a list of choices and a tick on the current one. */
@Composable
fun <T> OptionSheet(
    title: String,
    hint: String?,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
) {
    GlassSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            SheetTitle(title, hint)
            options.forEach { o -> OptionRow(label(o), o == selected) { onSelect(o) } }
        }
    }
}

@Composable
fun SheetTitle(title: String, hint: String? = null) {
    val p = pagePalette
    Text(title, color = p.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 24.dp))
    if (hint != null) Text(hint, color = p.textSecondary, fontSize = 14.sp, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp))
    Spacer(Modifier.size(10.dp))
}

/** One choice of a sheet. [trailing] replaces the tick (for example the direction of a sort). */
@Composable
fun OptionRow(label: String, selected: Boolean, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val p = pagePalette
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected) p.textPrimary.copy(alpha = 0.10f) else Color.Transparent)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, color = p.textPrimary, fontSize = 16.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            if (trailing != null) trailing() else Icon(SumikaIcons.Done, contentDescription = null, tint = p.accent, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
fun SwitchRow(title: String, hint: String? = null, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val p = pagePalette
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .alpha(if (enabled) 1f else 0.5f)
            .heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, hint, p.textPrimary, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        // The whole row toggles: the switch itself only shows the state.
        SumikaSwitch(checked, onCheckedChange = null, enabled = enabled)
    }
}

/** The switch in the colours of the page. With no [onCheckedChange] it only shows the state and the row around it is what toggles. */
@Composable
fun SumikaSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val p = pagePalette
    Switch(
        checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedTrackColor = p.accent, checkedThumbColor = p.onAccent, checkedBorderColor = Color.Transparent,
            uncheckedTrackColor = p.textPrimary.copy(alpha = 0.16f), uncheckedThumbColor = p.textSecondary, uncheckedBorderColor = Color.Transparent,
        ),
    )
}

/** A row with an action on the right. [danger] marks what cannot be undone. */
@Composable
fun ActionValueRow(title: String, value: String?, action: String, enabled: Boolean = true, danger: Boolean = false, onAction: () -> Unit) {
    val p = pagePalette
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, value, p.textPrimary, Modifier.weight(1f))
        androidx.compose.material3.TextButton(enabled = enabled, onClick = onAction) {
            Text(
                action, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                color = if (!enabled) p.textSecondary.copy(alpha = 0.6f) else if (danger) p.danger else p.accent,
            )
        }
    }
}

/** A row that opens a page, with an icon and, when it matters, its state in [value]. */
@Composable
fun LinkRow(icon: ImageVector, title: String, value: String? = null, onClick: () -> Unit) {
    val p = pagePalette
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 54.dp).padding(start = 16.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = p.accent, modifier = Modifier.size(23.dp))
        Spacer(Modifier.width(16.dp))
        Text(title, color = p.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        if (value != null) {
            Spacer(Modifier.width(12.dp))
            Text(
                value, color = p.textSecondary, fontSize = 14.sp, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 170.dp),
            )
        }
        Icon(SumikaIcons.Chevron, contentDescription = null, tint = p.textSecondary, modifier = Modifier.size(22.dp))
    }
}
