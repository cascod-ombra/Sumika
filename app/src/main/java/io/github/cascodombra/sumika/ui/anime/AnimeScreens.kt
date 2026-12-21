package io.github.cascodombra.sumika.ui.anime

import io.github.cascodombra.sumika.ui.library.LibraryActions
import io.github.cascodombra.sumika.ui.library.LibraryMenuEntry
import io.github.cascodombra.sumika.ui.library.CategoryChips
import io.github.cascodombra.sumika.ui.library.CategoryManageRow
import io.github.cascodombra.sumika.ui.library.HideWithoutLockDialog
import io.github.cascodombra.sumika.ui.library.NameDialog
import io.github.cascodombra.sumika.ui.library.NoLockWarningBanner
import io.github.cascodombra.sumika.ui.library.bleed
import io.github.cascodombra.sumika.data.categoryLinkMap
import io.github.cascodombra.sumika.data.filterHiddenSeries
import io.github.cascodombra.sumika.data.hiddenSeriesKeys
import io.github.cascodombra.sumika.data.visibleCategories
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.security.findFragmentActivity
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import io.github.cascodombra.sumika.ui.common.DownloadState
import io.github.cascodombra.sumika.ui.common.ItemDownload
import io.github.cascodombra.sumika.ui.common.ListAction
import io.github.cascodombra.sumika.anime.download.EpisodeDownload
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.rounded.Download
import io.github.cascodombra.sumika.designsystem.components.GroupTitle
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.outlined.Done
import androidx.compose.foundation.combinedClickable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import io.github.cascodombra.sumika.AppPrefs
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.DeleteOutline
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.AnimeHistoryRow
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.data.MissingSourceException
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.NavigationRow
import io.github.cascodombra.sumika.designsystem.components.PageHeader
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.components.ScreenHeader
import io.github.cascodombra.sumika.designsystem.components.SearchField
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.designsystem.theme.onColorFor
import io.github.cascodombra.sumika.designsystem.theme.tuneCoverColor
import io.github.cascodombra.sumika.image.animeCoverRequest
import io.github.cascodombra.sumika.image.animeCoverRequestBuilder
import io.github.cascodombra.sumika.image.effectiveCover
import io.github.cascodombra.sumika.image.localCoverStamp
import io.github.cascodombra.sumika.image.resolveEffectiveCover
import io.github.cascodombra.sumika.ui.common.SeriesNoteCard
import io.github.cascodombra.sumika.ui.common.SeriesNoteDialog
import io.github.cascodombra.sumika.ui.common.ContinueCard
import io.github.cascodombra.sumika.ui.common.CoverCard
import io.github.cascodombra.sumika.ui.common.CoverRow
import io.github.cascodombra.sumika.ui.common.MediaListRow
import io.github.cascodombra.sumika.ui.common.SectionHeader
import io.github.cascodombra.sumika.ui.explore.ExploreRequest
import io.github.cascodombra.sumika.ui.format.TimeFormat
import io.github.cascodombra.sumika.ui.home.HintCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pages opened over the anime tabs. */
enum class AnimeLibraryPage { UPDATES, HISTORY, DOWNLOADS, CATEGORIES }

/** Navigation state of the anime side. Reset whenever the mode or the tab changes. */
object AnimeNav {
    var openAnime by mutableStateOf<Long?>(null)
    var playEpisode by mutableStateOf<Long?>(null)
    var libraryPage by mutableStateOf<AnimeLibraryPage?>(null)
    /** A title tapped in Home recommendations: Explore searches it across anime sources. */
    var pendingSearch by mutableStateOf<String?>(null)
    /** A tag tapped on an anime page: its source and the tag, for Explore. */
    var pendingTag by mutableStateOf<Pair<Long, String>?>(null)

    fun play(engine: AnimeEngine, episodeId: Long) {
        engine.prefetchVideos(episodeId)
        playEpisode = episodeId
    }

    fun reset() {
        openAnime = null
        playEpisode = null
        libraryPage = null
        pendingSearch = null
        pendingTag = null
    }
}

@Composable
private fun engine(): AnimeEngine {
    val app = LocalContext.current.applicationContext as SumikaApplication
    return remember { app.animeEngine() }
}

