package io.github.cascodombra.sumika.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.LibraryRow
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.components.ScreenHeader
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.image.coverRequest
import io.github.cascodombra.sumika.ui.common.CoverCard
import kotlinx.coroutines.launch

enum class LibraryFilter(val label: Int) {
    ALL(R.string.library_filter_all),
    READING(R.string.library_filter_reading),
    UNREAD(R.string.library_filter_unread),
    DOWNLOADED(R.string.library_filter_downloaded),
    COMPLETED(R.string.library_filter_completed),
}

enum class LibrarySort(val label: Int) {
    LAST_READ(R.string.library_sort_last_read),
    TITLE(R.string.library_sort_title),
    UNREAD(R.string.library_sort_unread),
    LATEST_UPLOAD(R.string.library_sort_latest),
    DATE_ADDED(R.string.library_sort_added),
}

/** Sub-pages of the Library, opened over the tabs. */
enum class LibraryPage { UPDATES, HISTORY, DOWNLOADS, CATEGORIES }

/** Filters and sorts library rows. Pure, so it is unit-tested. */
fun arrangeLibrary(
    rows: List<LibraryRow>,
    filter: LibraryFilter,
    sort: LibrarySort,
    ascending: Boolean,
    category: Long?,
    links: Map<Long, Set<Long>>,
    downloaded: Set<Long>,
): List<LibraryRow> {
    val filtered = rows.filter { r ->
        (category == null || category in links[r.manga.id].orEmpty()) && when (filter) {
            LibraryFilter.ALL -> true
            LibraryFilter.READING -> r.manga.lastReadAt > 0 && r.unread > 0
            LibraryFilter.UNREAD -> r.unread > 0
            LibraryFilter.DOWNLOADED -> r.manga.id in downloaded
            LibraryFilter.COMPLETED -> r.manga.status == 2 || r.manga.status == 4
        }
    }
    val cmp: Comparator<LibraryRow> = when (sort) {
        LibrarySort.TITLE -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.manga.title }
        LibrarySort.LAST_READ -> compareBy { it.manga.lastReadAt }
        LibrarySort.UNREAD -> compareBy { it.unread }
        LibrarySort.LATEST_UPLOAD -> compareBy { it.latestUpload ?: 0L }
        LibrarySort.DATE_ADDED -> compareBy { it.manga.dateAdded }
    }
    return filtered.sortedWith(if (ascending) cmp else cmp.reversed())
}

/**
 * Library: header with sort, History, the "check for new chapters" button (badge = new chapters)
 * and a menu for Updates, Downloads and Categories; then filter pills, category pills and the grid.
 */
