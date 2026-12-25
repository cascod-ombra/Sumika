package io.github.cascodombra.sumika.ui.library

import eu.kanade.tachiyomi.network.SiteCheck
import io.github.cascodombra.sumika.ui.site.SiteCheckCard
import io.github.cascodombra.sumika.ui.common.Refreshable
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import io.github.cascodombra.sumika.ui.common.steadyStatusBarPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.flowWithLifecycle
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.ui.common.DownloadControls
import io.github.cascodombra.sumika.ui.common.DownloadPauseButton
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.CategoryEntity
import io.github.cascodombra.sumika.data.categoryLinkMap
import io.github.cascodombra.sumika.data.filterHiddenSeries
import io.github.cascodombra.sumika.download.SeriesFiles
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.GroupTitle
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.PageHeader
import io.github.cascodombra.sumika.designsystem.components.SoftCard
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.image.coverRequest
import io.github.cascodombra.sumika.image.effectiveCover
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.security.findFragmentActivity
import io.github.cascodombra.sumika.ui.common.MediaListRow
import io.github.cascodombra.sumika.ui.format.TimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Full-screen page shell over the tabs: back arrow, title, optional actions, then the content. */
@Composable
fun SubPage(
    title: String,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
    /** Pulling the list down; null for what is read from the phone. */
    onRefresh: (() -> Unit)? = null,
    refreshing: Boolean = false,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().background(SumikaColors.background).steadyStatusBarPadding()) {
        PageHeader(title, stringResource(R.string.back), onBack, actions = { actions() })
        val list = @Composable { LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp), content = content) }
        if (onRefresh == null) list() else Refreshable(refreshing, onRefresh, long = true) { list() }
    }
}

/** Groups items by day for list headers ("Today", "Yesterday", the date). */
private fun dayLabel(res: android.content.res.Resources, at: Long): String {
    val ago = TimeFormat.ago(res, at)
    val now = System.currentTimeMillis()
    return when {
        at <= 0 -> res.getString(R.string.updates_unknown_date)
        android.text.format.DateUtils.isToday(at) -> res.getString(R.string.time_today)
        android.text.format.DateUtils.isToday(at + 24 * 3600 * 1000L) -> res.getString(R.string.time_yesterday).replaceFirstChar { it.titlecase() }
        now - at < 7L * 24 * 3600 * 1000 -> ago
        else -> TimeFormat.date(at)
    }
}

@Composable
internal fun DayHeader(text: String) {
    Text(
        text,
        color = SumikaColors.textPrimary,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, top = 18.dp, bottom = 4.dp),
    )
}

/**
 * Updates: new chapters of library series, newest release first. Each row says which chapter came out
 * and when (the release date from the site, and when Sumika found it). The button re-checks.
 */
