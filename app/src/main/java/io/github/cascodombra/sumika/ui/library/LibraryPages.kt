package io.github.cascodombra.sumika.ui.library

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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.CategoryEntity
import io.github.cascodombra.sumika.data.categoryLinkMap
import io.github.cascodombra.sumika.data.filterHiddenSeries
import io.github.cascodombra.sumika.designsystem.components.EmptyState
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
import kotlinx.coroutines.launch

/** Full-screen page shell over the tabs: back arrow, title, optional actions, then the content. */
@Composable
fun SubPage(
    title: String,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().background(SumikaColors.background).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f)) { PageHeader(title, stringResource(R.string.back), onBack) }
            actions()
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp), content = content)
    }
}

/** Groups items by day for list headers ("Today", "Yesterday", the date). */
private fun dayLabel(res: android.content.res.Resources, at: Long): String {
    val ago = TimeFormat.ago(res, at)
    val now = System.currentTimeMillis()
    return when {
        at <= 0 -> res.getString(R.string.updates_unknown_date)
        android.text.format.DateUtils.isToday(at) -> res.getString(R.string.time_today)
        android.text.format.DateUtils.isToday(at + 24 * 3600 * 1000L) -> res.getString(R.string.time_yesterday)
        now - at < 7L * 24 * 3600 * 1000 -> ago
        else -> TimeFormat.date(at)
    }
}