/** Anime Home: same sections as manga, with watch time and last watched on everything. */
@Composable
fun AnimeHome(header: @Composable () -> Unit, onOpenExplore: () -> Unit, onOpenLibrary: () -> Unit) {
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    val res = context.resources
    val history by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.history", library) { library.history() }
    val updatesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.updates", library) { library.updates() }
    val rowsState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.library", library) { library.library() }
    val categoriesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.categories", library) { library.categories() }
    val linkListState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.links", library) { library.categoryLinks() }
    val rows = rowsState.orEmpty()
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    // Nothing from the library is drawn before the hidden categories are known: otherwise a hidden series could show for a moment.
    val privacyReady = hiddenRevealed || (categoriesState != null && linkListState != null)
    val links = remember(linkList) { categoryLinkMap(linkList, { it.animeId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleHistory = remember(history, links, hiddenIds, hiddenRevealed, privacyReady) {
        history?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { h -> h.anime.id }.take(30) }
    }
    val visibleUpdates = remember(updatesState, links, hiddenIds, hiddenRevealed, privacyReady) {
        updatesState?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { u -> u.episode.animeId }.take(20) }
    }
    val visibleRows = remember(rowsState, links, hiddenIds, hiddenRevealed, privacyReady) {
        rowsState?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { r -> r.anime.id } }
    }
    val hiddenKeys = remember(categoriesState, linkListState, rowsState, history, links, hiddenIds, hiddenRevealed) {
        when {
            hiddenRevealed -> io.github.cascodombra.sumika.data.HiddenSeriesKeys()
            categoriesState == null -> null
            hiddenIds.isEmpty() -> io.github.cascodombra.sumika.data.HiddenSeriesKeys()
            linkListState == null || rowsState == null || history == null -> null
            else -> hiddenSeriesKeys(
                items = rows.map { it.anime } + history.orEmpty().map { it.anime },
                links = links,
                hiddenCategoryIds = hiddenIds,
                revealed = false,
                seriesId = { it.id },
                anilistId = { it.anilistId },
                malId = { it.malId },
                title = { it.title },
            )
        }
    }
    val customCovers by remember { library.customCovers() }.collectAsStateWithLifecycle(emptyMap())
    val extensions by engine.extensions.extensions.collectAsStateWithLifecycle()
    val favorites = remember(extensions) { AppPrefs.favoriteSources(context, true).mapNotNull { library.source(it) as? AnimeCatalogueSource } }
    val scope = rememberCoroutineScope()
    val discovery = io.github.cascodombra.sumika.ui.home.rememberSuggestions("ANIME", hiddenKeys)
    val becauseOf = discovery.source
    val because = discovery.because
    val recs = discovery.recommended
    val now = remember { System.currentTimeMillis() }
    val left = remember(visibleRows) { io.github.cascodombra.sumika.ui.home.unfinished(visibleRows.orEmpty(), now, lastAt = { it.anime.lastWatchedAt }, left = { it.unseen }, total = { it.total }) }
    val pick = remember(visibleRows) { io.github.cascodombra.sumika.ui.home.dailyPick(visibleRows.orEmpty()) }
    val search: (String) -> Unit = { AnimeNav.pendingSearch = it; onOpenExplore() }

    LazyColumn(contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        item { header() }
        val list = visibleHistory.orEmpty()
        val cont = list.firstOrNull()
        if (cont != null) {
            item(key = "continue") {
                val color = cont.anime.coverColor?.takeIf { ThemeState.coverColors }?.let { Color(it) } ?: SumikaColors.accent
                Column {
                    SectionHeader(stringResource(R.string.anime_continue_watching))
                    ContinueCard(
                        cover = animeCoverRequest(context, library.source(cont.anime.source), effectiveCover(cont.anime)),
                        color = color,
                        title = cont.anime.title,
                        line1 = continueLine(cont),
                        line2 = res.getString(R.string.anime_watch_time, TimeFormat.duration(res, cont.anime.watchMillis), TimeFormat.ago(res, cont.anime.lastWatchedAt)),
                    ) {
                        val ep = cont.episodeId
                        if (ep != null && cont.episodeSeen != true) AnimeNav.play(engine, ep) else AnimeNav.openAnime = cont.anime.id
                    }
                }
            }
        }
        if (list.isNotEmpty()) {
            item(key = "history") {
                Column {
                    SectionHeader(stringResource(R.string.anime_recent), stringResource(R.string.home_see_all)) { AnimeNav.libraryPage = AnimeLibraryPage.HISTORY; onOpenLibrary() }
                    CoverRow(list, key = { it.anime.id }) { h ->
                        CoverCard(
                            title = h.anime.title,
                            cover = animeCoverRequest(context, library.source(h.anime.source), effectiveCover(h.anime)),
                            subtitle = TimeFormat.duration(res, h.anime.watchMillis) + " · " + TimeFormat.ago(res, h.anime.lastWatchedAt),
                        ) { AnimeNav.openAnime = h.anime.id }
                    }
                }
            }
        }
        val newEpisodes = visibleUpdates.orEmpty()
        if (newEpisodes.isNotEmpty()) {
            item(key = "updates") {
                Column {
                    SectionHeader(stringResource(R.string.anime_new_episodes), stringResource(R.string.home_see_all)) { AnimeNav.libraryPage = AnimeLibraryPage.UPDATES; onOpenLibrary() }
                    CoverRow(newEpisodes, key = { it.episode.id }) { u ->
                        CoverCard(
                            title = u.animeTitle,
                            cover = animeCoverRequest(context, library.source(u.animeSource), effectiveCover(u)),
                            subtitle = u.episode.name,
                            badge = if (u.episode.dateUpload > 0) TimeFormat.ago(res, u.episode.dateUpload) else null,
                            badgeAccent = true,
                        ) { AnimeNav.play(engine, u.episode.id) }
                    }
                }
            }
        }
        favorites.forEach { src ->
            item(key = "popular-${src.id}") {
                io.github.cascodombra.sumika.ui.home.PopularSection(
                    sourceId = src.id,
                    sourceName = src.name,
                    options = remember(src) {
                        io.github.cascodombra.sumika.ui.home.PopularSort.options(res.getString(R.string.home_sort_popular), res.getString(R.string.home_sort_latest), src.supportsLatest, io.github.cascodombra.sumika.ui.home.PopularSort.animeSortValues(src))
                    },
                    load = { io.github.cascodombra.sumika.ui.home.PopularSort.loadAnime(src, it) },
                    key = { it.url },
                    onSeeAll = null,
                ) { a -> CoverCard(title = a.title, cover = animeCoverRequest(context, src, resolveEffectiveCover(customCovers[src.id to a.url], a.thumbnail_url))) { scope.launch { AnimeNav.openAnime = library.open(src, a) } } }
            }
        }
        if (becauseOf != null && because.isNotEmpty()) {
            item(key = "because") { io.github.cascodombra.sumika.ui.home.AniListRow(stringResource(R.string.home_because_watched, becauseOf), because) { search(it.title) } }
        }
        if (recs.isNotEmpty()) {
            item(key = "recs") {
                Column {
                    SectionHeader(stringResource(R.string.home_recommended))
                    CoverRow(recs, key = { it.anilistId }) { r ->
                        CoverCard(title = r.title, cover = r.cover, subtitle = stringResource(R.string.home_rec_tap)) {
                            AnimeNav.pendingSearch = r.title
                            onOpenExplore()
                        }
                    }
                }
            }
        }
        val trendingNew = discovery.trending
        if (trendingNew.isNotEmpty()) {
            item(key = "trending") { io.github.cascodombra.sumika.ui.home.AniListRow(stringResource(R.string.home_trending_anime), trendingNew) { search(it.title) } }
        }
        if (left.isNotEmpty()) {
            item(key = "unfinished") {
                Column {
                    SectionHeader(stringResource(R.string.home_unfinished))
                    CoverRow(left, key = { it.anime.id }) { r ->
                        CoverCard(
                            title = r.anime.title,
                            cover = animeCoverRequest(context, library.source(r.anime.source), effectiveCover(r.anime)),
                            subtitle = res.getString(R.string.home_unfinished_sub, r.unseen, TimeFormat.ago(res, r.anime.lastWatchedAt)),
                        ) { AnimeNav.openAnime = r.anime.id }
                    }
                }
            }
        }
        if (pick.isNotEmpty()) {
            item(key = "pick") {
                Column {
                    SectionHeader(stringResource(R.string.home_from_library))
                    CoverRow(pick, key = { it.anime.id }) { r ->
                        CoverCard(title = r.anime.title, cover = animeCoverRequest(context, library.source(r.anime.source), effectiveCover(r.anime))) { AnimeNav.openAnime = r.anime.id }
                    }
                }
            }
        }
        if (visibleHistory?.isEmpty() == true && visibleUpdates?.isEmpty() == true && visibleRows?.isEmpty() == true) {
            item {
                EmptyState(stringResource(R.string.anime_home_empty_title), stringResource(R.string.anime_home_empty_body), icon = Icons.Outlined.Movie)
            }
        }
        // Only once the page has its content: drawn alone first, it flashed as a different screen.
        if (favorites.isEmpty() && extensions.isNotEmpty() && visibleHistory != null && visibleRows != null) {
            item(key = "popular-hint") {
                HintCard(stringResource(R.string.home_favorite_hint_title), stringResource(R.string.anime_favorite_hint_body))
            }
        }
    }
}

@Composable
private fun continueLine(h: AnimeHistoryRow): String {
    val name = h.episodeName ?: return stringResource(R.string.home_continue_open)
    val pos = h.episodePosition ?: 0
    val dur = h.episodeDuration ?: 0
    return when {
        h.episodeSeen != true && dur > 0 && pos > 0 ->
            "$name · " + stringResource(R.string.anime_position, TimeFormat.clock(pos), TimeFormat.clock(dur))
        h.episodeSeen == true -> stringResource(R.string.anime_seen) + ": $name"
        else -> stringResource(R.string.anime_start, name)
    }
}

/** Anime Explore: the catalogue browser fed by anime extensions. */
@Composable
fun AnimeExplore(onOpenExtensions: () -> Unit) {
    val library = engine().library
    val scope = rememberCoroutineScope()
    val search = AnimeNav.pendingSearch
    AnimeExploreScreen(
        onOpenExtensions = onOpenExtensions,
        onOpenAnime = { source, anime -> scope.launch { AnimeNav.openAnime = library.open(source, anime) } },
        pending = AnimeNav.pendingTag?.let { ExploreRequest.Tag(it.first, it.second) } ?: search?.let { ExploreRequest.Search(it) },
        onPendingConsumed = { AnimeNav.pendingSearch = null; AnimeNav.pendingTag = null },
    )
}

private enum class AnimeFilter(val label: Int) {
    ALL(R.string.library_filter_all), WATCHING(R.string.anime_filter_watching),
    UNWATCHED(R.string.anime_filter_unwatched), COMPLETED(R.string.library_filter_completed),
}

private enum class AnimeSort(val label: Int) {
    LAST_WATCHED(R.string.anime_sort_last_watched), TITLE(R.string.library_sort_title), UNWATCHED(R.string.anime_sort_unwatched),
    LATEST(R.string.anime_sort_latest), ADDED(R.string.library_sort_added),
}

/** Filters and sorts the anime library exactly as the manga Library does. */
private fun arrangeAnime(
    rows: List<io.github.cascodombra.sumika.data.AnimeLibraryRow>,
    filter: AnimeFilter,
    sort: AnimeSort,
    ascending: Boolean,
    category: Long?,
    links: Map<Long, Set<Long>>,
    query: String,
): List<io.github.cascodombra.sumika.data.AnimeLibraryRow> {
    val q = query.trim()
    val filtered = rows.filter { r ->
        (q.isEmpty() || r.anime.title.contains(q, ignoreCase = true)) &&
            (category == null || category in links[r.anime.id].orEmpty()) && when (filter) {
            AnimeFilter.ALL -> true
            AnimeFilter.WATCHING -> r.anime.lastWatchedAt > 0 && r.unseen > 0
            AnimeFilter.UNWATCHED -> r.unseen > 0
            AnimeFilter.COMPLETED -> r.anime.status == 2 || r.anime.status == 4
        }
    }
    val cmp: Comparator<io.github.cascodombra.sumika.data.AnimeLibraryRow> = when (sort) {
        AnimeSort.TITLE -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.anime.title }
        AnimeSort.LAST_WATCHED -> compareBy { it.anime.lastWatchedAt }
        AnimeSort.UNWATCHED -> compareBy { it.unseen }
        AnimeSort.LATEST -> compareBy { it.latestUpload ?: 0L }
        AnimeSort.ADDED -> compareBy { it.anime.dateAdded }
    }
    return filtered.sortedWith(if (ascending) cmp else cmp.reversed())
}