@Composable
fun UpdatesPage(onBack: () -> Unit, onOpenManga: (Long) -> Unit, onRead: (Long) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val scope = rememberCoroutineScope()
    val updates by remember { app.library.updates() }.collectAsStateWithLifecycle(null)
    // Shared with Home. Until the hidden categories are known no series is drawn: a hidden one could show for a moment.
    val categoriesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("manga.categories", app.library) { app.library.categories() }
    val linkListState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("manga.links", app.library) { app.library.categoryLinks() }
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val links = remember(linkList) { categoryLinkMap(linkList, { it.mangaId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleUpdates = remember(updates, links, hiddenIds, hiddenRevealed, categoriesState, linkListState) {
        updates?.takeIf { hiddenRevealed || (categoriesState != null && linkListState != null) }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { u -> u.chapter.mangaId } }
    }
    val progress by app.libraryUpdater.progress.collectAsState()
    val visibleFoundCount = remember(progress.found, links, hiddenIds, hiddenRevealed, categoriesState, linkListState) {
        if (!hiddenRevealed && (categoriesState == null || linkListState == null)) 0 else filterHiddenSeries(progress.found, links, hiddenIds, hiddenRevealed) { u -> u.chapter.mangaId }.size
    }
    val res = context.resources
    SubPage(
        title = stringResource(R.string.library_updates),
        onBack = onBack,
        actions = {
            IconButton(enabled = !progress.running, onClick = { scope.launch { app.libraryUpdater.run(AppPrefs.skipCompleted(context)) } }) {
                Icon(SumikaIcons.Refresh, stringResource(R.string.library_check_updates), tint = SumikaColors.textPrimary)
            }
        },
        onRefresh = { scope.launch { app.libraryUpdater.run(AppPrefs.skipCompleted(context)) } },
        refreshing = progress.running,
    ) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                if (progress.running) {
                    Text(stringResource(R.string.updates_checking, progress.done, progress.total), color = SumikaColors.textSecondary, fontSize = 13.sp)
                    Spacer(Modifier.size(6.dp))
                    LinearProgressIndicator(
                        progress = { if (progress.total == 0) 0f else progress.done / progress.total.toFloat() },
                        color = SumikaColors.accent, trackColor = SumikaColors.outline, modifier = Modifier.fillMaxWidth(),
                    )
                } else if (progress.lastRunAt > 0) {
                    // With nothing new the page says so below: here only when it was checked.
                    Text(
                        if (visibleFoundCount == 0) stringResource(R.string.updates_checked, TimeFormat.ago(res, progress.lastRunAt))
                        else pluralStringResource(R.plurals.updates_result, visibleFoundCount, visibleFoundCount, TimeFormat.ago(res, progress.lastRunAt)),
                        color = SumikaColors.textSecondary, fontSize = 13.sp,
                    )
                    if (progress.failed.isNotEmpty()) {
                        Text(
                            stringResource(R.string.updates_failed, progress.failed.joinToString(", ")),
                            color = SumikaColors.danger, fontSize = 12.sp, maxLines = 3,
                        )
                    }
                }
            }
        }
        val list = visibleUpdates
        if (list != null && list.isEmpty() && !progress.running) {
            item { EmptyState(stringResource(R.string.updates_empty_title), stringResource(R.string.updates_empty_body), icon = SumikaIcons.Updates) }
        }
        var lastDay: String? = null
        list.orEmpty().forEach { u ->
            val day = dayLabel(res, u.chapter.dateUpload.takeIf { it > 0 } ?: u.chapter.dateFetch)
            if (day != lastDay) {
                lastDay = day
                item(key = "day-$day-${u.chapter.id}") { DayHeader(day) }
            }
            item(key = u.chapter.id) {
                val source = app.library.source(u.mangaSource)
                val released = if (u.chapter.dateUpload > 0) {
                    res.getString(R.string.updates_released, TimeFormat.date(u.chapter.dateUpload))
                } else {
                    res.getString(R.string.updates_release_unknown)
                }
                MediaListRow(
                    cover = coverRequest(context, source, effectiveCover(u)),
                    title = u.mangaTitle,
                    line1 = u.chapter.name,
                    line2 = released + " · " + res.getString(R.string.updates_found, TimeFormat.ago(res, u.chapter.dateFetch)),
                    onClick = { onRead(u.chapter.id) },
                ) {
                    IconButton(onClick = { onOpenManga(u.chapter.mangaId) }) {
                        Icon(SumikaIcons.Info, stringResource(R.string.updates_open_series), tint = SumikaColors.textSecondary)
                    }
                }
            }
        }
    }
}

/**
 * History: every series read, most recent first, with the last chapter, total read time and when it was
 * last read. The cross removes a series from the history (its read chapters stay read).
 */
