package io.github.cascodombra.sumika.ui.common

import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.data.BulkFind
import io.github.cascodombra.sumika.data.BulkPick
import io.github.cascodombra.sumika.data.EmptySourceList
import io.github.cascodombra.sumika.data.MatchCandidate
import io.github.cascodombra.sumika.data.MigrationOptions
import io.github.cascodombra.sumika.data.findMigrationTarget
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.designsystem.components.GroupTitle
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** A library entry that can be moved; [sourceInstalled] false = its extension is gone. */
/** [searched]: the title as sources know it, not the one changed by hand. */
data class BulkSeries(val id: Long, val title: String, val sourceId: Long, val sourceName: String, val sourceInstalled: Boolean, val searched: String = title)

private enum class BulkStep { SERIES, SOURCES, MATCHES, RUNNING, DONE }

/** The outcome of one migration, for the summary. */
private data class BulkOutcome(val title: String, val error: String?)

/** Network calls shared by every series searched at once; series are searched three at a time. */
private const val NETWORK_CALLS = 4
private const val SERIES_AT_ONCE = 3

/**
 * Moves many series at once: pick the series, pick where to look (in order), let Sumika find each
 * series there, review the matches, migrate. Works for manga and anime like [MigrateScreen].
 */
@Composable
fun <S : Any, T> BulkMigrateScreen(
    series: List<BulkSeries>,
    sources: List<S>,
    sourceId: (S) -> Long,
    sourceName: (S) -> String,
    search: suspend (S, String) -> List<T>,
    resultTitle: (T) -> String,
    chapterCount: suspend (S, T) -> Int,
    /** Chapters or episodes a series has now, counted like those of [chapterCount]. */
    owned: suspend (Long) -> Int,
    anime: Boolean,
    migrate: suspend (Long, S, T, MigrationOptions) -> Long,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(BulkStep.SERIES) }
    // Series whose extension is gone are the usual reason to migrate: they start selected.
    val chosen = remember { mutableStateListOf<Long>().apply { addAll(series.filter { !it.sourceInstalled }.map { it.id }) } }
    val order = remember { mutableStateListOf<Long>() }
    var mode by remember { mutableStateOf(BulkPick.MOST_CHAPTERS) }
    var carryProgress by remember { mutableStateOf(true) }
    var carryCategories by remember { mutableStateOf(true) }
    var keepOriginal by remember { mutableStateOf(false) }
    val finds = remember { mutableStateMapOf<Long, BulkFind<S, T>>() }
    val have = remember { mutableStateMapOf<Long, Int>() }
    val picks = remember { mutableStateMapOf<Long, MatchCandidate<S, T>?>() }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var editing by remember { mutableStateOf<Long?>(null) }
    var done by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val outcomes = remember { mutableStateListOf<BulkOutcome>() }

    val unit = if (anime) R.plurals.bulk_episode_count else R.plurals.bulk_chapter_count
    val bySource = remember(sources) { sources.associateBy(sourceId) }
    val selected = series.filter { it.id in chosen }
    val included = selected.filter { picks[it.id] != null }
    val searching = searchJob?.isActive == true

    fun back() {
        when (step) {
            BulkStep.SERIES, BulkStep.DONE -> onDismiss()
            BulkStep.SOURCES -> step = BulkStep.SERIES
            BulkStep.MATCHES -> { searchJob?.cancel(); step = BulkStep.SOURCES }
            BulkStep.RUNNING -> Unit
        }
    }

    fun startSearch() {
        finds.clear(); picks.clear()
        step = BulkStep.MATCHES
        val targets = order.mapNotNull { bySource[it] }
        val network = Semaphore(NETWORK_CALLS)
        val seriesLimit = Semaphore(SERIES_AT_ONCE)
        searchJob = scope.launch {
            selected.map { s ->
                launch {
                    seriesLimit.withPermit {
                        val find = findMigrationTarget(
                            s.searched, targets.filter { sourceId(it) != s.sourceId }, mode, network,
                            search, resultTitle, chapterCount,
                        )
                        have[s.id] = owned(s.id)
                        finds[s.id] = find
                        picks[s.id] = find.best
                    }
                }
            }
        }
    }

    fun startMigration() {
        step = BulkStep.RUNNING
        done = 0
        outcomes.clear()
        val options = MigrationOptions(carryProgress, carryCategories, keepOriginal)
        val todo = included.mapNotNull { s -> picks[s.id]?.let { s to it } }
        scope.launch {
            for ((s, pick) in todo) {
                val error = try {
                    migrate(s.id, pick.source, pick.result, options)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: EmptySourceList) {
                    "empty"
                } catch (e: Throwable) {
                    generateSequence(e) { it.cause }.last().let { it.message ?: it.javaClass.simpleName }
                }
                outcomes += BulkOutcome(s.title, error)
                done++
            }
            step = BulkStep.DONE
        }
    }

    BackHandler { back() }
    Dialog(onDismissRequest = { back() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(SumikaColors.background).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { back() }, enabled = step != BulkStep.RUNNING) {
                    Icon(SumikaIcons.Back, stringResource(R.string.back), tint = SumikaColors.textPrimary)
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.bulk_title), color = SumikaColors.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Black)
                    Text(
                        stringResource(
                            when (step) {
                                BulkStep.SERIES -> R.string.bulk_step_series
                                BulkStep.SOURCES -> R.string.bulk_step_sources
                                BulkStep.MATCHES -> R.string.bulk_step_matches
                                BulkStep.RUNNING, BulkStep.DONE -> R.string.bulk_step_run
                            },
                        ),
                        color = SumikaColors.textSecondary, fontSize = 13.sp,
                    )
                }
            }
            Box(Modifier.weight(1f)) {
                when (step) {
                    BulkStep.SERIES -> SeriesStep(series, chosen)
                    BulkStep.SOURCES -> SourcesStep(
                        sources, sourceId, sourceName, order, mode, { mode = it },
                        carryProgress, { carryProgress = it }, carryCategories, { carryCategories = it },
                        keepOriginal, { keepOriginal = it },
                    )
                    BulkStep.MATCHES -> MatchesStep(selected, finds, picks, have, sourceName, unit) { editing = it }
                    BulkStep.RUNNING, BulkStep.DONE -> RunStep(step == BulkStep.DONE, done, included.size, outcomes)
                }
            }
            when (step) {
                BulkStep.SERIES -> PrimaryBar(
                    pluralStringResource(R.plurals.bulk_next_series, chosen.size, chosen.size), chosen.isNotEmpty(),
                ) { step = BulkStep.SOURCES }
                BulkStep.SOURCES -> PrimaryBar(stringResource(R.string.bulk_search), order.isNotEmpty()) { startSearch() }
                BulkStep.MATCHES -> PrimaryBar(
                    if (searching) stringResource(R.string.bulk_searching, finds.size, selected.size)
                    else pluralStringResource(R.plurals.bulk_migrate_n, included.size, included.size),
                    !searching && included.isNotEmpty(),
                ) { startMigration() }
                BulkStep.RUNNING -> PrimaryBar(stringResource(R.string.bulk_running, done, included.size), false) {}
                BulkStep.DONE -> PrimaryBar(stringResource(R.string.bulk_close), true) { onDismiss() }
            }
        }
        editing?.let { id ->
            val s = series.first { it.id == id }
            PickDialog(
                s.title, finds[id]?.candidates.orEmpty(), picks[id], sourceName, unit,
                onPick = { picks[id] = it; editing = null },
                onDismiss = { editing = null },
            )
        }
    }
}