/** Anime library: the same layout and controls as the manga Library (shared components in ui/library). */
@Composable
fun AnimeLibrary() {
    when (AnimeNav.libraryPage) {
        AnimeLibraryPage.UPDATES -> { AnimeUpdatesPage(); return }
        AnimeLibraryPage.HISTORY -> { AnimeHistoryPage(); return }
        AnimeLibraryPage.DOWNLOADS -> { AnimeDownloadsPage(); return }
        AnimeLibraryPage.CATEGORIES -> { AnimeCategoriesPage(); return }
        null -> Unit
    }
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    val rows by remember { library.library() }.collectAsStateWithLifecycle(null)
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(emptyList())
    val linkList by remember { library.categoryLinks() }.collectAsStateWithLifecycle(emptyList())
    val progress by engine.updater.progress.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf(AnimeFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(runCatching { AnimeSort.valueOf(AppPrefs.animeLibrarySort(context)) }.getOrDefault(AnimeSort.LAST_WATCHED)) }
    var ascending by rememberSaveable { mutableStateOf(AppPrefs.animeLibrarySortAsc(context)) }
    var category by rememberSaveable { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var newCategory by remember { mutableStateOf(false) }
    var categoriesFor by remember { mutableStateOf<Long?>(null) }
    var bulkMigrating by remember { mutableStateOf(false) }
    val links = remember(linkList) { categoryLinkMap(linkList, { it.animeId }, { it.categoryId }) }
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleCats = remember(categories, hiddenRevealed) { visibleCategories(categories, hiddenRevealed) { it.hidden } }
    val visibleRows = remember(rows, links, hiddenIds, hiddenRevealed) {
        rows?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { r -> r.anime.id } }
    }
    val activeCategory = category?.takeIf { id -> visibleCats.any { it.id == id } }
    LaunchedEffect(visibleCats, category) {
        if (category != null && visibleCats.none { it.id == category }) category = null
    }
    val shown = remember(visibleRows, filter, sort, ascending, activeCategory, links, query) {
        arrangeAnime(visibleRows.orEmpty(), filter, sort, ascending, activeCategory, links, query)
    }
    val showHiddenPromptTitle = stringResource(R.string.app_lock_prompt_hidden_title)

    val fresh = visibleRows.orEmpty().sumOf { it.fresh }
    val menuEntries = buildList {
        add(
            LibraryMenuEntry(Icons.Outlined.NewReleases, stringResource(R.string.library_updates), fresh) {
                if (!progress.running) scope.launch { engine.updater.run(AppPrefs.skipCompleted(context)) }
                AnimeNav.libraryPage = AnimeLibraryPage.UPDATES
            },
        )
        add(LibraryMenuEntry(Icons.Rounded.Download, stringResource(R.string.library_downloads)) { AnimeNav.libraryPage = AnimeLibraryPage.DOWNLOADS })
        add(LibraryMenuEntry(Icons.Outlined.Category, stringResource(R.string.library_categories)) { AnimeNav.libraryPage = AnimeLibraryPage.CATEGORIES })
        if (!visibleRows.isNullOrEmpty()) add(LibraryMenuEntry(Icons.Outlined.SwapHoriz, stringResource(R.string.bulk_menu)) { bulkMigrating = true })
        if (hiddenIds.isNotEmpty() || hiddenRevealed) {
            if (hiddenRevealed) {
                add(LibraryMenuEntry(Icons.Outlined.VisibilityOff, stringResource(R.string.library_hide_hidden)) {
                    AppLock.setHiddenRevealed(false)
                })
            } else {
                add(LibraryMenuEntry(Icons.Outlined.Visibility, stringResource(R.string.library_show_hidden)) {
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
    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBarInset.current + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            ScreenHeader(stringResource(R.string.tab_library), modifier = Modifier.bleed(16.dp)) {
                LibraryActions(
                    filters = AnimeFilter.entries.map { stringResource(it.label) },
                    filter = filter.ordinal,
                    onFilter = { filter = AnimeFilter.entries[it] },
                    sorts = AnimeSort.entries.map { stringResource(it.label) },
                    sort = sort.ordinal,
                    ascending = ascending,
                    onSort = { i ->
                        val s = AnimeSort.entries[i]
                        if (s == sort) ascending = !ascending else { sort = s; ascending = s == AnimeSort.TITLE }
                        AppPrefs.setAnimeLibrarySort(context, sort.name)
                        AppPrefs.setAnimeLibrarySortAsc(context, ascending)
                    },
                    onHistory = { AnimeNav.libraryPage = AnimeLibraryPage.HISTORY },
                    running = progress.running,
                    fresh = fresh,
                    menu = menuEntries,
                )
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            CategoryChips(visibleCats.map { it.id to it.name }, activeCategory, { category = it }, { newCategory = true }, Modifier.bleed(16.dp))
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                hint = stringResource(R.string.library_search_hint),
                onSearch = {},
                onClear = { query = "" },
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (visibleRows != null && shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    title = stringResource(R.string.library_empty_title),
                    body = stringResource(if (visibleRows.isEmpty()) R.string.anime_library_empty_body else R.string.library_empty_filtered),
                    icon = Icons.Outlined.Movie,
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
        items(shown.size, key = { shown[it].anime.id }) { i ->
            val row = shown[i]
            val source = library.source(row.anime.source)
            CoverCard(
                title = row.anime.title,
                cover = animeCoverRequest(context, source, effectiveCover(row.anime)),
                subtitle = source?.name,
                badge = when {
                    row.fresh > 0 -> stringResource(R.string.library_badge_new, row.fresh)
                    row.unseen > 0 -> row.unseen.toString()
                    else -> null
                },
                badgeAccent = row.fresh > 0,
                onLongClick = { categoriesFor = row.anime.id },
            ) { AnimeNav.openAnime = row.anime.id }
        }
    }
    if (bulkMigrating) AnimeBulkMigrate(visibleRows.orEmpty()) { bulkMigrating = false }
    if (newCategory) {
        NameDialog(stringResource(R.string.categories_add), "", onDismiss = { newCategory = false }) { name ->
            newCategory = false
            if (name.isNotBlank()) scope.launch { library.addCategory(name) }
        }
    }
    categoriesFor?.let { id -> AnimeCategoryDialog(id) { categoriesFor = null } }
}

/** Anime downloads: queue with progress/retry/cancel, downloaded episodes grouped by anime, and total size. */
private data class DownloadedEpisodeRow(
    val episodeId: Long,
    val episodeName: String,
    val number: Float,
    val bytes: Long,
)

private data class AnimeDownloadGroup(
    val animeId: Long,
    val animeTitle: String,
    val episodes: List<DownloadedEpisodeRow>,
    val totalBytes: Long,
)

@Composable
private fun AnimeDownloadsPage() {
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    val downloads = engine.downloads
    val queue by downloads.queue.collectAsStateWithLifecycle()
    val state by downloads.state.collectAsStateWithLifecycle()
    val doneMap = remember(state) {
        state.entries.mapNotNull { (id, s) -> if (s is EpisodeDownload.Done) id to s.bytes else null }.toMap()
    }
    val totalBytes = remember(doneMap) { doneMap.values.sum() }
    var wifiOnly by remember { mutableStateOf(io.github.cascodombra.sumika.anime.PlayerSettings.downloadWifiOnly(context)) }
    var labels by remember { mutableStateOf<Map<Long, Pair<String, String>>>(emptyMap()) }
    var groups by remember { mutableStateOf<List<AnimeDownloadGroup>>(emptyList()) }

    LaunchedEffect(queue) {
        val missing = queue.filter { it.episodeId !in labels }
        if (missing.isEmpty()) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            missing.associate { q ->
                val epName = library.episode(q.episodeId)?.name ?: "Episode #${q.episodeId}"
                val animeTitle = library.animeOnce(q.animeId)?.title ?: "Anime #${q.animeId}"
                q.episodeId to (animeTitle to epName)
            }
        }
        labels = labels + loaded
    }

    LaunchedEffect(doneMap.keys) {
        val grouped = withContext(Dispatchers.IO) {
            val byAnime = LinkedHashMap<Long, MutableList<DownloadedEpisodeRow>>()
            val titles = HashMap<Long, String>()
            doneMap.forEach { (episodeId, bytes) ->
                val meta = downloads.meta(episodeId) ?: return@forEach
                val ep = library.episode(episodeId)
                val animeId = meta.animeId
                if (animeId !in titles) {
                    titles[animeId] = library.animeOnce(animeId)?.title ?: "Anime #$animeId"
                }
                val list = byAnime.getOrPut(animeId) { ArrayList() }
                list += DownloadedEpisodeRow(
                    episodeId = episodeId,
                    episodeName = ep?.name ?: "Episode #$episodeId",
                    number = ep?.number ?: 0f,
                    bytes = bytes,
                )
            }
            byAnime.map { (animeId, eps) ->
                val sorted = eps.sortedWith(compareBy<DownloadedEpisodeRow> { it.number }.thenBy { it.episodeName })
                AnimeDownloadGroup(
                    animeId = animeId,
                    animeTitle = titles[animeId].orEmpty(),
                    episodes = sorted,
                    totalBytes = sorted.sumOf { it.bytes },
                )
            }.sortedBy { it.animeTitle.lowercase() }
        }
        groups = grouped
    }

    val hasErrors = queue.any { it.error != null }
    BackHandler { AnimeNav.libraryPage = null }
    io.github.cascodombra.sumika.ui.library.SubPage(
        title = stringResource(R.string.library_downloads),
        onBack = { AnimeNav.libraryPage = null },
        actions = {
            if (hasErrors) {
                TextButton(onClick = { downloads.retryAll() }) {
                    Text(stringResource(R.string.downloads_retry_all), color = SumikaColors.accent)
                }
            }
            if (queue.isNotEmpty()) {
                TextButton(onClick = { downloads.cancelAll() }) {
                    Text(stringResource(R.string.downloads_cancel_all), color = SumikaColors.accent)
                }
            }
        },
    ) {
        item {
            Text(
                pluralStringResource(
                    R.plurals.anime_downloads_summary,
                    doneMap.size,
                    doneMap.size,
                    android.text.format.Formatter.formatShortFileSize(context, totalBytes),
                ),
                color = SumikaColors.textSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (queue.isEmpty() && doneMap.isEmpty()) {
            item {
                EmptyState(
                    stringResource(R.string.downloads_empty_title),
                    stringResource(R.string.anime_downloads_empty_body),
                    icon = Icons.Rounded.Download,
                )
            }
        }
        if (queue.any { it.error == null }) {
            item(key = "network-banner") {
                io.github.cascodombra.sumika.ui.library.DownloadWaitingBanner(wifiOnly) {
                    wifiOnly = false
                    io.github.cascodombra.sumika.anime.PlayerSettings.setDownloadWifiOnly(context, false)
                    downloads.start()
                }
            }
        }
        items(queue, key = { "q-${it.episodeId}" }) { q ->
            val queued = state[q.episodeId] as? EpisodeDownload.Queued
            val progress = queued?.progress ?: 0
            val err = queued?.error ?: q.error
            val (animeTitle, episodeName) = labels[q.episodeId] ?: ("…" to "…")
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(animeTitle, color = SumikaColors.textPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (err != null) {
                        Text(
                            episodeName,
                            color = SumikaColors.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            err,
                            color = Color(0xFFFF8A95),
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            if (progress > 0) "$episodeName · $progress%" else episodeName,
                            color = SumikaColors.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (err == null) {
                        Spacer(Modifier.size(6.dp))
                        if (progress > 0) {
                            LinearProgressIndicator(
                                progress = { progress / 100f },
                                color = SumikaColors.accent,
                                trackColor = SumikaColors.outline,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(
                                color = SumikaColors.accent,
                                trackColor = SumikaColors.outline,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                if (err != null) {
                    IconButton(onClick = { downloads.retry(q.episodeId) }) {
                        Icon(Icons.Outlined.Refresh, stringResource(R.string.update_retry), tint = SumikaColors.accent)
                    }
                }
                IconButton(onClick = { downloads.cancel(q.episodeId) }) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.downloads_cancel), tint = SumikaColors.textSecondary)
                }
            }
        }
        if (groups.isNotEmpty()) {
            item {
                GroupTitle(stringResource(R.string.anime_downloads_completed), modifier = Modifier.padding(horizontal = 16.dp))
            }
            groups.forEach { group ->
                item(key = "g-${group.animeId}") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { AnimeNav.openAnime = group.animeId }
                            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(group.animeTitle, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                pluralStringResource(R.plurals.anime_episodes, group.episodes.size, group.episodes.size) +
                                    " · " + android.text.format.Formatter.formatShortFileSize(context, group.totalBytes),
                                color = SumikaColors.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        IconButton(onClick = { downloads.deleteAnime(group.animeId) }) {
                            Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.anime_downloads_delete_all), tint = SumikaColors.textSecondary)
                        }
                    }
                }
                items(group.episodes, key = { "d-${it.episodeId}" }) { ep ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 28.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(ep.episodeName, color = SumikaColors.textPrimary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                android.text.format.Formatter.formatShortFileSize(context, ep.bytes),
                                color = SumikaColors.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        IconButton(onClick = { downloads.delete(listOf(ep.episodeId)) }) {
                            Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.download_delete), tint = SumikaColors.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

/** Anime categories: create, rename, hide, and delete, like the manga Categories page. */
@Composable
private fun AnimeCategoriesPage() {
    val context = LocalContext.current
    val library = engine().library
    val scope = rememberCoroutineScope()
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(emptyList())
    val links by remember { library.categoryLinks() }.collectAsStateWithLifecycle(emptyList())
    val lockAvailable by AppLock.available.collectAsStateWithLifecycle()
    val authTitle = stringResource(R.string.app_lock_prompt_categories_title)
    var editing by remember { mutableStateOf<io.github.cascodombra.sumika.data.AnimeCategoryEntity?>(null) }
    var creating by remember { mutableStateOf(false) }
    var confirmHideId by remember { mutableStateOf<Long?>(null) }
    BackHandler { AnimeNav.libraryPage = null }
    io.github.cascodombra.sumika.ui.library.SubPage(
        title = stringResource(R.string.library_categories),
        onBack = { AnimeNav.libraryPage = null },
        actions = { IconButton(onClick = { creating = true }) { Icon(Icons.Outlined.Add, stringResource(R.string.categories_add), tint = SumikaColors.textPrimary) } },
    ) {
        if (!lockAvailable) {
            item(key = "no-lock-warning") { NoLockWarningBanner() }
        }
        if (categories.isEmpty()) {
            item { EmptyState(stringResource(R.string.categories_empty_title), stringResource(R.string.categories_empty_body), icon = Icons.Outlined.Category) }
        }
        items(categories.size, key = { categories[it].id }) { i ->
            val c = categories[i]
            val count = links.count { it.categoryId == c.id }
            CategoryManageRow(
                name = c.name,
                count = count,
                hidden = c.hidden,
                onEdit = { editing = c },
                onDelete = { scope.launch { library.deleteCategory(c.id) } },
                onToggleHidden = { next ->
                    if (AppLock.canAuthenticate(context)) {
                        val activity = context.findFragmentActivity() ?: return@CategoryManageRow
                        AppLock.authenticate(
                            activity = activity,
                            title = authTitle,
                            onSuccess = { scope.launch { library.setCategoryHidden(c.id, next) } },
                        )
                    } else if (next) {
                        confirmHideId = c.id
                    } else {
                        scope.launch { library.setCategoryHidden(c.id, false) }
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
                scope.launch { library.setCategoryHidden(id, true) }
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
            scope.launch { if (target == null) library.addCategory(name) else library.renameCategory(target.id, name) }
            creating = false
            editing = null
        }
    }
}

/** Picks the categories of one anime (long press in the Library, or its page). */
@Composable
internal fun AnimeCategoryDialog(animeId: Long, onDismiss: () -> Unit) {
    val library = engine().library
    val scope = rememberCoroutineScope()
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(emptyList())
    val chosen = remember { androidx.compose.runtime.mutableStateListOf<Long>() }
    LaunchedEffect(animeId) { chosen.clear(); chosen.addAll(library.categoriesOf(animeId)) }
    io.github.cascodombra.sumika.designsystem.components.GlassDialog(
        onDismissRequest = onDismiss,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.categories_pick), color = SumikaColors.textPrimary) },
        text = {
            Column {
                if (categories.isEmpty()) Text(stringResource(R.string.categories_empty_body), color = SumikaColors.textSecondary)
                categories.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().clickable { if (c.id in chosen) chosen.remove(c.id) else chosen.add(c.id) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = c.id in chosen,
                            onCheckedChange = { if (it) chosen.add(c.id) else chosen.remove(c.id) },
                            colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = SumikaColors.accent, checkmarkColor = SumikaColors.onAccent),
                        )
                        Text(c.name, color = SumikaColors.textPrimary)
                    }
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { scope.launch { library.setCategories(animeId, chosen.toList()); onDismiss() } }) {
                Text(stringResource(R.string.ok), color = SumikaColors.accent)
            }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) } },
    )
}

@Composable
private fun AnimeUpdatesPage() {
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    val res = context.resources
    val updates by remember { library.updates() }.collectAsStateWithLifecycle(null)
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(emptyList())
    val linkList by remember { library.categoryLinks() }.collectAsStateWithLifecycle(emptyList())
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val links = remember(linkList) { categoryLinkMap(linkList, { it.animeId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleUpdates = remember(updates, links, hiddenIds, hiddenRevealed) {
        updates?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { u -> u.episode.animeId } }
    }
    val progress by engine.updater.progress.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    BackHandler { AnimeNav.libraryPage = null }
    LazyColumn(contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        item {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { PageHeader(stringResource(R.string.library_updates), stringResource(R.string.back)) { AnimeNav.libraryPage = null } }
                if (progress.running) {
                    CircularProgressIndicator(color = SumikaColors.textPrimary, strokeWidth = 2.dp, modifier = Modifier.padding(12.dp).size(22.dp))
                } else {
                    IconButton(onClick = { scope.launch { engine.updater.run(AppPrefs.skipCompleted(context)) } }) {
                        Icon(Icons.Outlined.Sync, stringResource(R.string.anime_check_updates), tint = SumikaColors.textPrimary)
                    }
                }
            }
        }
        if (progress.running) item {
            Text(stringResource(R.string.updates_checking, progress.done, progress.total), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
        }
        val list = visibleUpdates.orEmpty()
        if (visibleUpdates != null && list.isEmpty()) item {
            EmptyState(stringResource(R.string.anime_updates_empty_title), stringResource(R.string.updates_empty_body))
        }
        items(list, key = { it.episode.id }) { u ->
            val found = stringResource(R.string.updates_found, TimeFormat.ago(res, u.episode.dateFetch))
            MediaListRow(
                cover = animeCoverRequest(context, library.source(u.animeSource), effectiveCover(u)),
                title = u.animeTitle,
                line1 = u.episode.name,
                line2 = if (u.episode.dateUpload > 0) {
                    stringResource(R.string.updates_released, TimeFormat.date(u.episode.dateUpload)) + " · " + found
                } else {
                    stringResource(R.string.updates_release_unknown) + " · " + found
                },
                onClick = { AnimeNav.play(engine, u.episode.id) },
                trailing = {
                    IconButton(onClick = { AnimeNav.openAnime = u.episode.animeId }) {
                        Icon(Icons.Outlined.Movie, stringResource(R.string.updates_open_series), tint = SumikaColors.textSecondary)
                    }
                },
            )
        }
    }
}

@Composable
private fun AnimeHistoryPage() {
    val context = LocalContext.current
    val library = engine().library
    val res = context.resources
    val history by remember { library.history() }.collectAsStateWithLifecycle(null)
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(emptyList())
    val linkList by remember { library.categoryLinks() }.collectAsStateWithLifecycle(emptyList())
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val links = remember(linkList) { categoryLinkMap(linkList, { it.animeId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleHistory = remember(history, links, hiddenIds, hiddenRevealed) {
        history?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { h -> h.anime.id } }
    }
    val scope = rememberCoroutineScope()
    var pendingClear by remember { mutableStateOf<Pair<Long, String>?>(null) }
    BackHandler { AnimeNav.libraryPage = null }
    LazyColumn(contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        item {
            Box(Modifier.padding(start = 16.dp, top = 16.dp)) {
                PageHeader(stringResource(R.string.library_history), stringResource(R.string.back)) { AnimeNav.libraryPage = null }
            }
        }
        if (AppPrefs.incognito(context)) item {
            Text(stringResource(R.string.history_incognito), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
        }
        val list = visibleHistory.orEmpty()
        if (visibleHistory != null && list.isEmpty()) item {
            EmptyState(stringResource(R.string.anime_history_empty_title), stringResource(R.string.anime_history_empty_body), icon = Icons.Outlined.History)
        }
        items(list, key = { it.anime.id }) { h ->
            MediaListRow(
                cover = animeCoverRequest(context, library.source(h.anime.source), effectiveCover(h.anime)),
                title = h.anime.title,
                line1 = continueLine(h),
                line2 = res.getString(R.string.anime_watch_time, TimeFormat.duration(res, h.anime.watchMillis), TimeFormat.ago(res, h.anime.lastWatchedAt)),
                onClick = { AnimeNav.openAnime = h.anime.id },
                trailing = {
                    TextButton(onClick = { pendingClear = h.anime.id to h.anime.title }) {
                        Text(stringResource(R.string.history_remove), color = SumikaColors.textSecondary, fontSize = 12.sp)
                    }
                },
            )
        }
    }
    pendingClear?.let { (animeId, title) ->
        io.github.cascodombra.sumika.ui.common.ClearHistoryDialog(
            seriesTitle = title,
            isAnime = true,
            onDismiss = { pendingClear = null },
            onConfirm = { markUnwatched ->
                pendingClear = null
                scope.launch { library.clearHistory(animeId, markUnwatched) }
            },
        )
    }
}

/** The anime series page, drawn where the manga series page goes (the tab bar stays on top). */
@Composable
fun AnimeDetailOverlay(onGlobalSearch: (String) -> Unit = {}, onTag: (Long, String) -> Unit = { _, _ -> }) {
    val id = AnimeNav.openAnime ?: return
    BackHandler(enabled = AnimeNav.playEpisode == null) { AnimeNav.openAnime = null }
    AnimeDetail(id, onGlobalSearch, onTag)
}

/** The full-screen player, over everything else. */
@Composable
fun AnimeOverlays() {
    val episode = AnimeNav.playEpisode ?: return
    io.github.cascodombra.sumika.designsystem.theme.SumikaDarkTheme { AnimePlayerScreen(episodeId = episode, onBack = { AnimeNav.playEpisode = null }) }
}

private const val REFRESH_AFTER_MS = 6 * 3600 * 1000L
private const val SCORES_AFTER_MS = 7 * 24 * 3600 * 1000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnimeDetail(animeId: Long, onGlobalSearch: (String) -> Unit, onTag: (Long, String) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val animeEngine = engine()
    val library = animeEngine.library
    val res = context.resources
    val scope = rememberCoroutineScope()
    val anime by remember(animeId) { library.anime(animeId) }.collectAsStateWithLifecycle(null)
    val episodes by remember(animeId) { library.episodes(animeId) }.collectAsStateWithLifecycle(emptyList())
    var refreshTick by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var newestFirst by rememberSaveable { mutableStateOf(true) }
    val missingSource = stringResource(R.string.manga_missing_source)

    LaunchedEffect(animeId, refreshTick) {
        val current = library.animeOnce(animeId) ?: return@LaunchedEffect
        val stale = System.currentTimeMillis() - current.lastRefresh > REFRESH_AFTER_MS
        if (refreshTick == 0 && current.initialized && !stale && library.episodesOnce(animeId).isNotEmpty()) return@LaunchedEffect
        refreshing = true
        error = null
        try {
            library.refresh(animeId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: MissingSourceException) {
            error = missingSource
        } catch (e: Throwable) {
            val root = generateSequence(e) { it.cause }.last()
            error = root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName
        } finally {
            refreshing = false
        }
    }

    val a = anime ?: return
    val source = library.source(a.source)
    var migrating by remember { mutableStateOf(false) }
    var editNote by remember { mutableStateOf(false) }
    var coverVersion by remember(animeId) { mutableIntStateOf(0) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    val pickCover = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                library.updateCustomCover(a.id, uri)
                    .onSuccess { coverVersion++ }
                    .onFailure { e ->
                        android.widget.Toast.makeText(
                            context,
                            res.getString(R.string.series_cover_error, e.message ?: e.javaClass.simpleName),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
            }
        }
    }
    if (editNote) {
        SeriesNoteDialog(
            initialNote = a.note,
            onDismiss = { editNote = false },
            onSave = { note ->
                editNote = false
                scope.launch { library.setNote(a.id, note) }
            },
            onDelete = {
                editNote = false
                scope.launch { library.setNote(a.id, null) }
            },
        )
    }
    if (confirmClearHistory) {
        io.github.cascodombra.sumika.ui.common.ClearHistoryDialog(
            seriesTitle = a.title,
            isAnime = true,
            onDismiss = { confirmClearHistory = false },
            onConfirm = { markUnwatched ->
                confirmClearHistory = false
                scope.launch { library.clearHistory(a.id, markUnwatched) }
            },
        )
    }
    if (migrating) {
        val extensions by engine().extensions.extensions.collectAsStateWithLifecycle()
        val device = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language
        val targets = remember(extensions) {
            val loaded = extensions.filterIsInstance<io.github.cascodombra.sumika.extension.Extension.Loaded>()
            val langs = io.github.cascodombra.sumika.ui.common.SourceLanguages.enabled(
                io.github.cascodombra.sumika.ui.common.SourceLanguages.saved(context, true), device,
                loaded.map { e -> e.animeSources.map { it.lang }.toSet() },
            )
            loaded.flatMap { it.animeSources }.filterIsInstance<eu.kanade.tachiyomi.animesource.AnimeCatalogueSource>()
                .filter { it.id != a.source && it.lang in langs }.sortedBy { it.name.lowercase() }
        }
        val customCovers by remember { library.customCovers() }.collectAsStateWithLifecycle(emptyMap())
        io.github.cascodombra.sumika.ui.common.MigrateScreen(
            title = a.title,
            fromSource = source?.name ?: stringResource(R.string.manga_missing_source_short),
            sources = targets,
            sourceId = { it.id },
            sourceName = { s -> if (targets.count { it.name == s.name } > 1) "${s.name} (${s.lang.uppercase()})" else s.name },
            search = { s, q -> kotlinx.coroutines.withContext(Dispatchers.IO) { s.getSearchAnime(1, q, s.safeFilters()).animes } },
            resultKey = { it.url },
            resultTitle = { it.title },
            card = { s, t, click -> AnimeCard(s, t, customCovers[s.id to t.url], click) },
            withCategories = false,
            migrate = { s, t, o -> library.migrate(a.id, s, t, o) },
            onDone = { newId -> migrating = false; AnimeNav.openAnime = newId },
            onDismiss = { migrating = false },
        )
    }

    val effective = remember(a.customCover, a.thumbnailUrl, coverVersion) { effectiveCover(a) }
    val coverStamp = remember(effective, coverVersion) { localCoverStamp(effective) }
    val customBackdrop = remember(a.customCover, coverVersion) { resolveEffectiveCover(a.customCover, null) }
    LaunchedEffect(effective, coverStamp, a.coverColorDone) {
        if (a.coverColorDone || effective.isNullOrBlank()) return@LaunchedEffect
        val color = runCatching {
            val request = animeCoverRequestBuilder(context, source, effective)
                .size(160).allowHardware(false).build()
            val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@runCatching null
            withContext(Dispatchers.Default) {
                val palette = Palette.from(result.image.toBitmap()).generate()
                val swatch = palette.vibrantSwatch ?: palette.lightVibrantSwatch ?: palette.darkVibrantSwatch
                    ?: palette.mutedSwatch ?: palette.dominantSwatch
                swatch?.rgb?.let { tuneCoverColor(it) }
            }
        }.getOrNull()
        library.setCoverColor(animeId, color?.toArgb())
    }
    LaunchedEffect(a.id, a.initialized) {
        if (!a.initialized) return@LaunchedEffect
        val cached = System.currentTimeMillis() - a.scoresAt < SCORES_AFTER_MS
        if (cached && (a.malScore != null || a.malId == null || a.anilistId == null)) return@LaunchedEffect
        runCatching {
            if (cached && a.malId != null && a.anilistId != null) {
                val mean = app.scores.missingMean(a.malId, "ANIME") ?: return@LaunchedEffect
                io.github.cascodombra.sumika.data.Scores(a.anilistId, a.malId, a.anilistScore, mean)
            } else app.scores.find(a.title, "ANIME")
        }.onSuccess { if (it != null) library.saveScores(a.id, it, SCORES_AFTER_MS, 3 * 3600 * 1000L) }
    }

    val target = a.coverColor?.takeIf { ThemeState.coverColors }?.let { Color(it) } ?: SumikaColors.accent
    val accent by animateColorAsState(target, label = "animeAccent")
    val onAccent = onColorFor(accent)
    val ordered = if (newestFirst) episodes else episodes.asReversed()
    val next = remember(episodes) { continueEpisode(episodes) }
    val downloads = engine().downloads
    val downloadState by downloads.state.collectAsStateWithLifecycle()
    // Multiple selection: a long press starts it, back or ✕ ends it.
    var selecting by remember(animeId) { mutableStateOf(false) }
    val selected = remember(animeId) { androidx.compose.runtime.mutableStateListOf<Long>() }
    fun endSelection() { selecting = false; selected.clear() }
    androidx.activity.compose.BackHandler(selecting) { endSelection() }

    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.fillMaxSize().background(SumikaColors.background),
        contentPadding = PaddingValues(bottom = LocalBarInset.current + if (selecting) 170.dp else 24.dp),
    ) {
        item {
            val cover = remember(effective, coverStamp) { effective?.let { animeCoverRequest(context, source, it) } }
            val backdrop = remember(customBackdrop, a.backgroundUrl, a.thumbnailUrl, coverStamp) {
                animeCoverRequest(context, source, customBackdrop ?: a.backgroundUrl ?: a.thumbnailUrl)
            }
            val status = io.github.cascodombra.sumika.ui.common.HeaderLine(
                io.github.cascodombra.sumika.ui.manga.statusIcon(a.status),
                listOfNotNull(animeStatusLabel(a.status), source?.name ?: stringResource(R.string.manga_missing_source_short)).joinToString(" · "),
            )
            val lines = buildList {
                add(status)
                if (a.watchMillis > 0) add(
                    io.github.cascodombra.sumika.ui.common.HeaderLine(
                        Icons.Outlined.Schedule,
                        stringResource(R.string.anime_watch_stats, TimeFormat.duration(res, a.watchMillis), TimeFormat.ago(res, a.lastWatchedAt)),
                    ),
                )
            }
            io.github.cascodombra.sumika.ui.common.DetailHeader(
                a.title, cover = cover,
                // Custom cover wins over source backdrop and thumbnail; otherwise wide still goes behind.
                backdrop = backdrop,
                lines = lines, onGlobalSearch = { onGlobalSearch(a.title) },
            ) {
                Row(Modifier.fillMaxWidth().padding(4.dp)) {
                    CircleButton(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back)) { AnimeNav.openAnime = null }
                    Spacer(Modifier.weight(1f))
                    if (refreshing) {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        }
                    } else {
                        CircleButton(Icons.Outlined.Refresh, stringResource(R.string.manga_refresh)) { refreshTick++ }
                    }
                    Spacer(Modifier.width(6.dp))
                    AnimeMenu(
                        hasCustomCover = !a.customCover.isNullOrBlank(),
                        webUrl = remember(a.url, source) {
                            (source as? eu.kanade.tachiyomi.animesource.online.AnimeHttpSource)?.let { s ->
                                runCatching { s.getAnimeUrl(eu.kanade.tachiyomi.animesource.model.SAnime.create().apply { url = a.url; title = a.title }) }.getOrNull()
                            }
                        },
                        title = a.title,
                        onEditNote = { editNote = true },
                        onChangeCover = {
                            pickCover.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                                ),
                            )
                        },
                        onResetCover = { scope.launch { library.resetCustomCover(a.id); coverVersion++ } },
                        onMigrate = { migrating = true },
                        onAllSeen = { scope.launch { library.setSeen(episodes.map { it.id }, true) } },
                        onAllUnseen = { scope.launch { library.setSeen(episodes.map { it.id }, false) } },
                        onClearHistory = { confirmClearHistory = true },
                    )
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                val by = listOfNotNull(a.author, a.artist?.takeIf { it != a.author }).joinToString(" · ")
                if (by.isNotBlank()) Text(by, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                io.github.cascodombra.sumika.ui.common.PublicScores("anime", a.anilistId, a.anilistScore, a.malId, a.malScore)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                Modifier.weight(1f, fill = false).clip(RoundedCornerShape(50))
                                    .border(1.dp, if (a.favorite) accent else SumikaColors.textSecondary, RoundedCornerShape(50))
                                    .clickable { scope.launch { library.setFavorite(a.id, !a.favorite) } }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (a.favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder, null,
                                    tint = if (a.favorite) accent else SumikaColors.textPrimary, modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(if (a.favorite) R.string.manga_in_library else R.string.manga_add_library),
                                    color = if (a.favorite) accent else SumikaColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                )
                            }
                            io.github.cascodombra.sumika.tracking.TrackingButton(a.id, "anime", a.title)
                        }
                        if (next != null) {
                            Spacer(Modifier.height(8.dp))
                            val label = if (next.lastWatchedAt > 0 && !next.seen) R.string.anime_continue else R.string.anime_start
                            Text(stringResource(label, next.name), color = SumikaColors.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Box(
                        Modifier.size(58.dp).clip(CircleShape)
                            .background(if (next != null) accent else SumikaColors.elevatedSurface)
                            .clickable(enabled = next != null) { next?.let { AnimeNav.play(animeEngine, it.id) } },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.PlayArrow, stringResource(R.string.anime_watch), tint = onAccent, modifier = Modifier.size(32.dp)) }
                }
            }
        }
        val description = a.description
        if (!description.isNullOrBlank()) item {
            var open by remember { mutableStateOf(false) }
            Text(
                description, color = SumikaColors.textPrimary.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 20.sp,
                maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (!a.note.isNullOrBlank()) item { SeriesNoteCard(a.note, accent, onClick = { editNote = true }) }
        if (a.genreList.isNotEmpty()) item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                a.genreList.forEach { g ->
                    Text(
                        g, color = SumikaColors.textPrimary, fontSize = 12.sp,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(SumikaColors.cardSurface)
                            .clickable { onTag(a.source, g) }.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.anime_episodes, episodes.size, episodes.size),
                    fontSize = 20.sp, fontWeight = FontWeight.Black, color = SumikaColors.textPrimary, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { downloads.enqueue(a.id, episodes.filter { !it.seen }.map { it.id }.asReversed()) }) {
                    Icon(Icons.Rounded.Download, stringResource(R.string.anime_download_unwatched), tint = SumikaColors.textSecondary)
                }
                TextButton(onClick = { newestFirst = !newestFirst }) {
                    Text(stringResource(if (newestFirst) R.string.manga_sort_newest else R.string.manga_sort_oldest), color = SumikaColors.textPrimary)
                }
            }
        }
        when {
            episodes.isEmpty() && refreshing -> item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent) }
            }
            episodes.isEmpty() && error != null -> item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    EmptyState(stringResource(R.string.source_error_title), error.orEmpty(), icon = Icons.Outlined.CloudOff)
                    TextButton(onClick = { refreshTick++ }) { Text(stringResource(R.string.update_retry), color = accent, fontWeight = FontWeight.Bold) }
                }
            }
            episodes.isEmpty() -> item { EmptyState(stringResource(R.string.anime_no_episodes_title), stringResource(R.string.anime_no_episodes_body)) }
            else -> {
                if (error != null) item {
                    Text(
                        stringResource(R.string.manga_refresh_failed, error.orEmpty()), color = SumikaColors.textSecondary, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                items(ordered, key = { it.id }) { ep ->
                    val dlState = when (val s = downloadState[ep.id]) {
                        is EpisodeDownload.Done -> ItemDownload.Done
                        is EpisodeDownload.Queued -> ItemDownload.Queued(
                            done = if (s.progress > 0) s.progress else 0,
                            total = if (s.progress > 0) 100 else 0,
                            error = s.error,
                        )
                        null -> ItemDownload.None
                    }
                    EpisodeRow(
                        ep, accent, onAccent, current = ep.id == next?.id,
                        selecting = selecting, selected = ep.id in selected,
                        onClick = {
                            if (!selecting) AnimeNav.play(animeEngine, ep.id)
                            else if (ep.id in selected) selected.remove(ep.id) else selected.add(ep.id)
                        },
                        onLongClick = {
                            if (!selecting) { selecting = true; selected.clear() }
                            if (ep.id !in selected) selected.add(ep.id)
                        },
                        download = dlState,
                        menu = buildList {
                            if (ep.seen) add(ListAction(Icons.Outlined.RemoveDone, res.getString(R.string.anime_mark_unseen)) { scope.launch { library.setSeen(listOf(ep.id), false) } })
                            else add(ListAction(Icons.Outlined.Done, res.getString(R.string.anime_mark_seen)) { scope.launch { library.setSeen(listOf(ep.id), true) } })
                            // Episodes come newest first: the ones after this are the earlier ones.
                            val earlier = episodes.dropWhile { it.id != ep.id }.drop(1)
                            if (earlier.isNotEmpty()) add(ListAction(Icons.Outlined.DoneAll, res.getString(R.string.anime_mark_previous_seen)) { scope.launch { library.setSeen(earlier.map { it.id }, true) } })
                            when (dlState) {
                                ItemDownload.Done -> add(ListAction(Icons.Outlined.Delete, res.getString(R.string.download_delete)) { downloads.delete(listOf(ep.id)) })
                                is ItemDownload.Queued -> {
                                    if (dlState.error != null) add(ListAction(Icons.Outlined.Refresh, res.getString(R.string.update_retry)) { downloads.retry(ep.id) })
                                    add(ListAction(Icons.Outlined.Close, res.getString(R.string.download_cancel)) { downloads.cancel(ep.id) })
                                }
                                ItemDownload.None -> add(ListAction(Icons.Rounded.Download, res.getString(R.string.manga_download)) { downloads.enqueue(a.id, listOf(ep.id)) })
                            }
                        },
                    )
                }
            }
        }
    }
    io.github.cascodombra.sumika.ui.common.SelectionBar(
        visible = selecting,
        count = selected.size,
        allSelected = episodes.isNotEmpty() && selected.size == episodes.size,
        accent = accent,
        onToggleAll = { if (selected.size == episodes.size) selected.clear() else { selected.clear(); selected.addAll(episodes.map { it.id }) } },
        onClose = { endSelection() },
        actions = listOf(
            ListAction(Icons.Rounded.Download, stringResource(R.string.manga_download)) {
                val ids = episodes.filter { it.id in selected && downloadState[it.id] == null }.map { it.id }.asReversed()
                downloads.enqueue(a.id, ids)
                endSelection()
            },
            ListAction(Icons.Outlined.DoneAll, stringResource(R.string.selection_watched)) { val ids = selected.toList(); scope.launch { library.setSeen(ids, true) }; endSelection() },
            ListAction(Icons.Outlined.RemoveDone, stringResource(R.string.selection_unwatched)) { val ids = selected.toList(); scope.launch { library.setSeen(ids, false) }; endSelection() },
        ),
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBarInset.current + 8.dp),
    )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(
    ep: EpisodeEntity, accent: Color, onAccent: Color, current: Boolean,
    selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit,
    download: ItemDownload, menu: List<ListAction>,
) {
    val res = LocalContext.current.resources
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val started = !ep.seen && ep.positionMs > 0 && ep.durationMs > 0
    val bg by animateColorAsState(if (selected) accent.copy(alpha = 0.14f) else Color.Transparent, label = "selected")
    Row(
        Modifier.fillMaxWidth().background(bg)
            .combinedClickable(onClick = onClick, onLongClick = {
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                onLongClick()
            })
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        io.github.cascodombra.sumika.ui.common.SelectTick(selecting, selected, accent, onAccent)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    ep.name, color = if (ep.seen) SumikaColors.textSecondary else SumikaColors.textPrimary, fontSize = 15.sp,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            val filler = stringResource(R.string.anime_filler)
            val position = if (started) stringResource(R.string.anime_position, TimeFormat.clock(ep.positionMs), TimeFormat.clock(ep.durationMs)) else null
            val parts = buildList {
                if (ep.filler) add(filler)
                if (ep.dateUpload > 0) add(TimeFormat.date(ep.dateUpload))
                ep.scanlator?.let { add(it) }
                position?.let { add(it) }
                if (ep.watchMillis > 0) add(TimeFormat.duration(res, ep.watchMillis) + " · " + TimeFormat.ago(res, ep.lastWatchedAt))
            }
            if (parts.isNotEmpty()) Text(parts.joinToString(" · "), color = SumikaColors.textSecondary, fontSize = 12.sp, maxLines = 2)
            if (started) {
                Spacer(Modifier.height(4.dp))
                val fraction = (ep.positionMs.toDouble() / ep.durationMs.toDouble()).toFloat().coerceIn(0f, 1f)
                Box(
                    Modifier
                        .width(96.dp)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(SumikaColors.cardSurface),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(accent),
                    )
                }
            }
        }
        if (ep.seen) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Outlined.CheckCircle, stringResource(R.string.anime_mark_seen), tint = accent, modifier = Modifier.size(18.dp))
        }
        if (download != ItemDownload.None) {
            Spacer(Modifier.width(8.dp))
            DownloadState(download, accent, doneDescription = stringResource(R.string.anime_downloaded))
        }
        // While selecting, the row menu steps aside: the bar below acts on the selection.
        androidx.compose.animation.AnimatedVisibility(!selecting, enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
            io.github.cascodombra.sumika.ui.common.RowMenu(menu)
        }
        if (selecting) Spacer(Modifier.width(12.dp))
    }
}

/** Episode to continue: the last one started if not finished, else the first unwatched after it. */
internal fun continueEpisode(episodes: List<EpisodeEntity>): EpisodeEntity? {
    if (episodes.isEmpty()) return null
    val watching = episodes.asReversed()
    val last = watching.filter { it.lastWatchedAt > 0 }.maxByOrNull { it.lastWatchedAt }
    if (last != null) {
        if (!last.seen) return last
        val i = watching.indexOf(last)
        return watching.drop(i + 1).firstOrNull { !it.seen } ?: last
    }
    return watching.firstOrNull { !it.seen } ?: watching.first()
}

@Composable
private fun CircleButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.45f))) {
        Icon(icon, label, tint = Color.White)
    }
}