@Composable
fun HistoryPage(onBack: () -> Unit, onOpenManga: (Long) -> Unit, onRead: (Long) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val scope = rememberCoroutineScope()
    val history by remember { app.library.history() }.collectAsStateWithLifecycle(null)
    // Shared with Home. Until the hidden categories are known no series is drawn: a hidden one could show for a moment.
    val categoriesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("manga.categories", app.library) { app.library.categories() }
    val linkListState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("manga.links", app.library) { app.library.categoryLinks() }
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val links = remember(linkList) { categoryLinkMap(linkList, { it.mangaId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleHistory = remember(history, links, hiddenIds, hiddenRevealed, categoriesState, linkListState) {
        history?.takeIf { hiddenRevealed || (categoriesState != null && linkListState != null) }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { h -> h.manga.id } }
    }
    var pendingClear by remember { mutableStateOf<Pair<Long, String>?>(null) }
    val res = context.resources
    SubPage(stringResource(R.string.library_history), onBack) {
        if (io.github.cascodombra.sumika.data.Incognito.on) {
            item { Text(stringResource(R.string.history_incognito), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
        }
        if (visibleHistory?.isEmpty() == true) {
            item { EmptyState(stringResource(R.string.history_empty_title), stringResource(R.string.history_empty_body), icon = SumikaIcons.History) }
        }
        var lastDay: String? = null
        visibleHistory.orEmpty().forEach { h ->
            val day = dayLabel(res, h.manga.lastReadAt)
            if (day != lastDay) {
                lastDay = day
                item(key = "day-$day-${h.manga.id}") { DayHeader(day) }
            }
            item(key = h.manga.id) {
                val source = app.library.source(h.manga.source)
                MediaListRow(
                    cover = coverRequest(context, source, effectiveCover(h.manga)),
                    title = h.manga.title,
                    line1 = h.chapterName?.let { name ->
                        if (h.chapterRead == false && (h.chapterPages ?: 0) > 0) {
                            "$name · " + res.getString(R.string.manga_page_of, (h.chapterPage ?: 0) + 1, h.chapterPages)
                        } else {
                            name
                        }
                    },
                    line2 = res.getString(
                        R.string.history_time,
                        TimeFormat.duration(res, h.manga.readMillis),
                        TimeFormat.ago(res, h.manga.lastReadAt),
                    ),
                    onClick = { h.chapterId?.let(onRead) ?: onOpenManga(h.manga.id) },
                ) {
                    IconButton(onClick = { pendingClear = h.manga.id to h.manga.title }) {
                        Icon(SumikaIcons.Close, stringResource(R.string.history_remove), tint = SumikaColors.textSecondary)
                    }
                }
            }
        }
    }
    pendingClear?.let { (mangaId, title) ->
        io.github.cascodombra.sumika.ui.common.ClearHistoryDialog(
            seriesTitle = title,
            isAnime = false,
            onDismiss = { pendingClear = null },
            onConfirm = { markUnread ->
                pendingClear = null
                scope.launch { app.library.clearHistory(mangaId, markUnread) }
            },
        )
    }
}

/** Downloads: the queue with progress, then the chapters on the phone by series, with the space they use. */
@Composable
fun DownloadsPage(onBack: () -> Unit, onOpenManga: (Long) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val queue by app.downloads.queue.collectAsStateWithLifecycle()
    val downloaded by app.downloads.downloaded.collectAsStateWithLifecycle()
    var size by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var series by remember { mutableStateOf<List<DownloadedSeries>?>(null) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(downloaded) {
        val disk = withContext(Dispatchers.IO) { app.downloads.onDisk() }
        size = disk.values.sumOf { it.values.sum() }
        combine(app.library.mangaByIds(disk.keys), app.library.chaptersByIds(disk.values.flatMap { it.keys })) { manga, chapters ->
            downloadedSeries(disk, manga, chapters)
        }.flowOn(Dispatchers.Default).flowWithLifecycle(lifecycle).collect { series = it }
    }
    // Until the hidden categories are known no series is drawn: a hidden one could show for a moment.
    val hidden by remember { app.library.hiddenSeries() }.collectAsStateWithLifecycle(null)
    val openSeries = remember { androidx.compose.runtime.mutableStateListOf<Long>() }
    var deleting by remember { mutableStateOf<DownloadedSeries?>(null) }
    var wifiOnly by remember(io.github.cascodombra.sumika.AppPrefs.downloadChanges) { mutableStateOf(io.github.cascodombra.sumika.AppPrefs.downloadWifiOnly(context)) }
    val hiddenRevealed by io.github.cascodombra.sumika.security.AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    // Null until known. Series hidden again meanwhile (the app came back from the background) lose their name here too.
    val secret = if (hiddenRevealed) emptySet() else hidden
    LaunchedEffect(hiddenRevealed) { if (!hiddenRevealed) deleting = null }
    deleting?.takeIf { secret != null && it.id !in secret }?.let { s ->
        DeleteSeriesDownloadsDialog(s, onDismiss = { deleting = null }, onDelete = {
            deleting = null
            app.downloads.deleteFinished(s.id, s.chapters.mapTo(HashSet()) { it.id })
        })
    }
    SubPage(
        title = stringResource(R.string.library_downloads),
        onBack = onBack,
        actions = {
            if (queue.any { it.error != null }) {
                TextButton(onClick = { app.downloads.retryAll() }) { Text(stringResource(R.string.downloads_retry_all), color = SumikaColors.accent) }
            }
            if (queue.isNotEmpty()) {
                TextButton(onClick = { app.downloads.clearQueue() }) { Text(stringResource(R.string.downloads_cancel_all), color = SumikaColors.danger) }
            }
        },
    ) {
        item {
            Text(
                pluralStringResource(R.plurals.downloads_summary, downloaded.size, downloaded.size, android.text.format.Formatter.formatShortFileSize(context, size)),
                color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (queue.isNotEmpty()) {
            item {
                DownloadControls(
                    queue.any { it.canRun }, queue.any { it.paused },
                    pause = { app.downloads.pauseAll() }, resume = { app.downloads.resumeAll() },
                )
            }
        }
        if (queue.isEmpty() && series?.isEmpty() == true) {
            item { EmptyState(stringResource(R.string.downloads_empty_title), stringResource(R.string.downloads_empty_body), icon = SumikaIcons.Download) }
        }
        queue.mapNotNull { q -> q.error?.let { SiteCheck.find(it) } }.distinctBy { it.host }.forEach { check ->
            item(key = "check-${check.host}") {
                SiteCheckCard(SiteCheck.message(check.host), onRetry = { app.downloads.retryAll() }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
        }
        if (queue.any { it.canRun }) {
            item(key = "network-banner") {
                DownloadWaitingBanner(wifiOnly) {
                    wifiOnly = false
                    io.github.cascodombra.sumika.AppPrefs.setDownloadWifiOnly(context, false)
                    app.downloads.start()
                }
            }
        }
        items(if (secret == null) emptyList() else queue, key = { it.chapterId }) { d ->
            val unnamed = !hiddenRevealed && (d.discreet || d.mangaId in secret.orEmpty())
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (unnamed) stringResource(R.string.auto_download_hidden) else d.mangaTitle, color = SumikaColors.textPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(
                        d.error ?: listOfNotNull(
                            d.chapterName.takeUnless { unnamed }, if (d.paused) stringResource(R.string.download_paused) else null,
                            if (d.total > 0) "${d.done}/${d.total}" else null,
                        ).joinToString(" · "),
                        color = if (d.error != null) SumikaColors.danger else SumikaColors.textSecondary,
                        fontSize = 13.sp, maxLines = 2,
                    )
                    if (d.error == null) {
                        Spacer(Modifier.size(6.dp))
                        if (d.paused || d.total > 0) {
                            LinearProgressIndicator(
                                progress = { if (d.total > 0) d.done / d.total.toFloat() else 0f },
                                color = if (d.paused) SumikaColors.textSecondary else SumikaColors.accent,
                                trackColor = SumikaColors.outline, modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(color = SumikaColors.accent, trackColor = SumikaColors.outline, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                if (d.error == null) {
                    DownloadPauseButton(d.paused) {
                        if (d.paused) app.downloads.resume(d.chapterId) else app.downloads.pause(d.chapterId)
                    }
                } else {
                    IconButton(onClick = { app.downloads.retry(d.chapterId) }) {
                        Icon(SumikaIcons.Refresh, stringResource(R.string.update_retry), tint = SumikaColors.accent)
                    }
                }
                IconButton(onClick = { app.downloads.cancel(d.chapterId) }) {
                    Icon(SumikaIcons.Close, stringResource(R.string.downloads_cancel), tint = SumikaColors.textSecondary)
                }
            }
        }
        val listed = series
        if (!listed.isNullOrEmpty() && secret != null) {
            item(key = "downloaded") { GroupTitle(stringResource(R.string.manga_downloaded), modifier = Modifier.padding(horizontal = 16.dp)) }
            val (unnamed, shown) = listed.partition { it.id in secret }
            shown.forEach { s ->
                val open = s.id in openSeries
                item(key = "s-${s.id}") {
                    DownloadedSeriesRow(
                        s, open, onOpenSeries = { onOpenManga(s.id) },
                        onToggle = { if (!openSeries.remove(s.id)) openSeries += s.id }, onDelete = { deleting = s },
                    )
                }
                if (open) items(s.chapters, key = { "d-${it.id}" }) { c -> DownloadedChapterRow(c) { app.downloads.deleteFinished(s.id, setOf(c.id)) } }
            }
            if (unnamed.isNotEmpty()) item(key = "hidden") {
                HiddenDownloadsRow(filesLabel(SeriesFiles(unnamed.sumOf { it.files.count }, unnamed.sumOf { it.files.bytes })))
            }
        }
    }
}

/**
 * Shown above a download queue that cannot start: there is no connection, or "Only on Wi-Fi" is on
 * and the current network is metered (mobile data, a hotspot or a Wi-Fi marked as metered).
 */
@Composable
fun DownloadWaitingBanner(wifiOnly: Boolean, onAllowMetered: () -> Unit) {
    val cost = io.github.cascodombra.sumika.net.rememberNetworkCost()
    val metered = wifiOnly && cost == io.github.cascodombra.sumika.net.NetworkCost.METERED
    val text = when {
        cost == io.github.cascodombra.sumika.net.NetworkCost.NONE -> stringResource(R.string.downloads_waiting_offline)
        metered -> stringResource(R.string.downloads_waiting_unmetered)
        else -> return
    }
    SoftCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Icon(SumikaIcons.Warning, contentDescription = null, tint = SumikaColors.accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(text, color = SumikaColors.textSecondary, fontSize = 13.sp)
            if (metered) {
                TextButton(onClick = onAllowMetered, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    Text(stringResource(R.string.downloads_allow_metered), color = SumikaColors.accent, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** Shared warning banner shown in category management when no device lock screen is configured. */
@Composable
fun NoLockWarningBanner() {
    SoftCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Icon(SumikaIcons.Warning, contentDescription = null, tint = SumikaColors.accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.categories_hidden_no_lock_warning), color = SumikaColors.textSecondary, fontSize = 13.sp)
    }
}

/** Shared confirmation dialog before hiding a category on a device without a secure lock screen. */
@Composable
fun HideWithoutLockDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    GlassDialog(
        onDismissRequest = onDismiss,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.categories_hide_confirm_title), color = SumikaColors.textPrimary) },
        text = { Text(stringResource(R.string.categories_hide_confirm_body), color = SumikaColors.textSecondary) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.categories_hide_confirm_action), color = SumikaColors.accent) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) }
        },
    )
}

/** Shared row for managing a category (rename, delete, and toggle Hidden). */
@Composable
fun CategoryManageRow(
    name: String,
    count: Int,
    hidden: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleHidden: (Boolean) -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    if (confirm) GlassDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.categories_delete_title, name)) },
        text = { Text(stringResource(R.string.categories_delete_body)) },
        confirmButton = {
            TextButton(onClick = { confirm = false; onDelete() }) {
                Text(stringResource(R.string.delete), color = SumikaColors.danger, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) } },
    )
    Column(Modifier.fillMaxWidth().clickable(onClick = onEdit).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, color = SumikaColors.textPrimary, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                val countText = pluralStringResource(R.plurals.library_count, count, count)
                Text(
                    if (hidden) "$countText · ${stringResource(R.string.categories_hidden_badge)}" else countText,
                    color = SumikaColors.textSecondary,
                    fontSize = 13.sp,
                )
            }
            Icon(SumikaIcons.Edit, null, tint = SumikaColors.textSecondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = { confirm = true }) {
                Icon(SumikaIcons.Delete, stringResource(R.string.categories_delete), tint = SumikaColors.danger)
            }
        }
        Row(
            Modifier.fillMaxWidth().clickable { onToggleHidden(!hidden) }.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (hidden) SumikaIcons.Hide else SumikaIcons.Show,
                contentDescription = null,
                tint = if (hidden) SumikaColors.accent else SumikaColors.textSecondary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.categories_hidden),
                color = SumikaColors.textSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = hidden,
                onCheckedChange = onToggleHidden,
                colors = SwitchDefaults.colors(checkedTrackColor = SumikaColors.accent, checkedThumbColor = SumikaColors.onAccent),
            )
        }
    }
}