@Composable
fun LibraryScreen(onOpenManga: (Long) -> Unit, onPage: (LibraryPage) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val library = app.library
    val scope = rememberCoroutineScope()
    val rows by remember { library.library() }.collectAsStateWithLifecycle(null)
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(emptyList())
    val linkList by remember { library.categoryLinks() }.collectAsStateWithLifecycle(emptyList())
    val progress by app.libraryUpdater.progress.collectAsState()
    val downloadedChapters by app.downloads.downloaded.collectAsStateWithLifecycle()
    val downloadedSeries = remember(downloadedChapters) { app.downloads.seriesWithDownloads() }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(runCatching { LibrarySort.valueOf(AppPrefs.librarySort(context)) }.getOrDefault(LibrarySort.LAST_READ)) }
    var ascending by rememberSaveable { mutableStateOf(AppPrefs.librarySortAsc(context)) }
    var category by rememberSaveable { mutableStateOf<Long?>(null) }
    var filterMenu by remember { mutableStateOf(false) }
    var newCategory by remember { mutableStateOf(false) }
    var categoriesFor by remember { mutableStateOf<Long?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    val links = remember(linkList) { linkList.groupBy({ it.mangaId }, { it.categoryId }).mapValues { it.value.toSet() } }
    val shown = remember(rows, filter, sort, ascending, category, links, downloadedSeries) {
        arrangeLibrary(rows.orEmpty(), filter, sort, ascending, category, links, downloadedSeries)
    }
    val res = context.resources

    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBarInset.current + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            ScreenHeader(stringResource(R.string.tab_library), modifier = Modifier.bleed(16.dp)) {
                // Filters live behind one icon, so the page keeps a single row of chips (the categories).
                Box {
                    IconButton(onClick = { filterMenu = true }) {
                        androidx.compose.material3.BadgedBox(badge = {
                            if (filter != LibraryFilter.ALL) androidx.compose.material3.Badge(containerColor = SumikaColors.accent)
                        }) {
                            Icon(Icons.Outlined.FilterList, stringResource(R.string.library_filter), tint = SumikaColors.textPrimary)
                        }
                    }
                    DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }, containerColor = io.github.cascodombra.sumika.designsystem.components.GlassMenu, shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = io.github.cascodombra.sumika.designsystem.components.GlassPopupBorder) {
                        LibraryFilter.entries.forEach { f ->
                            DropdownMenuItem(
                                text = { Text(stringResource(f.label), color = if (f == filter) SumikaColors.accent else SumikaColors.textPrimary) },
                                trailingIcon = { if (f == filter) Icon(Icons.Outlined.Check, null, tint = SumikaColors.accent) },
                                onClick = { filter = f; filterMenu = false },
                            )
                        }
                    }
                }
                Box {
                    IconButton(onClick = { sortMenu = true }) {
                        Icon(Icons.AutoMirrored.Outlined.Sort, stringResource(R.string.library_sort), tint = SumikaColors.textPrimary)
                    }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }, containerColor = io.github.cascodombra.sumika.designsystem.components.GlassMenu, shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = io.github.cascodombra.sumika.designsystem.components.GlassPopupBorder) {
                        LibrarySort.entries.forEach { s ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(s.label) + if (s == sort) (if (ascending) "  ↑" else "  ↓") else "",
                                        color = if (s == sort) SumikaColors.accent else SumikaColors.textPrimary,
                                    )
                                },
                                onClick = {
                                    // A new sort starts in its natural direction: A→Z for titles, newest/most first for the rest.
                                    if (s == sort) ascending = !ascending else { sort = s; ascending = s == LibrarySort.TITLE }
                                    AppPrefs.setLibrarySort(context, sort.name)
                                    AppPrefs.setLibrarySortAsc(context, ascending)
                                },
                            )
                        }
                    }
                }
                IconButton(onClick = { onPage(LibraryPage.HISTORY) }) {
                    Icon(Icons.Outlined.History, stringResource(R.string.library_history), tint = SumikaColors.textPrimary)
                }
                // Check the library for new chapters, then show what was found; the dot counts new ones.
                val freshTotal = rows.orEmpty().sumOf { it.fresh }
                IconButton(onClick = {
                    if (!progress.running) scope.launch { app.libraryUpdater.run(AppPrefs.skipCompleted(context)) }
                    onPage(LibraryPage.UPDATES)
                }) {
                    if (progress.running) {
                        CircularProgressIndicator(color = SumikaColors.accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                    } else {
                        androidx.compose.material3.BadgedBox(badge = {
                            if (freshTotal > 0) androidx.compose.material3.Badge(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent) {
                                Text(if (freshTotal > 99) "99+" else freshTotal.toString())
                            }
                        }) {
                            Icon(Icons.Outlined.NewReleases, stringResource(R.string.library_check_updates), tint = SumikaColors.textPrimary)
                        }
                    }
                }
                Box {
                    IconButton(onClick = { moreMenu = true }) {
                        Icon(Icons.Outlined.MoreVert, stringResource(R.string.more_options), tint = SumikaColors.textPrimary)
                    }
                    DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }, containerColor = io.github.cascodombra.sumika.designsystem.components.GlassMenu, shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = io.github.cascodombra.sumika.designsystem.components.GlassPopupBorder) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_updates), color = SumikaColors.textPrimary) },
                            leadingIcon = { Icon(Icons.Outlined.NewReleases, null, tint = SumikaColors.textPrimary) },
                            onClick = { moreMenu = false; onPage(LibraryPage.UPDATES) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_downloads), color = SumikaColors.textPrimary) },
                            leadingIcon = { Icon(Icons.Outlined.Download, null, tint = SumikaColors.textPrimary) },
                            onClick = { moreMenu = false; onPage(LibraryPage.DOWNLOADS) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_categories), color = SumikaColors.textPrimary) },
                            leadingIcon = { Icon(Icons.Outlined.Category, null, tint = SumikaColors.textPrimary) },
                            onClick = { moreMenu = false; onPage(LibraryPage.CATEGORIES) },
                        )
                    }
                }
            }
        }
        // One row: all, the user's categories, and + to make a new one.
        item(span = { GridItemSpan(maxLineSpan) }) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.bleed(16.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
                item { PillChip(stringResource(R.string.categories_all), category == null) { category = null } }
                items(categories, key = { it.id }) { c -> PillChip(c.name, category == c.id) { category = if (category == c.id) null else c.id } }
                item {
                    Box(
                        Modifier.size(38.dp).clip(androidx.compose.foundation.shape.CircleShape)
                            .border(1.dp, SumikaColors.textPrimary.copy(alpha = 0.22f), androidx.compose.foundation.shape.CircleShape)
                            .clickable { newCategory = true },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Add, stringResource(R.string.categories_add), tint = SumikaColors.textPrimary, modifier = Modifier.size(20.dp)) }
                }
            }
        }
        if (rows != null && shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    title = stringResource(R.string.library_empty_title),
                    body = stringResource(if (rows!!.isEmpty()) R.string.library_empty_body else R.string.library_empty_filtered),
                    icon = Icons.AutoMirrored.Outlined.LibraryBooks,
                )
            }
        } else if (shown.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    pluralStringResource(R.plurals.library_count, shown.size, shown.size),
                    color = SumikaColors.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        items(shown, key = { it.manga.id }) { r ->
            val source = library.source(r.manga.source)
            CoverCard(
                title = r.manga.title,
                cover = coverRequest(context, source, r.manga.thumbnailUrl),
                subtitle = source?.name,
                badge = when {
                    r.fresh > 0 -> res.getString(R.string.library_badge_new, r.fresh)
                    r.unread > 0 -> r.unread.toString()
                    else -> null
                },
                badgeAccent = r.fresh > 0,
                // Long press: choose the categories of this series.
                onLongClick = { categoriesFor = r.manga.id },
            ) { onOpenManga(r.manga.id) }
        }
    }
    if (newCategory) {
        io.github.cascodombra.sumika.ui.library.NameDialog(stringResource(R.string.categories_add), "", onDismiss = { newCategory = false }) { name ->
            newCategory = false
            if (name.isNotBlank()) scope.launch { library.addCategory(name) }
        }
    }
    categoriesFor?.let { id -> io.github.cascodombra.sumika.ui.manga.CategoryDialog(id) { categoriesFor = null } }
}

/** Lets a full-width item ignore the grid's side padding, so headers line up with the other tabs. */
fun Modifier.bleed(horizontal: Dp): Modifier = layout { measurable, constraints ->
    val px = horizontal.roundToPx()
    val placeable = measurable.measure(
        constraints.copy(minWidth = constraints.minWidth + 2 * px, maxWidth = constraints.maxWidth + 2 * px),
    )
    layout(constraints.maxWidth, placeable.height) { placeable.place(-px, 0) }
}