/** The ⋮ menu of an anime page. */
@Composable
private fun AnimeMenu(
    hasCustomCover: Boolean,
    webUrl: String?,
    title: String,
    onEditNote: () -> Unit,
    onChangeCover: () -> Unit,
    onResetCover: () -> Unit,
    onMigrate: () -> Unit,
    onAllSeen: () -> Unit,
    onAllUnseen: () -> Unit,
    onClearHistory: () -> Unit,
) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        CircleButton(Icons.Outlined.MoreVert, stringResource(R.string.more_options)) { open = true }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = io.github.cascodombra.sumika.designsystem.components.GlassMenu, shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = io.github.cascodombra.sumika.designsystem.components.GlassPopupBorder) {
            @Composable
            fun item(label: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) =
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(stringResource(label), color = SumikaColors.textPrimary) },
                    leadingIcon = { Icon(icon, null, tint = SumikaColors.textPrimary) },
                    onClick = { open = false; action() },
                )
            item(R.string.series_note_edit, Icons.Outlined.EditNote, onEditNote)
            item(R.string.series_cover_change, Icons.Outlined.Image, onChangeCover)
            if (hasCustomCover) item(R.string.series_cover_reset, Icons.Outlined.HideImage, onResetCover)
            item(R.string.migrate_title, Icons.Outlined.SwapHoriz, onMigrate)
            item(R.string.series_mark_all_seen, Icons.Outlined.DoneAll, onAllSeen)
            item(R.string.series_mark_all_unseen, Icons.Outlined.RemoveDone, onAllUnseen)
            item(R.string.series_clear_watch_history, Icons.Outlined.History, onClearHistory)
            if (webUrl != null) {
                item(R.string.series_open_web, Icons.Outlined.OpenInBrowser) {
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(webUrl))) }
                }
                item(R.string.series_share, Icons.Outlined.Share) {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_TEXT, "$title\n$webUrl")
                    context.startActivity(android.content.Intent.createChooser(send, null))
                }
            }
        }
    }
}