/** Categories: create, rename, hide, and delete. Series are assigned from their page. */
@Composable
fun CategoriesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val scope = rememberCoroutineScope()
    val categories by remember { app.library.categories() }.collectAsStateWithLifecycle(emptyList())
    val links by remember { app.library.categoryLinks() }.collectAsStateWithLifecycle(emptyList())
    val lockAvailable by AppLock.available.collectAsStateWithLifecycle()
    val authTitle = stringResource(R.string.app_lock_prompt_categories_title)
    var editing by remember { mutableStateOf<CategoryEntity?>(null) }
    var creating by remember { mutableStateOf(false) }
    var confirmHideId by remember { mutableStateOf<Long?>(null) }
    SubPage(
        title = stringResource(R.string.library_categories),
        onBack = onBack,
        actions = { IconButton(onClick = { creating = true }) { Icon(SumikaIcons.Add, stringResource(R.string.categories_add), tint = SumikaColors.textPrimary) } },
    ) {
        if (!lockAvailable) {
            item(key = "no-lock-warning") { NoLockWarningBanner() }
        }
        if (categories.isEmpty()) {
            item { EmptyState(stringResource(R.string.categories_empty_title), stringResource(R.string.categories_empty_body), icon = SumikaIcons.Tag) }
        }
        items(categories, key = { it.id }) { c ->
            val count = links.count { it.categoryId == c.id }
            CategoryManageRow(
                name = c.name,
                count = count,
                hidden = c.hidden,
                onEdit = { editing = c },
                onDelete = { scope.launch { app.library.deleteCategory(c.id) } },
                onToggleHidden = { next ->
                    if (AppLock.canAuthenticate(context)) {
                        val activity = context.findFragmentActivity() ?: return@CategoryManageRow
                        AppLock.authenticate(
                            activity = activity,
                            title = authTitle,
                            onSuccess = { scope.launch { app.library.setCategoryHidden(c.id, next) } },
                        )
                    } else if (next) {
                        confirmHideId = c.id
                    } else {
                        scope.launch { app.library.setCategoryHidden(c.id, false) }
                    }
                },
            )
        }
    }
    confirmHideId?.let { id ->
        HideWithoutLockDialog(
            onDismiss = { confirmHideId = null },
            onConfirm = {
                confirmHideId = null
                scope.launch { app.library.setCategoryHidden(id, true) }
            },
        )
    }
    if (creating || editing != null) {
        NameDialog(
            title = stringResource(if (creating) R.string.categories_add else R.string.categories_rename),
            initial = editing?.name.orEmpty(),
            onDismiss = { creating = false; editing = null },
        ) { name ->
            val target = editing
            scope.launch { if (target == null) app.library.addCategory(name) else app.library.renameCategory(target.id, name) }
            creating = false
            editing = null
        }
    }
}

