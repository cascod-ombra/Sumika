package io.github.cascodombra.sumika.ui.library

import androidx.compose.foundation.layout.height
import io.github.cascodombra.sumika.data.info
import io.github.cascodombra.sumika.ui.common.Refreshable
import io.github.cascodombra.sumika.ui.common.UnderHeader
import io.github.cascodombra.sumika.designsystem.components.ScreenHeaderSpace
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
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
import io.github.cascodombra.sumika.ui.explore.safeFilters
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import io.github.cascodombra.sumika.data.categoryLinkMap
import io.github.cascodombra.sumika.data.filterHiddenSeries
import io.github.cascodombra.sumika.data.visibleCategories
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.components.ScreenHeader
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.image.coverRequest
import io.github.cascodombra.sumika.image.effectiveCover
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.security.findFragmentActivity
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
 * Library: header with search, filter and sort, and a menu for Updates, History, Downloads and Categories; then
 * the category pills and the grid. The search field shows only when asked for.
 */
@Composable
fun LibraryScreen(onOpenManga: (Long) -> Unit, onPage: (LibraryPage) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val library = app.library
    val scope = rememberCoroutineScope()
    // Started again with the incognito session, so the badges of one are never shown in the other.
    val rows by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("manga.library", library) { library.library() }
    // Shared with Home. Until the hidden categories are known no series is drawn: a hidden one could show for a moment.
    val categoriesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("manga.categories", library) { library.categories() }
    val linkListState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("manga.links", library) { library.categoryLinks() }
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    val progress by app.libraryUpdater.progress.collectAsState()
    val downloadedChapters by app.downloads.downloaded.collectAsStateWithLifecycle()
    val downloadedSeries = remember(downloadedChapters) { app.downloads.seriesWithDownloads() }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(runCatching { LibrarySort.valueOf(AppPrefs.librarySort(context)) }.getOrDefault(LibrarySort.LAST_READ)) }
    var ascending by rememberSaveable { mutableStateOf(AppPrefs.librarySortAsc(context)) }
    var category by rememberSaveable { mutableStateOf<Long?>(null) }
    val search = rememberLibrarySearch()
    val query = search.query
    var newCategory by remember { mutableStateOf(false) }
    var categoriesFor by remember { mutableStateOf<Long?>(null) }
    var bulkMigrating by remember { mutableStateOf(false) }
    val links = remember(linkList) { categoryLinkMap(linkList, { it.mangaId }, { it.categoryId }) }
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleCats = remember(categories, hiddenRevealed) { visibleCategories(categories, hiddenRevealed) { it.hidden } }
    val visibleRows = remember(rows, links, hiddenIds, hiddenRevealed, categoriesState, linkListState) {
        rows?.takeIf { hiddenRevealed || (categoriesState != null && linkListState != null) }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { r -> r.manga.id } }
    }
    val activeCategory = category?.takeIf { id -> visibleCats.any { it.id == id } }
    LaunchedEffect(visibleCats, category) {
        if (categoriesState != null && category != null && visibleCats.none { it.id == category }) category = null
    }
    val shown = remember(visibleRows, filter, sort, ascending, activeCategory, links, downloadedSeries, query) {
        val q = query.trim()
        arrangeLibrary(visibleRows.orEmpty(), filter, sort, ascending, activeCategory, links, downloadedSeries)
            .filter { q.isEmpty() || it.manga.info().names.any { name -> name.contains(q, ignoreCase = true) } }
    }
    val res = context.resources
    val counts = remember(visibleRows, links) { visibleRows?.let { list -> categoryCounts(list.map { it.manga.id }, links) } }
    val showHiddenPromptTitle = stringResource(R.string.app_lock_prompt_hidden_title)

    val fresh = visibleRows.orEmpty().sumOf { it.fresh }
    val menuEntries = buildList {
        add(
            LibraryMenuEntry(SumikaIcons.Updates, stringResource(R.string.library_updates), fresh) {
                if (!progress.running) scope.launch { app.libraryUpdater.run(AppPrefs.skipCompleted(context)) }
                onPage(LibraryPage.UPDATES)
            },
        )
        add(LibraryMenuEntry(SumikaIcons.Download, stringResource(R.string.library_downloads)) { onPage(LibraryPage.DOWNLOADS) })
        add(LibraryMenuEntry(SumikaIcons.Tag, stringResource(R.string.library_categories)) { onPage(LibraryPage.CATEGORIES) })
        if (!visibleRows.isNullOrEmpty()) add(LibraryMenuEntry(SumikaIcons.Migrate, stringResource(R.string.bulk_menu)) { bulkMigrating = true })
        if (hiddenIds.isNotEmpty() || hiddenRevealed) {
            if (hiddenRevealed) {
                add(LibraryMenuEntry(SumikaIcons.Hide, stringResource(R.string.library_hide_hidden)) {
                    AppLock.setHiddenRevealed(false)
                })
            } else {
                add(LibraryMenuEntry(SumikaIcons.Show, stringResource(R.string.library_show_hidden)) {
                    if (AppLock.canAuthenticate(context)) {
                        val activity = context.findFragmentActivity() ?: return@LibraryMenuEntry
                        AppLock.authenticate(
                            activity = activity,
                            title = showHiddenPromptTitle,
                            onSuccess = { AppLock.setHiddenRevealed(true) },
                        )
                    } else {
                        AppLock.setHiddenRevealed(true)
                    }
                })
            }
        }
    }
    val grid = rememberLazyGridState()
    // The search button stays on screen: the field it opens is at the top of the list.
    LaunchedEffect(search.typing) { if (search.typing) grid.scrollToItem(0) }
    UnderHeader(scroll = { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }, header = {
            ScreenHeader(stringResource(R.string.tab_library), modifier = Modifier.padding(end = 9.dp)) {
                LibraryActions(
                    filters = LibraryFilter.entries.map { stringResource(it.label) },
                    filter = filter.ordinal,
                    onFilter = { filter = LibraryFilter.entries[it] },
                    sorts = LibrarySort.entries.map { stringResource(it.label) },
                    sort = sort.ordinal,
                    ascending = ascending,
                    onSort = { i ->
                        val s = LibrarySort.entries[i]
                        // A new sort starts in its natural direction: A→Z for titles, newest/most first for the rest.
                        if (s == sort) ascending = !ascending else { sort = s; ascending = s == LibrarySort.TITLE }
                        AppPrefs.setLibrarySort(context, sort.name)
                        AppPrefs.setLibrarySortAsc(context, ascending)
                    },
                    onHistory = { onPage(LibraryPage.HISTORY) },
                    running = progress.running,
                    fresh = fresh,
                    menu = menuEntries,
                    search = search.takeIf { !visibleRows.isNullOrEmpty() || it.open },
                )
            }
    }) {
    Refreshable(progress.running, onRefresh = { scope.launch { app.libraryUpdater.run(AppPrefs.skipCompleted(context)) } }, enabled = !visibleRows.isNullOrEmpty(), long = true, top = ScreenHeaderSpace) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        state = grid,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBarInset.current + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Room for the header, which stays above the list.
        item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(ScreenHeaderSpace)) }
        if (search.open) item(key = "search", span = { GridItemSpan(maxLineSpan) }) { LibrarySearchField(search) }
        // With a key, so opening the search above does not lose how far the chips were scrolled.
        item(key = "categories", span = { GridItemSpan(maxLineSpan) }) {
            if (categoriesState == null) Spacer(Modifier.height(40.dp)) else CategoryChips(visibleCats.map { it.id to it.name }, activeCategory, { category = it }, { newCategory = true }, Modifier.bleed(16.dp), counts)
        }
        if (visibleRows != null && shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    title = stringResource(R.string.library_empty_title),
                    body = stringResource(if (visibleRows.isEmpty()) R.string.library_empty_body else R.string.library_empty_filtered),
                    icon = SumikaIcons.Library,
                )
            }
        } else if (shown.isNotEmpty() && (query.isNotBlank() || filter.ordinal != 0)) {
            // How many are left by the search or the filter; without them the chips already say it.
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    pluralStringResource(R.plurals.library_count, shown.size, shown.size),
                    color = SumikaColors.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                )
            }
        }
        items(shown, key = { it.manga.id }) { r ->
            val source = library.source(r.manga.source)
            CoverCard(
                title = r.manga.title,
                cover = coverRequest(context, source, effectiveCover(r.manga)),
                subtitle = source?.name,
                badge = when {
                    r.fresh > 0 -> res.getString(R.string.library_badge_new, r.fresh)
                    r.unread > 0 -> r.unread.toString()
                    else -> null
                },
                badgeAccent = r.fresh > 0,
                progress = seriesProgress(r.total, r.unread),
                // Long press: choose the categories of this series.
                onLongClick = { categoriesFor = r.manga.id },
            ) { onOpenManga(r.manga.id) }
        }
    }
    }
    }
    if (newCategory) {
        io.github.cascodombra.sumika.ui.library.NameDialog(stringResource(R.string.categories_add), "", onDismiss = { newCategory = false }) { name ->
            newCategory = false
            if (name.isNotBlank()) scope.launch { library.addCategory(name) }
        }
    }
    categoriesFor?.let { id -> io.github.cascodombra.sumika.ui.manga.CategoryDialog(id) { categoriesFor = null } }
    if (bulkMigrating) MangaBulkMigrate(visibleRows.orEmpty()) { bulkMigrating = false }
}