@Composable
private fun animeStatusLabel(status: Int): String? = when (status) {
    eu.kanade.tachiyomi.animesource.model.SAnime.ONGOING -> stringResource(R.string.status_ongoing)
    eu.kanade.tachiyomi.animesource.model.SAnime.COMPLETED, eu.kanade.tachiyomi.animesource.model.SAnime.PUBLISHING_FINISHED -> stringResource(R.string.status_completed)
    eu.kanade.tachiyomi.animesource.model.SAnime.LICENSED -> stringResource(R.string.status_licensed)
    eu.kanade.tachiyomi.animesource.model.SAnime.CANCELLED -> stringResource(R.string.status_cancelled)
    eu.kanade.tachiyomi.animesource.model.SAnime.ON_HIATUS -> stringResource(R.string.status_hiatus)
    else -> null
}

/** A glass menu of choices with a tick on the current one. */
@Composable
private fun LibraryMenu(open: Boolean, onDismiss: () -> Unit, labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    androidx.compose.material3.DropdownMenu(
        expanded = open, onDismissRequest = onDismiss,
        containerColor = io.github.cascodombra.sumika.designsystem.components.GlassMenu,
        shape = RoundedCornerShape(18.dp),
        border = io.github.cascodombra.sumika.designsystem.components.GlassPopupBorder,
    ) {
        labels.forEachIndexed { i, label ->
            androidx.compose.material3.DropdownMenuItem(
                text = { Text(label, color = if (i == selected) SumikaColors.accent else SumikaColors.textPrimary) },
                trailingIcon = { if (i == selected) Icon(Icons.Outlined.Done, null, tint = SumikaColors.accent) },
                onClick = { onPick(i); onDismiss() },
            )
        }
    }
}