/** Asks for a name. The button says what it does: Create for something new, Save for a new name. */
@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.name_label)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onDone(text.trim()) }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = SumikaColors.textPrimary, unfocusedTextColor = SumikaColors.textPrimary,
                    focusedBorderColor = SumikaColors.accent, unfocusedBorderColor = SumikaColors.textSecondary,
                    focusedLabelColor = SumikaColors.accent, unfocusedLabelColor = SumikaColors.textSecondary,
                    cursorColor = SumikaColors.accent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onDone(text.trim()) }) {
                Text(
                    stringResource(if (initial.isEmpty()) R.string.create else R.string.save),
                    color = if (text.isNotBlank()) SumikaColors.accent else SumikaColors.textSecondary, fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) } },
    )
}

/** Picks the categories of one series, manga or anime. With none yet, it offers to create the first. */
@Composable
fun CategoryPickDialog(
    categories: List<Pair<Long, String>>?,
    chosen: MutableList<Long>,
    onCreate: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    if (categories == null) return // Still reading them: no flash of the empty message.
    if (creating) {
        NameDialog(stringResource(R.string.categories_add), "", onDismiss = { creating = false }) { creating = false; onCreate(it) }
        return
    }
    val empty = categories.isEmpty()
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (empty) R.string.categories_empty_title else R.string.categories_pick)) },
        text = {
            if (empty) Text(stringResource(R.string.categories_pick_empty))
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                categories.forEach { (id, name) ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .toggleable(id in chosen, role = Role.Checkbox) { if (it) chosen.add(id) else chosen.remove(id) }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = id in chosen, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp),
                            colors = CheckboxDefaults.colors(checkedColor = SumikaColors.accent, checkmarkColor = SumikaColors.onAccent, uncheckedColor = SumikaColors.textSecondary),
                        )
                        Text(name, color = SumikaColors.textPrimary, fontSize = 16.sp)
                    }
                }
                TextButton(onClick = { creating = true }) {
                    Icon(SumikaIcons.Add, null, tint = SumikaColors.accent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.categories_add), color = SumikaColors.accent)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (empty) creating = true else onSave() }) {
                Text(stringResource(if (empty) R.string.categories_add else R.string.save), color = SumikaColors.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) } },
    )
}