/** Bulk migration for the manga library: targets are the catalogue sources in the languages shown in Explore. */
@Composable
private fun MangaBulkMigrate(rows: List<LibraryRow>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val library = app.library
    val extensions by app.extensions.extensions.collectAsStateWithLifecycle()
    val device = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language
    val missing = stringResource(R.string.manga_missing_source_short)
    val targets = remember(extensions) {
        val loaded = extensions.filterIsInstance<io.github.cascodombra.sumika.extension.Extension.Loaded>()
        val langs = io.github.cascodombra.sumika.ui.common.SourceLanguages.enabled(
            io.github.cascodombra.sumika.ui.common.SourceLanguages.saved(context, false), device,
            loaded.map { e -> e.sources.mapNotNull { (it as? eu.kanade.tachiyomi.source.CatalogueSource)?.lang }.toSet() },
        )
        loaded.flatMap { it.sources }.filterIsInstance<eu.kanade.tachiyomi.source.CatalogueSource>()
            .filter { it.lang in langs }.sortedBy { it.name.lowercase() }
    }
    val series = remember(rows) {
        rows.map { r ->
            val source = library.source(r.manga.source)
            io.github.cascodombra.sumika.ui.common.BulkSeries(r.manga.id, r.manga.title, r.manga.source, source?.name ?: missing, source != null, r.manga.info().source.title)
        }
    }
    io.github.cascodombra.sumika.ui.common.BulkMigrateScreen(
        series = series,
        sources = targets,
        sourceId = { it.id },
        sourceName = { s -> if (targets.count { it.name == s.name } > 1) "${s.name} (${s.lang.uppercase()})" else s.name },
        search = { s, q -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { s.getSearchManga(1, q, s.safeFilters()).mangas } },
        resultTitle = { it.title },
        chapterCount = { s, t ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val chapters = s.getMangaUpdate(t, emptyList(), fetchDetails = false, fetchChapters = true).chapters()
                io.github.cascodombra.sumika.data.distinctChapterCount(
                    chapters.distinctBy { it.url }.map { c -> c.chapter_number.takeIf { it >= 0 } ?: io.github.cascodombra.sumika.data.guessNumber(c.name) },
                )
            }
        },
        owned = { id -> io.github.cascodombra.sumika.data.distinctChapterCount(library.chaptersOnce(id).map { it.number }) },
        anime = false,
        migrate = { id, s, t, o -> library.migrate(id, s, t, o) },
        onDismiss = onDismiss,
    )
}

/** Lets a full-width item ignore the grid's side padding, so headers line up with the other tabs. */
fun Modifier.bleed(horizontal: Dp): Modifier = layout { measurable, constraints ->
    val px = horizontal.roundToPx()
    val placeable = measurable.measure(
        constraints.copy(minWidth = constraints.minWidth + 2 * px, maxWidth = constraints.maxWidth + 2 * px),
    )
    layout(constraints.maxWidth, placeable.height) { placeable.place(-px, 0) }
}
