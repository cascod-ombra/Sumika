package io.github.cascodombra.sumika.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.ContentMode
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.CardGroup
import io.github.cascodombra.sumika.designsystem.components.ChoiceValueRow
import io.github.cascodombra.sumika.designsystem.components.SegmentedSwitch
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.components.SumikaSwitch
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.mode.ModeStore
import io.github.cascodombra.sumika.ui.home.HomePrefs
import io.github.cascodombra.sumika.ui.home.HomeRowChoice
import io.github.cascodombra.sumika.ui.home.HomeSwitch
import io.github.cascodombra.sumika.ui.home.moveHomeRow

/** Home: what stands at the top, and which rows are shown and in which order, on each side. */
@Composable
internal fun HomeSettingsPage() {
    val context = LocalContext.current
    val switch = HomePrefs.rememberSwitch()
    var side by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { if (side == null) side = ModeStore.get(context) == ContentMode.ANIME }
    val anime = switch.only?.let { it == ContentMode.ANIME } ?: (side == true)

    CardGroup(note = stringResource(if (switch == HomeSwitch.NONE) R.string.home_switch_none_note else R.string.home_switch_note)) {
        ChoiceValueRow(
            title = stringResource(R.string.home_switch), hint = stringResource(R.string.home_switch_hint),
            options = HomeSwitch.entries, selected = switch, label = { stringResource(it.label) },
        ) { HomePrefs.setSwitch(context, it) }
    }
    if (switch.only == null) SegmentedSwitch(
        options = listOf(stringResource(R.string.mode_manga), stringResource(R.string.mode_anime)),
        selected = if (anime) 1 else 0, onSelect = { side = it == 1 },
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
    )
    val rows = HomePrefs.rememberRows(anime)
    CardGroup(stringResource(R.string.home_rows), note = stringResource(R.string.home_rows_note)) {
        rows.forEachIndexed { i, choice ->
            RowChoice(
                choice, stringResource(if (anime) choice.row.anime else choice.row.manga), first = i == 0, last = i == rows.lastIndex,
                onMove = { by -> HomePrefs.setRows(context, anime, moveHomeRow(rows, choice.row, by)) },
                onToggle = { on -> HomePrefs.setRows(context, anime, rows.map { if (it.row == choice.row) it.copy(on = on) else it }) },
            )
        }
    }
    TextButton(onClick = { HomePrefs.resetRows(context, anime) }) {
        Text(stringResource(R.string.home_rows_reset), color = SumikaColors.accent, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RowChoice(choice: HomeRowChoice, title: String, first: Boolean, last: Boolean, onMove: (Int) -> Unit, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 16.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title, color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).alpha(if (choice.on) 1f else 0.5f),
        )
        Move(SumikaIcons.ArrowUp, stringResource(R.string.home_row_up, title), !first) { onMove(-1) }
        Move(SumikaIcons.ArrowDown, stringResource(R.string.home_row_down, title), !last) { onMove(1) }
        SumikaSwitch(choice.on, onToggle, Modifier.padding(start = 6.dp).semantics { contentDescription = title })
    }
}

@Composable
private fun Move(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(44.dp)) {
        Icon(icon, label, tint = SumikaColors.textSecondary.copy(alpha = if (enabled) 1f else 0.3f), modifier = Modifier.size(20.dp))
    }
}