/** Bulk migration for the anime library: targets are the anime catalogue sources in the languages shown in Explore. */
@Composable
private fun AnimeBulkMigrate(rows: List<io.github.cascodombra.sumika.data.AnimeLibraryRow>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    val extensions by engine.extensions.extensions.collectAsStateWithLifecycle()
    val device = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language
    val missing = stringResource(R.string.manga_missing_source_short)
    val targets = remember(extensions) {
        val loaded = extensions.filterIsInstance<io.github.cascodombra.sumika.extension.Extension.Loaded>()
        val langs = io.github.cascodombra.sumika.ui.common.SourceLanguages.enabled(
            io.github.cascodombra.sumika.ui.common.SourceLanguages.saved(context, true), device,
            loaded.map { e -> e.animeSources.map { it.lang }.toSet() },
        )
        loaded.flatMap { it.animeSources }.filterIsInstance<eu.kanade.tachiyomi.animesource.AnimeCatalogueSource>()
            .filter { it.lang in langs }.sortedBy { it.name.lowercase() }
    }
    val series = remember(rows) {
        rows.map { r ->
            val source = library.source(r.anime.source)
            io.github.cascodombra.sumika.ui.common.BulkSeries(r.anime.id, r.anime.title, r.anime.source, source?.name ?: missing, source != null)
        }
    }
    io.github.cascodombra.sumika.ui.common.BulkMigrateScreen(
        series = series,
        sources = targets,
        sourceId = { it.id },
        sourceName = { s -> if (targets.count { it.name == s.name } > 1) "${s.name} (${s.lang.uppercase()})" else s.name },
        search = { s, q -> kotlinx.coroutines.withContext(Dispatchers.IO) { s.getSearchAnime(1, q, s.safeFilters()).animes } },
        resultTitle = { it.title },
        chapterCount = { s, t ->
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                val episodes = s.getAnimeEpisodeUpdate(t, emptyList(), fetchDetails = false, fetchEpisodes = true).episodes
                io.github.cascodombra.sumika.data.distinctChapterCount(
                    episodes.map { e -> e.episode_number.takeIf { it >= 0 } ?: io.github.cascodombra.sumika.data.guessNumber(e.name) },
                )
            }
        },
        anime = true,
        withCategories = false,
        migrate = { id, s, t, o -> library.migrate(id, s, t, o) },
        onDismiss = onDismiss,
    )
}