@Composable
private fun SeriesStep(series: List<BulkSeries>, chosen: MutableList<Long>) {
    val groups = remember(series) {
        series.groupBy { it.sourceId }.values
            .sortedWith(compareBy<List<BulkSeries>> { it.first().sourceInstalled }.thenBy { it.first().sourceName.lowercase() })
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Text(
                stringResource(R.string.bulk_series_hint), color = SumikaColors.textSecondary, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        for (group in groups) {
            val head = group.first()
            val ids = group.map { it.id }
            item(key = "src-${head.sourceId}") {
                val all = ids.all { it in chosen }
                CheckRow(
                    label = if (head.sourceInstalled) head.sourceName else stringResource(R.string.bulk_source_missing, head.sourceName),
                    sub = pluralStringResource(R.plurals.bulk_series_count, group.size, group.size),
                    checked = all, bold = true,
                ) { if (all) chosen.removeAll(ids) else chosen.addAll(ids.filter { it !in chosen }) }
            }
            items(group, key = { "s-${it.id}" }) { s ->
                CheckRow(s.title, null, s.id in chosen, indent = true) { if (s.id in chosen) chosen.remove(s.id) else chosen.add(s.id) }
            }
        }
    }
}

@Composable
private fun <S> SourcesStep(
    sources: List<S>,
    sourceId: (S) -> Long,
    sourceName: (S) -> String,
    order: MutableList<Long>,
    mode: BulkPick,
    onMode: (BulkPick) -> Unit,
    carryProgress: Boolean,
    onCarryProgress: (Boolean) -> Unit,
    carryCategories: Boolean,
    onCarryCategories: (Boolean) -> Unit,
    keepOriginal: Boolean,
    onKeepOriginal: (Boolean) -> Unit,
) {
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            GroupTitle(stringResource(R.string.bulk_pick_title), modifier = Modifier.padding(horizontal = 20.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 20.dp)) {
                item { PillChip(stringResource(R.string.bulk_pick_most), mode == BulkPick.MOST_CHAPTERS) { onMode(BulkPick.MOST_CHAPTERS) } }
                item { PillChip(stringResource(R.string.bulk_pick_first), mode == BulkPick.FIRST_SOURCE) { onMode(BulkPick.FIRST_SOURCE) } }
            }
            Text(
                stringResource(if (mode == BulkPick.MOST_CHAPTERS) R.string.bulk_pick_most_hint else R.string.bulk_pick_first_hint),
                color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            GroupTitle(stringResource(R.string.migrate_include), modifier = Modifier.padding(horizontal = 20.dp))
            CheckRow(stringResource(R.string.migrate_chapters), null, carryProgress) { onCarryProgress(!carryProgress) }
            CheckRow(stringResource(R.string.migrate_categories), null, carryCategories) { onCarryCategories(!carryCategories) }
            CheckRow(
                stringResource(R.string.migrate_keep),
                stringResource(if (keepOriginal) R.string.migrate_keep_on else R.string.migrate_keep_off),
                keepOriginal,
            ) { onKeepOriginal(!keepOriginal) }
            GroupTitle(stringResource(R.string.bulk_sources_title), stringResource(R.string.bulk_sources_hint), Modifier.padding(horizontal = 20.dp))
            if (sources.isEmpty()) {
                Text(stringResource(R.string.migrate_no_sources), color = SumikaColors.textPrimary, modifier = Modifier.padding(20.dp))
            }
        }
        items(sources, key = { "t-${sourceId(it)}" }) { s ->
            val id = sourceId(s)
            val position = order.indexOf(id)
            Row(
                Modifier.fillMaxWidth().clickable { if (position >= 0) order.remove(id) else order.add(id) }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(28.dp).clip(CircleShape)
                        .background(if (position >= 0) SumikaColors.accent else SumikaColors.textPrimary.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (position >= 0) Text("${position + 1}", color = SumikaColors.onAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(14.dp))
                Text(sourceName(s), color = SumikaColors.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun <S, T> MatchesStep(
    selected: List<BulkSeries>,
    finds: Map<Long, BulkFind<S, T>>,
    picks: Map<Long, MatchCandidate<S, T>?>,
    have: Map<Long, Int>,
    sourceName: (S) -> String,
    unit: Int,
    onEdit: (Long) -> Unit,
) {
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Text(
                stringResource(R.string.bulk_matches_hint), color = SumikaColors.textSecondary, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        items(selected, key = { "m-${it.id}" }) { s ->
            val find = finds[s.id]
            val pick = picks[s.id]
            Column(
                Modifier.fillMaxWidth().clickable(enabled = find != null && find.candidates.isNotEmpty()) { onEdit(s.id) }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(s.title, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val line = when {
                    find == null -> stringResource(R.string.global_searching)
                    pick != null -> stringResource(
                        R.string.bulk_match_line, sourceName(pick.source), pick.title,
                        pluralStringResource(unit, pick.count, pick.count),
                    )
                    find.candidates.isNotEmpty() -> stringResource(R.string.bulk_match_skipped)
                    else -> stringResource(R.string.bulk_match_none)
                }
                Text(
                    line, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (find != null && pick == null) SumikaColors.danger else SumikaColors.textSecondary,
                )
                // The same title may be another work: a film, a live action, a single season.
                val now = have[s.id] ?: 0
                if (pick != null && pick.count < now) {
                    Text(stringResource(R.string.bulk_match_fewer, now), color = SumikaColors.danger, fontSize = 13.sp)
                }
                if (find != null && find.failedSources > 0) {
                    Text(
                        pluralStringResource(R.plurals.bulk_failed_sources, find.failedSources, find.failedSources),
                        color = SumikaColors.textSecondary, fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun RunStep(finished: Boolean, done: Int, total: Int, outcomes: List<BulkOutcome>) {
    val failed = outcomes.filter { it.error != null }
    LazyColumn(contentPadding = PaddingValues(20.dp)) {
        item {
            if (!finished) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = SumikaColors.accent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.bulk_running, done, total), color = SumikaColors.textPrimary, fontSize = 16.sp)
                }
                Text(stringResource(R.string.bulk_running_hint), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            } else {
                Text(
                    pluralStringResource(R.plurals.bulk_done, done - failed.size, done - failed.size),
                    color = SumikaColors.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                )
                if (failed.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        pluralStringResource(R.plurals.bulk_done_failed, failed.size, failed.size),
                        color = SumikaColors.danger, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        items(failed) { o ->
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(o.title, color = SumikaColors.textPrimary, fontSize = 15.sp)
                Text(
                    if (o.error == "empty") stringResource(R.string.bulk_error_empty) else o.error.orEmpty(),
                    color = SumikaColors.textSecondary, fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun <S, T> PickDialog(
    title: String,
    candidates: List<MatchCandidate<S, T>>,
    current: MatchCandidate<S, T>?,
    sourceName: (S) -> String,
    unit: Int,
    onPick: (MatchCandidate<S, T>?) -> Unit,
    onDismiss: () -> Unit,
) {
    GlassDialog(
        onDismissRequest = onDismiss,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(title, color = SumikaColors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            LazyColumn {
                items(candidates.sortedByDescending { it.count }) { c ->
                    CheckRow(
                        "${sourceName(c.source)} · ${pluralStringResource(unit, c.count, c.count)}", c.title,
                        checked = c == current, enabled = c.count > 0,
                    ) { onPick(c) }
                }
                item { CheckRow(stringResource(R.string.bulk_skip), null, checked = current == null) { onPick(null) } }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.bulk_close), color = SumikaColors.accent) } },
    )
}

@Composable
private fun CheckRow(
    label: String,
    sub: String?,
    checked: Boolean,
    bold: Boolean = false,
    indent: Boolean = false,
    enabled: Boolean = true,
    onToggle: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onToggle)
            .padding(start = if (indent) 28.dp else 8.dp, end = 16.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked, onCheckedChange = { onToggle() }, enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = SumikaColors.accent, checkmarkColor = SumikaColors.onAccent),
        )
        Column(Modifier.weight(1f)) {
            Text(
                label, color = if (enabled) SumikaColors.textPrimary else SumikaColors.textSecondary, fontSize = 15.sp,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (sub != null) Text(sub, color = SumikaColors.textSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PrimaryBar(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).height(52.dp).clip(RoundedCornerShape(50))
            .background(if (enabled) SumikaColors.accent else SumikaColors.textPrimary.copy(alpha = 0.10f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            color = if (enabled) SumikaColors.onAccent else SumikaColors.textSecondary,
        )
    }
}