@Composable
private fun DayHeader(text: String) {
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
    val categories by remember { app.library.categories() }.collectAsStateWithLifecycle(emptyList())
    val linkList by remember { app.library.categoryLinks() }.collectAsStateWithLifecycle(emptyList())
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val links = remember(linkList) { categoryLinkMap(linkList, { it.mangaId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleUpdates = remember(updates, links, hiddenIds, hiddenRevealed) {
        updates?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { u -> u.chapter.mangaId } }
    }
    val progress by app.libraryUpdater.progress.collectAsState()
    val visibleFoundCount = remember(progress.found, links, hiddenIds, hiddenRevealed) {
        filterHiddenSeries(progress.found, links, hiddenIds, hiddenRevealed) { u -> u.chapter.mangaId }.size
    }
    val res = context.resources
    SubPage(
        title = stringResource(R.string.library_updates),
        onBack = onBack,
        actions = {
            IconButton(enabled = !progress.running, onClick = { scope.launch { app.libraryUpdater.run(AppPrefs.skipCompleted(context)) } }) {
                Icon(Icons.Outlined.Refresh, stringResource(R.string.library_check_updates), tint = SumikaColors.textPrimary)
            }
        },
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
                    Text(
                        pluralStringResource(R.plurals.updates_result, visibleFoundCount, visibleFoundCount, TimeFormat.ago(res, progress.lastRunAt)),
                        color = SumikaColors.textSecondary, fontSize = 13.sp,
                    )
                    if (progress.failed.isNotEmpty()) {
                        Text(
                            stringResource(R.string.updates_failed, progress.failed.joinToString(", ")),
                            color = Color(0xFFFF8A95), fontSize = 12.sp, maxLines = 3,
                        )
                    }
                }
            }
        }
        val list = visibleUpdates
        if (list != null && list.isEmpty() && !progress.running) {
            item { EmptyState(stringResource(R.string.updates_empty_title), stringResource(R.string.updates_empty_body), icon = Icons.Outlined.NewReleases) }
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
                        Icon(Icons.Outlined.Info, stringResource(R.string.updates_open_series), tint = SumikaColors.textSecondary)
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
    val categories by remember { app.library.categories() }.collectAsStateWithLifecycle(emptyList())
    val linkList by remember { app.library.categoryLinks() }.collectAsStateWithLifecycle(emptyList())
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val links = remember(linkList) { categoryLinkMap(linkList, { it.mangaId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleHistory = remember(history, links, hiddenIds, hiddenRevealed) {
        history?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { h -> h.manga.id } }
    }
    var pendingClear by remember { mutableStateOf<Pair<Long, String>?>(null) }
    val res = context.resources
    SubPage(stringResource(R.string.library_history), onBack) {
        if (AppPrefs.incognito(context)) {
            item { Text(stringResource(R.string.history_incognito), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
        }
        if (visibleHistory?.isEmpty() == true) {
            item { EmptyState(stringResource(R.string.history_empty_title), stringResource(R.string.history_empty_body), icon = Icons.Outlined.History) }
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
                        Icon(Icons.Outlined.Close, stringResource(R.string.history_remove), tint = SumikaColors.textSecondary)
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

/** Downloads: the queue with progress (cancel per chapter or all) and the space used. */
@Composable
fun DownloadsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val queue by app.downloads.queue.collectAsStateWithLifecycle()
    val downloaded by app.downloads.downloaded.collectAsStateWithLifecycle()
    val size = remember(downloaded) { app.downloads.sizeBytes() }
    var wifiOnly by remember { mutableStateOf(io.github.cascodombra.sumika.AppPrefs.downloadWifiOnly(context)) }
    SubPage(
        title = stringResource(R.string.library_downloads),
        onBack = onBack,
        actions = {
            if (queue.isNotEmpty()) {
                TextButton(onClick = { app.downloads.clearQueue() }) { Text(stringResource(R.string.downloads_cancel_all), color = SumikaColors.accent) }
            }
        },
    ) {
        item {
            Text(
                pluralStringResource(R.plurals.downloads_summary, downloaded.size, downloaded.size, android.text.format.Formatter.formatShortFileSize(context, size)),
                color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (queue.isEmpty()) {
            item { EmptyState(stringResource(R.string.downloads_empty_title), stringResource(R.string.downloads_empty_body), icon = Icons.Rounded.Download) }
        }
        if (queue.any { it.error == null }) {
            item(key = "network-banner") {
                DownloadWaitingBanner(wifiOnly) {
                    wifiOnly = false
                    io.github.cascodombra.sumika.AppPrefs.setDownloadWifiOnly(context, false)
                    app.downloads.start()
                }
            }
        }
        items(queue, key = { it.chapterId }) { d ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(d.mangaTitle, color = SumikaColors.textPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(
                        d.error ?: if (d.total > 0) "${d.chapterName} · ${d.done}/${d.total}" else d.chapterName,
                        color = if (d.error != null) Color(0xFFFF8A95) else SumikaColors.textSecondary,
                        fontSize = 13.sp, maxLines = 2,
                    )
                    if (d.error == null) {
                        Spacer(Modifier.size(6.dp))
                        if (d.total > 0) {
                            LinearProgressIndicator(progress = { d.done / d.total.toFloat() }, color = SumikaColors.accent, trackColor = SumikaColors.outline, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(color = SumikaColors.accent, trackColor = SumikaColors.outline, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                IconButton(onClick = { app.downloads.cancel(d.chapterId) }) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.downloads_cancel), tint = SumikaColors.textSecondary)
                }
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
        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = SumikaColors.accent, modifier = Modifier.size(22.dp))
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
        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = SumikaColors.accent, modifier = Modifier.size(22.dp))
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
            Icon(Icons.Outlined.Edit, null, tint = SumikaColors.textSecondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.categories_delete), tint = SumikaColors.textSecondary)
            }
        }
        Row(
            Modifier.fillMaxWidth().clickable { onToggleHidden(!hidden) }.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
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
        actions = { IconButton(onClick = { creating = true }) { Icon(Icons.Outlined.Add, stringResource(R.string.categories_add), tint = SumikaColors.textPrimary) } },
    ) {
        if (!lockAvailable) {
            item(key = "no-lock-warning") { NoLockWarningBanner() }
        }
        if (categories.isEmpty()) {
            item { EmptyState(stringResource(R.string.categories_empty_title), stringResource(R.string.categories_empty_body), icon = Icons.Outlined.Category) }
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

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    GlassDialog(
        onDismissRequest = onDismiss,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(title, color = SumikaColors.textPrimary) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions.Default,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = SumikaColors.textPrimary, unfocusedTextColor = SumikaColors.textPrimary,
                    focusedBorderColor = SumikaColors.accent, cursorColor = SumikaColors.accent,
                ),
            )
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onDone(text.trim()) }) { Text(stringResource(R.string.ok), color = SumikaColors.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) } },
    )
}
