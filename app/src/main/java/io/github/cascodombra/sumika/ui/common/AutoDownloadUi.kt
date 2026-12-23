package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.ContentMode
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.hiddenOnlySeries
import io.github.cascodombra.sumika.designsystem.components.ActionValueRow
import io.github.cascodombra.sumika.designsystem.components.CardGroup
import io.github.cascodombra.sumika.designsystem.components.ChoiceValueRow
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.components.SumikaSwitch
import io.github.cascodombra.sumika.designsystem.components.SwitchRow
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.ui.home.HomePrefs
import io.github.cascodombra.sumika.work.UpdateScheduler
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** The switch in the ⋮ menu of a library series. The menu stays open: the change is seen where it was made. */
@Composable
internal fun AutoDownloadMenuItem(label: Int, on: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    DropdownMenuItem(
        text = {
            Column(Modifier.widthIn(max = 190.dp)) {
                Text(stringResource(label), color = SumikaColors.textPrimary)
                if (on) Text(
                    stringResource(if (AppPrefs.updateHours(context) == 0) R.string.auto_download_on_by_hand else R.string.auto_download_on),
                    color = SumikaColors.textSecondary, fontSize = 12.sp, lineHeight = 15.sp,
                )
            }
        },
        leadingIcon = { Icon(SumikaIcons.Download, null, tint = SumikaColors.textPrimary) },
        trailingIcon = { SumikaSwitch(on, onCheckedChange = null) },
        onClick = { onChange(!on) },
        modifier = Modifier.semantics { role = Role.Switch; toggleableState = ToggleableState(on) },
    )
}

private data class AutoSeries(val anime: Boolean, val id: Long, val title: String)

/** Settings › Downloads: the series that download by themselves and how many of each may wait. */
@Composable
internal fun AutoDownloadSettings() {
    val context = LocalContext.current
    val db = (context.applicationContext as SumikaApplication).library.db
    val scope = rememberCoroutineScope()
    var keep by remember { mutableIntStateOf(AppPrefs.autoDownloadKeep(context)) }
    var checksOff by remember { mutableStateOf(AppPrefs.updateHours(context) == 0) }
    val revealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val side = HomePrefs.rememberSwitch().only
    // Null until read: the list is never drawn before it is known which series must stay hidden.
    val active by remember(revealed, side) {
        val manga = combine(db.manga().autoDownloads(), db.categories().links(), db.categories().all()) { list, links, categories ->
            val hidden = if (revealed) emptySet() else hiddenOnlySeries(links, categories.filter { it.hidden }.mapTo(HashSet()) { it.id }, { it.mangaId }, { it.categoryId })
            list.filter { it.id !in hidden && side != ContentMode.ANIME }.map { AutoSeries(false, it.id, it.title) }
        }
        val anime = combine(db.anime().autoDownloads(), db.animeCategories().links(), db.animeCategories().all()) { list, links, categories ->
            val hidden = if (revealed) emptySet() else hiddenOnlySeries(links, categories.filter { it.hidden }.mapTo(HashSet()) { it.id }, { it.animeId }, { it.categoryId })
            list.filter { it.id !in hidden && side != ContentMode.MANGA }.map { AutoSeries(true, it.id, it.title) }
        }
        combine(manga, anime) { a, b -> a + b }
    }.collectAsStateWithLifecycle(null)
    // A series turned off here stays in the list while the page is open, so a wrong tap can be undone.
    val seen = remember(revealed, side) { mutableStateMapOf<AutoSeries, Unit>() }
    LaunchedEffect(active, seen) { active?.forEach { seen[it] = Unit } }
    val on = active ?: return
    val list = (on + seen.keys).distinct().sortedWith(compareBy({ it.anime }, { it.title.lowercase() }))

    CardGroup(stringResource(R.string.auto_download_group), note = stringResource(if (list.isEmpty()) R.string.auto_download_none else R.string.auto_download_note)) {
        if (checksOff && list.isNotEmpty()) {
            ActionValueRow(stringResource(R.string.auto_download_checks_off), stringResource(R.string.auto_download_checks_off_hint), stringResource(R.string.auto_download_checks_turn_on)) {
                AppPrefs.setUpdateHours(context, 24)
                UpdateScheduler.apply(context)
                checksOff = false
            }
        }
        ChoiceValueRow(
            title = stringResource(R.string.auto_download_keep),
            hint = stringResource(R.string.auto_download_keep_hint),
            options = listOf(3, 5, 10, 0),
            selected = keep,
            label = { if (it == 0) stringResource(R.string.auto_download_keep_all) else it.toString() },
        ) { keep = it; AppPrefs.setAutoDownloadKeep(context, it) }
        list.forEach { s ->
            androidx.compose.runtime.key(s.anime, s.id) {
                SwitchRow(s.title, stringResource(if (s.anime) R.string.mode_anime else R.string.mode_manga), s in on) { turnOn ->
                    val since = if (turnOn) System.currentTimeMillis() else 0
                    scope.launch { if (s.anime) db.anime().setAutoDownload(s.id, since) else db.manga().setAutoDownload(s.id, since) }
                }
            }
        }
    }
}
