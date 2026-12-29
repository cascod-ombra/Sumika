package io.github.cascodombra.sumika.ui.anime

import eu.kanade.tachiyomi.network.SiteCheck
import io.github.cascodombra.sumika.data.info
import io.github.cascodombra.sumika.ui.site.SiteCheckCard
import io.github.cascodombra.sumika.ui.site.SiteLink
import io.github.cascodombra.sumika.ui.site.SourceProblem
import io.github.cascodombra.sumika.ui.site.rememberSiteCheck
import io.github.cascodombra.sumika.ui.common.steadyStatusBarHeight
import io.github.cascodombra.sumika.ui.common.Refreshable
import io.github.cascodombra.sumika.image.CoverColorEffect
import io.github.cascodombra.sumika.ui.common.TagChips
import io.github.cascodombra.sumika.ui.home.HomePrefs
import io.github.cascodombra.sumika.ui.home.HomeRow
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import dev.chrisbanes.haze.rememberHazeState
import dev.chrisbanes.haze.hazeSource
import io.github.cascodombra.sumika.designsystem.components.GlassIconButton
import io.github.cascodombra.sumika.designsystem.components.GlassDropdownMenu
import io.github.cascodombra.sumika.ui.library.LibraryActions
import io.github.cascodombra.sumika.ui.library.LibrarySearchField
import io.github.cascodombra.sumika.ui.library.categoryCounts
import io.github.cascodombra.sumika.ui.library.rememberLibrarySearch
import io.github.cascodombra.sumika.ui.library.seriesProgress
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
import io.github.cascodombra.sumika.ui.common.CoveredSeries
import io.github.cascodombra.sumika.ui.common.DownloadState
import io.github.cascodombra.sumika.ui.common.SeriesCover
import io.github.cascodombra.sumika.ui.common.rememberSeriesCover
import io.github.cascodombra.sumika.ui.common.ItemDownload
import io.github.cascodombra.sumika.ui.common.ListAction
import io.github.cascodombra.sumika.anime.download.EpisodeDownload
import io.github.cascodombra.sumika.designsystem.components.GroupTitle
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.combinedClickable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import io.github.cascodombra.sumika.data.Incognito
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.ui.common.DownloadControls
import io.github.cascodombra.sumika.ui.common.DownloadPauseButton
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.data.AnimeHistoryRow
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.data.MissingSourceException
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.ScreenHeader
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.designsystem.theme.onColorFor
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
enum class AnimeLibraryPage { UPDATES, SOON, HISTORY, DOWNLOADS, CATEGORIES }

/** Navigation state of the anime side. Reset whenever the mode or the tab changes. */
object AnimeNav {
    var openAnime by mutableStateOf<Long?>(null)
    var playEpisode by mutableStateOf<Long?>(null)
    var libraryPage by mutableStateOf<AnimeLibraryPage?>(null)
    /** A title tapped in Home recommendations: Explore searches it across anime sources. */
    var pendingSearch by mutableStateOf<String?>(null)
    /** The magnifier of Home: Explore opens ready to type. */
    var pendingTyping by mutableStateOf(false)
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
        pendingTyping = false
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
fun AnimeHome(header: @Composable () -> Unit, onOpenExplore: () -> Unit) {
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    val res = context.resources
    val shownRows = HomePrefs.rememberRows(anime = true).filter { it.on }.map { it.row }
    val history by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.history", library) { library.history() }
    val updatesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.updates", library) { library.updates() }
    val rowsState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.library", library) { library.library() }
    val categoriesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.categories", library) { library.categories() }
    val linkListState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.links", library) { library.categoryLinks() }
    val rows = rowsState.orEmpty()
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    // Also a sleeping page follows it: one that found out only when opened again would show for a moment what was just hidden.
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsState()
    // Nothing from the library is drawn before the hidden categories are known: otherwise a hidden series could show for a moment.
    val privacyReady = hiddenRevealed || (categoriesState != null && linkListState != null)
    val links = remember(linkList) { categoryLinkMap(linkList, { it.animeId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleHistory = remember(history, links, hiddenIds, hiddenRevealed, privacyReady) {
        history?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { h -> h.anime.id }.take(30) }
    }
    val visibleUpdates = remember(updatesState, links, hiddenIds, hiddenRevealed, privacyReady) {
        updatesState?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { u -> u.episode.animeId } }
    }
    val newEpisodes = remember(visibleUpdates) { io.github.cascodombra.sumika.ui.home.newBySeries(visibleUpdates.orEmpty(), { it.episode.animeId }, { it.episode.seen }).take(20) }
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
                titles = { it.info().names },
            )
        }
    }
    val customCovers by remember { library.customCovers() }.collectAsStateWithLifecycle(emptyMap())
    val extensions by engine.extensions.extensions.collectAsStateWithLifecycle()
    val favorites = remember(extensions, AppPrefs.favoriteChanges) { AppPrefs.favoriteSources(context, true).mapNotNull { library.source(it) as? AnimeCatalogueSource } }
    val scope = rememberCoroutineScope()
    val discovery = io.github.cascodombra.sumika.ui.home.rememberSuggestions("ANIME", hiddenKeys, shownRows)
    val becauseOf = discovery.source
    val because = discovery.because
    val recs = discovery.recommended
    val now = remember { System.currentTimeMillis() }
    val left = remember(visibleRows) { io.github.cascodombra.sumika.ui.home.unfinished(visibleRows.orEmpty(), now, lastAt = { it.anime.lastWatchedAt }, left = { it.unseen }, total = { it.total }) }
    val pick = remember(visibleRows) { io.github.cascodombra.sumika.ui.home.dailyPick(visibleRows.orEmpty()) }
    val search: (String) -> Unit = { AnimeNav.pendingSearch = it; onOpenExplore() }
    val inLibrary = remember(visibleRows) { visibleRows?.map { it.anime } }
    val refresh = io.github.cascodombra.sumika.ui.home.HomeRefresh.anime
    val upcoming = rememberUpcoming(inLibrary, HomeRow.SOON in shownRows, refresh.tick) { block -> refresh.track { block() } }
    val soon = remember(upcoming) { soonForHome(upcoming).isNotEmpty() }

    val headerSpace = io.github.cascodombra.sumika.ui.home.HomeHeaderHeight
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    io.github.cascodombra.sumika.ui.common.UnderHeader(header, { scroll.firstVisibleItemIndex to scroll.firstVisibleItemScrollOffset }) {
    Refreshable(io.github.cascodombra.sumika.ui.home.HomeRefresh.anime.running, onRefresh = { io.github.cascodombra.sumika.ui.home.HomeRefresh.anime.ask() }, top = headerSpace) {
    LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        // The header stays above the list: this is the room it takes, so at rest nothing is under it.
        item { Spacer(Modifier.height(headerSpace)) }
        val list = visibleHistory.orEmpty()
        val cont = list.firstOrNull()
        for (row in shownRows) when (row) {
            HomeRow.CONTINUE -> {
                if (cont != null) {
                    item(key = "continue") {
                        val color = ThemeState.coverAccent(cont.anime.coverColor)
                        val source = library.source(cont.anime.source)
                        val cover = effectiveCover(cont.anime)
                        CoverColorEffect(cover, cont.anime.id, cont.anime.coverColorDone, { animeCoverRequestBuilder(it, source, cover) }) { library.setCoverColor(cont.anime.id, it) }
                        val episode = cont.episodeId.takeIf { cont.episodeSeen != true }
                        Column {
                            SectionHeader(stringResource(R.string.anime_continue_watching))
                            ContinueCard(
                                cover = animeCoverRequest(context, source, cover),
                                color = color,
                                title = cont.anime.title,
                                line1 = continueLine(cont),
                                line2 = res.getString(R.string.anime_watch_time, TimeFormat.duration(res, cont.anime.watchMillis), TimeFormat.ago(res, cont.anime.lastWatchedAt)),
                                progress = io.github.cascodombra.sumika.ui.home.continueProgress(cont.episodeSeen, cont.episodePosition ?: 0, cont.episodeDuration ?: 0),
                                icon = if (episode != null) SumikaIcons.Play else SumikaIcons.Player,
                                action = stringResource(if (episode != null) R.string.series_continue else R.string.home_open_series),
                            ) { if (episode != null) AnimeNav.play(engine, episode) else AnimeNav.openAnime = cont.anime.id }
                        }
                    }
                }
            }
            HomeRow.HISTORY -> {
                if (list.isNotEmpty()) {
                    item(key = "history") {
                        Column {
                            SectionHeader(stringResource(R.string.anime_recent), stringResource(R.string.home_see_all)) { AnimeNav.libraryPage = AnimeLibraryPage.HISTORY }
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
            }
            HomeRow.UPDATES -> {
                if (newEpisodes.isNotEmpty()) {
                    item(key = "updates") {
                        Column {
                            SectionHeader(stringResource(R.string.anime_new_episodes), stringResource(R.string.home_see_all)) { AnimeNav.libraryPage = AnimeLibraryPage.UPDATES }
                            CoverRow(newEpisodes, key = { it.newest.episode.animeId }) { (u, count) ->
                                val date = if (u.episode.dateUpload > 0) TimeFormat.ago(res, u.episode.dateUpload) else null
                                CoverCard(
                                    title = u.animeTitle,
                                    cover = animeCoverRequest(context, library.source(u.animeSource), effectiveCover(u)),
                                    subtitle = if (count > 1) date ?: u.episode.name else u.episode.name,
                                    badge = if (count > 1) stringResource(R.string.home_new_count, count) else date,
                                    badgeAccent = true,
                                ) { if (count > 1) AnimeNav.openAnime = u.episode.animeId else AnimeNav.play(engine, u.episode.id) }
                            }
                        }
                    }
                }
            }
            HomeRow.SOON -> {
                if (soon) item(key = "soon") { ComingSoonRow(upcoming, engine) }
            }
            HomeRow.POPULAR -> {
                favorites.forEach { src ->
                    item(key = "popular-${src.id}") {
                        io.github.cascodombra.sumika.ui.home.PopularSection(
                            io.github.cascodombra.sumika.ui.home.HomeRefresh.anime,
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
            }
            HomeRow.BECAUSE -> {
                if (becauseOf != null && because.isNotEmpty()) {
                    item(key = "because") { io.github.cascodombra.sumika.ui.home.AniListRow(stringResource(R.string.home_because_watched, becauseOf), because) { search(it.title) } }
                }
            }
            HomeRow.RECOMMENDED -> {
                if (recs.isNotEmpty()) {
                    item(key = "recs") {
                        Column {
                            SectionHeader(stringResource(R.string.home_recommended))
                            CoverRow(recs, key = { it.anilistId }) { r ->
                                CoverCard(title = r.title, cover = r.cover) {
                                    AnimeNav.pendingSearch = r.title
                                    onOpenExplore()
                                }
                            }
                        }
                    }
                }
            }
            HomeRow.TRENDING -> {
                val trendingNew = discovery.trending
                if (trendingNew.isNotEmpty()) {
                    item(key = "trending") { io.github.cascodombra.sumika.ui.home.AniListRow(stringResource(R.string.home_trending_anime), trendingNew) { search(it.title) } }
                }
            }
            HomeRow.UNFINISHED -> {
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
            }
            HomeRow.LIBRARY -> {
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
            }
        }
        val nothingYet = visibleHistory?.isEmpty() == true && visibleUpdates?.isEmpty() == true && visibleRows?.isEmpty() == true
        if (shownRows.isEmpty()) {
            item { EmptyState(stringResource(R.string.home_no_rows_title), stringResource(R.string.home_no_rows_body), icon = SumikaIcons.Home) }
        } else if (nothingYet) {
            item {
                EmptyState(stringResource(R.string.anime_home_empty_title), stringResource(R.string.anime_home_empty_body), icon = SumikaIcons.Player)
            }
        }
        // Only once the page has its content (alone it flashed as a different screen), and never under the empty-page message.
        if (!nothingYet && HomeRow.POPULAR in shownRows && favorites.isEmpty() && extensions.isNotEmpty() && visibleHistory != null && visibleRows != null && discovery.settled) {
            item(key = "popular-hint") {
                HintCard(stringResource(R.string.home_favorite_hint_title), stringResource(R.string.anime_favorite_hint_body))
            }
        }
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
        pending = AnimeNav.pendingTag?.let { ExploreRequest.Tag(it.first, it.second) } ?: search?.let { ExploreRequest.Search(it) }
            ?: if (AnimeNav.pendingTyping) ExploreRequest.Type else null,
        onPendingConsumed = { AnimeNav.pendingSearch = null; AnimeNav.pendingTag = null; AnimeNav.pendingTyping = false },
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
        (q.isEmpty() || r.anime.info().names.any { it.contains(q, ignoreCase = true) }) &&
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
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    // Started again with the incognito session, so the badges of one are never shown in the other.
    val rows by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.library", library) { library.library() }
    // Shared with Home. Until the hidden categories are known no series is drawn: a hidden one could show for a moment.
    val categoriesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.categories", library) { library.categories() }
    val linkListState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.links", library) { library.categoryLinks() }
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    val progress by engine.updater.progress.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf(AnimeFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(runCatching { AnimeSort.valueOf(AppPrefs.animeLibrarySort(context)) }.getOrDefault(AnimeSort.LAST_WATCHED)) }
    var ascending by rememberSaveable { mutableStateOf(AppPrefs.animeLibrarySortAsc(context)) }
    var category by rememberSaveable { mutableStateOf<Long?>(null) }
    val search = rememberLibrarySearch()
    val query = search.query
    var newCategory by remember { mutableStateOf(false) }
    var categoriesFor by remember { mutableStateOf<Long?>(null) }
    var bulkMigrating by remember { mutableStateOf(false) }
    val links = remember(linkList) { categoryLinkMap(linkList, { it.animeId }, { it.categoryId }) }
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleCats = remember(categories, hiddenRevealed) { visibleCategories(categories, hiddenRevealed) { it.hidden } }
    val visibleRows = remember(rows, links, hiddenIds, hiddenRevealed, categoriesState, linkListState) {
        rows?.takeIf { hiddenRevealed || (categoriesState != null && linkListState != null) }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { r -> r.anime.id } }
    }
    val activeCategory = category?.takeIf { id -> visibleCats.any { it.id == id } }
    LaunchedEffect(visibleCats, category) {
        if (categoriesState != null && category != null && visibleCats.none { it.id == category }) category = null
    }
    val shown = remember(visibleRows, filter, sort, ascending, activeCategory, links, query) {
        arrangeAnime(visibleRows.orEmpty(), filter, sort, ascending, activeCategory, links, query)
    }
    val counts = remember(visibleRows, links) { visibleRows?.let { list -> categoryCounts(list.map { it.anime.id }, links) } }
    val showHiddenPromptTitle = stringResource(R.string.app_lock_prompt_hidden_title)

    val fresh = visibleRows.orEmpty().sumOf { it.fresh }
    val menuEntries = buildList {
        add(
            LibraryMenuEntry(SumikaIcons.Updates, stringResource(R.string.library_updates), fresh) {
                if (!progress.running) scope.launch { engine.updater.run(AppPrefs.skipCompleted(context)) }
                AnimeNav.libraryPage = AnimeLibraryPage.UPDATES
            },
        )
        add(LibraryMenuEntry(SumikaIcons.Calendar, stringResource(R.string.soon_title)) { AnimeNav.libraryPage = AnimeLibraryPage.SOON })
        add(LibraryMenuEntry(SumikaIcons.Download, stringResource(R.string.library_downloads)) { AnimeNav.libraryPage = AnimeLibraryPage.DOWNLOADS })
        add(LibraryMenuEntry(SumikaIcons.Tag, stringResource(R.string.library_categories)) { AnimeNav.libraryPage = AnimeLibraryPage.CATEGORIES })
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
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    // The search button stays on screen: the field it opens is at the top of the list.
    LaunchedEffect(search.typing) { if (search.typing) grid.scrollToItem(0) }
    io.github.cascodombra.sumika.ui.common.UnderHeader(scroll = { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }, header = {
            ScreenHeader(stringResource(R.string.tab_library), modifier = Modifier.padding(end = 9.dp)) {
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
                    search = search.takeIf { !visibleRows.isNullOrEmpty() || it.open },
                )
            }
    }) {
    Refreshable(progress.running, onRefresh = { scope.launch { engine.updater.run(AppPrefs.skipCompleted(context)) } }, enabled = !visibleRows.isNullOrEmpty(), long = true, top = io.github.cascodombra.sumika.designsystem.components.ScreenHeaderSpace) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        state = grid,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBarInset.current + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Room for the header, which stays above the list.
        item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(io.github.cascodombra.sumika.designsystem.components.ScreenHeaderSpace)) }
        if (search.open) item(key = "search", span = { GridItemSpan(maxLineSpan) }) { LibrarySearchField(search) }
        // With a key, so opening the search above does not lose how far the chips were scrolled.
        item(key = "categories", span = { GridItemSpan(maxLineSpan) }) {
            if (categoriesState == null) Spacer(Modifier.height(40.dp)) else CategoryChips(visibleCats.map { it.id to it.name }, activeCategory, { category = it }, { newCategory = true }, Modifier.bleed(16.dp), counts)
        }
        if (visibleRows != null && shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    title = stringResource(R.string.library_empty_title),
                    body = stringResource(if (visibleRows.isEmpty()) R.string.anime_library_empty_body else R.string.library_empty_filtered),
                    icon = SumikaIcons.Player,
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
                progress = seriesProgress(row.total, row.unseen),
                onLongClick = { categoriesFor = row.anime.id },
            ) { AnimeNav.openAnime = row.anime.id }
        }
    }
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
    var wifiOnly by remember(AppPrefs.downloadChanges) { mutableStateOf(io.github.cascodombra.sumika.anime.PlayerSettings.downloadWifiOnly(context)) }
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    // Null until known: no series is drawn before, a hidden one could show for a moment.
    val hidden by remember { library.hiddenSeries() }.collectAsStateWithLifecycle(null)
    val secret = if (hiddenRevealed) emptySet() else hidden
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
                    Text(stringResource(R.string.downloads_cancel_all), color = SumikaColors.danger)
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
        if (queue.isNotEmpty()) {
            item {
                DownloadControls(
                    queue.any { it.canRun }, queue.any { it.paused },
                    pause = { downloads.pauseAll() }, resume = { downloads.resumeAll() },
                )
            }
        }
        if (queue.isEmpty() && doneMap.isEmpty()) {
            item {
                EmptyState(
                    stringResource(R.string.downloads_empty_title),
                    stringResource(R.string.anime_downloads_empty_body),
                    icon = SumikaIcons.Download,
                )
            }
        }
        queue.mapNotNull { q -> q.error?.let { SiteCheck.find(it) } }.distinctBy { it.host }.forEach { check ->
            item(key = "check-${check.host}") {
                SiteCheckCard(SiteCheck.message(check.host), onRetry = { downloads.retryAll() }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
        }
        if (queue.any { it.canRun }) {
            item(key = "network-banner") {
                io.github.cascodombra.sumika.ui.library.DownloadWaitingBanner(wifiOnly) {
                    wifiOnly = false
                    io.github.cascodombra.sumika.anime.PlayerSettings.setDownloadWifiOnly(context, false)
                    downloads.start()
                }
            }
        }
        items(if (secret == null) emptyList() else queue, key = { "q-${it.episodeId}" }) { q ->
            val queued = state[q.episodeId] as? EpisodeDownload.Queued
            val progress = queued?.progress ?: q.progress
            val err = queued?.error ?: q.error
            val unnamed = !hiddenRevealed && (q.discreet || q.animeId in secret.orEmpty())
            val (realTitle, realName) = labels[q.episodeId] ?: ("…" to "…")
            val animeTitle = if (unnamed) stringResource(R.string.auto_download_hidden) else realTitle
            val episodeName = realName.takeUnless { unnamed }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(animeTitle, color = SumikaColors.textPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (err != null) {
                        if (episodeName != null) Text(
                            episodeName,
                            color = SumikaColors.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            err,
                            color = SumikaColors.danger,
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            listOfNotNull(
                                episodeName, if (q.paused) stringResource(R.string.download_paused) else null,
                                if (progress > 0 || q.paused) "$progress%" else null,
                            ).joinToString(" · "),
                            color = SumikaColors.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (err == null) {
                        Spacer(Modifier.size(6.dp))
                        if (q.paused || progress > 0) {
                            LinearProgressIndicator(
                                progress = { progress / 100f },
                                color = if (q.paused) SumikaColors.textSecondary else SumikaColors.accent,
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
                        Icon(SumikaIcons.Refresh, stringResource(R.string.update_retry), tint = SumikaColors.accent)
                    }
                } else {
                    DownloadPauseButton(q.paused) {
                        if (q.paused) downloads.resume(q.episodeId) else downloads.pause(q.episodeId)
                    }
                }
                IconButton(onClick = { downloads.cancel(q.episodeId) }) {
                    Icon(SumikaIcons.Close, stringResource(R.string.downloads_cancel), tint = SumikaColors.textSecondary)
                }
            }
        }
        if (groups.isNotEmpty() && secret != null) {
            val (unnamed, shown) = groups.partition { it.animeId in secret }
            item {
                GroupTitle(stringResource(R.string.anime_downloads_completed), modifier = Modifier.padding(horizontal = 16.dp))
            }
            shown.forEach { group ->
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
                            Icon(SumikaIcons.Delete, stringResource(R.string.anime_downloads_delete_all), tint = SumikaColors.textSecondary)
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
                            Icon(SumikaIcons.Delete, stringResource(R.string.download_delete), tint = SumikaColors.textSecondary)
                        }
                    }
                }
            }
            if (unnamed.isNotEmpty()) item(key = "hidden") {
                val count = unnamed.sumOf { it.episodes.size }
                io.github.cascodombra.sumika.ui.library.HiddenDownloadsRow(
                    pluralStringResource(R.plurals.anime_episodes, count, count) +
                        " · " + android.text.format.Formatter.formatShortFileSize(context, unnamed.sumOf { it.totalBytes }),
                )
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
        actions = { IconButton(onClick = { creating = true }) { Icon(SumikaIcons.Add, stringResource(R.string.categories_add), tint = SumikaColors.textPrimary) } },
    ) {
        if (!lockAvailable) {
            item(key = "no-lock-warning") { NoLockWarningBanner() }
        }
        if (categories.isEmpty()) {
            item { EmptyState(stringResource(R.string.categories_empty_title), stringResource(R.string.categories_empty_body), icon = SumikaIcons.Tag) }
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
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(null)
    val chosen = remember { androidx.compose.runtime.mutableStateListOf<Long>() }
    LaunchedEffect(animeId) { chosen.clear(); chosen.addAll(library.categoriesOf(animeId)) }
    io.github.cascodombra.sumika.ui.library.CategoryPickDialog(
        categories = categories?.map { it.id to it.name },
        chosen = chosen,
        onCreate = { scope.launch { chosen.add(library.addCategory(it)) } },
        onSave = { scope.launch { library.setCategories(animeId, chosen.toList()); onDismiss() } },
        onDismiss = onDismiss,
    )
}

@Composable
private fun AnimeUpdatesPage() {
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    val res = context.resources
    val updates by remember { library.updates() }.collectAsStateWithLifecycle(null)
    // Shared with Home. Until the hidden categories are known no series is drawn: a hidden one could show for a moment.
    val categoriesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.categories", library) { library.categories() }
    val linkListState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.links", library) { library.categoryLinks() }
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val links = remember(linkList) { categoryLinkMap(linkList, { it.animeId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleUpdates = remember(updates, links, hiddenIds, hiddenRevealed, categoriesState, linkListState) {
        updates?.takeIf { hiddenRevealed || (categoriesState != null && linkListState != null) }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { u -> u.episode.animeId } }
    }
    val progress by engine.updater.progress.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    BackHandler { AnimeNav.libraryPage = null }
    io.github.cascodombra.sumika.ui.library.SubPage(
        title = stringResource(R.string.library_updates),
        onBack = { AnimeNav.libraryPage = null },
        actions = {
            if (progress.running) {
                CircularProgressIndicator(color = SumikaColors.textPrimary, strokeWidth = 2.dp, modifier = Modifier.padding(12.dp).size(22.dp))
            } else {
                IconButton(onClick = { scope.launch { engine.updater.run(AppPrefs.skipCompleted(context)) } }) {
                    Icon(SumikaIcons.Refresh, stringResource(R.string.anime_check_updates), tint = SumikaColors.textPrimary)
                }
            }
        },
        onRefresh = { scope.launch { engine.updater.run(AppPrefs.skipCompleted(context)) } },
        refreshing = progress.running,
    ) {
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
                        Icon(SumikaIcons.Info, stringResource(R.string.updates_open_series), tint = SumikaColors.textSecondary)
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
    // Shared with Home. Until the hidden categories are known no series is drawn: a hidden one could show for a moment.
    val categoriesState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.categories", library) { library.categories() }
    val linkListState by io.github.cascodombra.sumika.ui.home.rememberHomeFeed("anime.links", library) { library.categoryLinks() }
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val links = remember(linkList) { categoryLinkMap(linkList, { it.animeId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleHistory = remember(history, links, hiddenIds, hiddenRevealed, categoriesState, linkListState) {
        history?.takeIf { hiddenRevealed || (categoriesState != null && linkListState != null) }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { h -> h.anime.id } }
    }
    val scope = rememberCoroutineScope()
    var pendingClear by remember { mutableStateOf<Pair<Long, String>?>(null) }
    BackHandler { AnimeNav.libraryPage = null }
    io.github.cascodombra.sumika.ui.library.SubPage(stringResource(R.string.library_history), onBack = { AnimeNav.libraryPage = null }) {
        if (io.github.cascodombra.sumika.data.Incognito.on) item {
            Text(stringResource(R.string.history_incognito), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
        }
        val list = visibleHistory.orEmpty()
        if (visibleHistory != null && list.isEmpty()) item {
            EmptyState(stringResource(R.string.anime_history_empty_title), stringResource(R.string.anime_history_empty_body), icon = SumikaIcons.History)
        }
        items(list, key = { it.anime.id }) { h ->
            MediaListRow(
                cover = animeCoverRequest(context, library.source(h.anime.source), effectiveCover(h.anime)),
                title = h.anime.title,
                line1 = continueLine(h),
                line2 = res.getString(R.string.anime_watch_time, TimeFormat.duration(res, h.anime.watchMillis), TimeFormat.ago(res, h.anime.lastWatchedAt)),
                onClick = { AnimeNav.openAnime = h.anime.id },
                trailing = {
                    IconButton(onClick = { pendingClear = h.anime.id to h.anime.title }) {
                        Icon(SumikaIcons.Close, stringResource(R.string.history_remove), tint = SumikaColors.textSecondary)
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
fun AnimeDetailOverlay(id: Long, onGlobalSearch: (String) -> Unit = {}, onTag: (Long, String) -> Unit = { _, _ -> }) {
    BackHandler(enabled = AnimeNav.playEpisode == null && AnimeNav.openAnime != null) { AnimeNav.openAnime = null }
    AnimeDetail(id, onGlobalSearch, onTag)
}

/** The pages of the anime library: updates, history, downloads, categories. */
@Composable
fun AnimeLibrarySubPage(page: AnimeLibraryPage) = when (page) {
    AnimeLibraryPage.UPDATES -> AnimeUpdatesPage()
    AnimeLibraryPage.SOON -> ComingSoonPage(engine())
    AnimeLibraryPage.HISTORY -> AnimeHistoryPage()
    AnimeLibraryPage.DOWNLOADS -> AnimeDownloadsPage()
    AnimeLibraryPage.CATEGORIES -> AnimeCategoriesPage()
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
    val cover = rememberSeriesCover(animeId) { library.hiddenSeries() }
    val anime by remember(animeId) { library.anime(animeId) }.collectAsStateWithLifecycle(null)
    val episodes by remember(animeId) { library.episodes(animeId) }.collectAsStateWithLifecycle(emptyList())
    var refreshTick by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var newestFirst by rememberSaveable { mutableStateOf(true) }
    val missingSource = stringResource(R.string.manga_missing_source)
    val emptySource = stringResource(R.string.refresh_empty_list)

    LaunchedEffect(animeId, refreshTick) {
        val current = library.animeOnce(animeId) ?: return@LaunchedEffect
        val stale = System.currentTimeMillis() - current.lastRefresh > REFRESH_AFTER_MS
        if (refreshTick == 0 && current.initialized && !stale && library.episodesOnce(animeId).isNotEmpty()) return@LaunchedEffect
        refreshing = true
        error = null
        try {
            library.refresh(animeId)
            io.github.cascodombra.sumika.download.AutoDownload.anime(context, animeEngine, only = animeId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: MissingSourceException) {
            error = missingSource
        } catch (e: io.github.cascodombra.sumika.data.EmptySourceList) {
            error = emptySource
        } catch (e: Throwable) {
            val root = generateSequence(e) { it.cause }.last()
            error = root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName
        } finally {
            refreshing = false
        }
    }

    val a = anime ?: return Box(Modifier.fillMaxSize().background(SumikaColors.background))
    val source = library.source(a.source)
    var migrating by remember { mutableStateOf(false) }
    var editNote by remember { mutableStateOf(false) }
    var editInfo by rememberSaveable { mutableStateOf(false) }
    var coverVersion by remember(animeId) { mutableIntStateOf(0) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<io.github.cascodombra.sumika.download.SeriesFiles?>(null) }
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
    // After the launcher: the gallery puts the app in the background and its answer must still arrive.
    if (cover != SeriesCover.NONE) return CoveredSeries(cover) { AnimeNav.openAnime = null }
    if (editInfo) {
        io.github.cascodombra.sumika.ui.common.EditInfoDialog(a.info(), onDismiss = { editInfo = false }) { values, restored ->
            editInfo = false
            // Not tied to the page: leaving it at once must not lose what was just saved.
            app.appScope.launch { library.editInfo(a.id, values, restored) }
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
    removing?.let { files ->
        io.github.cascodombra.sumika.ui.common.RemoveFromLibraryDialog(files, isAnime = true, onDismiss = { removing = null }) { deleteFiles ->
            removing = null
            if (deleteFiles) animeEngine.downloads.deleteAnime(a.id)
            scope.launch { library.setFavorite(a.id, false) }
        }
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
            title = a.info().source.title,
            fromSource = source?.name ?: stringResource(R.string.manga_missing_source_short),
            sources = targets,
            sourceId = { it.id },
            sourceName = { s -> if (targets.count { it.name == s.name } > 1) "${s.name} (${s.lang.uppercase()})" else s.name },
            search = { s, q -> kotlinx.coroutines.withContext(Dispatchers.IO) { s.getSearchAnime(1, q, s.safeFilters()).animes } },
            resultKey = { it.url },
            resultTitle = { it.title },
            card = { s, t, click -> AnimeCard(s, t, customCovers[s.id to t.url], click) },
            migrate = { s, t, o -> library.migrate(a.id, s, t, o) },
            onDone = { newId -> migrating = false; AnimeNav.openAnime = newId },
            onDismiss = { migrating = false },
        )
    }

    val effective = remember(a.customCover, a.thumbnailUrl, coverVersion) { effectiveCover(a) }
    val coverStamp = remember(effective, coverVersion) { localCoverStamp(effective) }
    val customBackdrop = remember(a.customCover, coverVersion) { resolveEffectiveCover(a.customCover, null) }
    CoverColorEffect(effective, coverStamp, a.coverColorDone, { animeCoverRequestBuilder(it, source, effective) }) { library.setCoverColor(animeId, it) }
    LaunchedEffect(a.id, a.initialized, a.title) {
        if (!a.initialized) return@LaunchedEffect
        val cached = System.currentTimeMillis() - a.scoresAt < SCORES_AFTER_MS
        if (cached && (a.malScore != null || a.malId == null || a.anilistId == null)) return@LaunchedEffect
        runCatching {
            if (cached && a.malId != null && a.anilistId != null) {
                val mean = app.scores.missingMean(a.malId, "ANIME") ?: return@LaunchedEffect
                io.github.cascodombra.sumika.data.Scores(a.anilistId, a.malId, a.anilistScore, mean)
            } else a.info().names.firstNotNullOfOrNull { app.scores.find(it, "ANIME") }
        }.onSuccess { if (it != null) library.saveScores(a.id, it, SCORES_AFTER_MS, 3 * 3600 * 1000L) }
    }

    val target = ThemeState.coverAccent(a.coverColor)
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

    val site = remember(source) { SiteLink.of(source) }
    val webUrl = remember(a.url, source) {
        (source as? eu.kanade.tachiyomi.animesource.online.AnimeHttpSource)?.let { s ->
            runCatching { s.getAnimeUrl(eu.kanade.tachiyomi.animesource.model.SAnime.create().apply { url = a.url; title = a.info().source.title }) }.getOrNull()
        }
    }
    val listGlass = rememberHazeState()
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val openLabel = stringResource(if (next != null && next.lastWatchedAt > 0 && !next.seen) R.string.series_continue else R.string.series_start_watching)
    // Item 1 ends with the open button: once it has gone up, the same button floats at the bottom.
    val passed = io.github.cascodombra.sumika.ui.common.rememberPassed(list, 1, steadyStatusBarHeight())
    val floating = remember(animeId) { androidx.compose.animation.core.MutableTransitionState(false) }
    floating.targetState = passed && !selecting && next != null
    Box(Modifier.fillMaxSize()) {
    Refreshable(refreshing, onRefresh = { refreshTick++ }, enabled = !selecting, top = steadyStatusBarHeight()) {
    LazyColumn(
        Modifier.fillMaxSize().then(if (selecting || floating.currentState || floating.targetState) Modifier.hazeSource(listGlass) else Modifier).background(SumikaColors.background),
        state = list,
        contentPadding = PaddingValues(bottom = LocalBarInset.current + if (selecting) 170.dp else if (next != null) io.github.cascodombra.sumika.ui.common.FloatingOpenSpace else 24.dp),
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
                        SumikaIcons.Clock,
                        stringResource(R.string.anime_watch_stats, TimeFormat.duration(res, a.watchMillis), TimeFormat.ago(res, a.lastWatchedAt)),
                    ),
                )
            }
            io.github.cascodombra.sumika.ui.common.DetailHeader(
                a.title, cover = cover,
                // Custom cover wins over source backdrop and thumbnail; otherwise wide still goes behind.
                backdrop = backdrop,
                lines = lines, onGlobalSearch = { onGlobalSearch(a.info().source.title) },
            ) {
                GlassIconButton(SumikaIcons.Back, stringResource(R.string.back)) { AnimeNav.openAnime = null }
                Spacer(Modifier.weight(1f))
                if (refreshing) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = SumikaColors.textPrimary, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                    }
                } else {
                    GlassIconButton(SumikaIcons.Refresh, stringResource(R.string.manga_refresh)) { refreshTick++ }
                }
                Spacer(Modifier.width(4.dp))
                AnimeMenu(
                    hasCustomCover = !a.customCover.isNullOrBlank(),
                    webUrl = webUrl,
                    onOpenWeb = { webUrl?.let { (site ?: SiteLink(it, null)).page(it).open() } },
                    title = a.title,
                    onEditInfo = { editInfo = true },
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
                    autoDownload = if (a.favorite) a.autoDownload > 0 else null,
                    onAutoDownload = { on -> scope.launch { library.setAutoDownload(a.id, on) } },
                    onAllSeen = { scope.launch { library.setSeen(episodes.map { it.id }, true) } },
                    onAllUnseen = { scope.launch { library.setSeen(episodes.map { it.id }, false) } },
                    onClearHistory = { confirmClearHistory = true },
                )
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                val by = listOfNotNull(a.author, a.artist?.takeIf { it != a.author }).joinToString(" · ")
                if (by.isNotBlank()) Text(by, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                io.github.cascodombra.sumika.ui.common.PublicScores("anime", a.anilistId, a.anilistScore, a.malId, a.malScore)
                Spacer(Modifier.height(12.dp))
                io.github.cascodombra.sumika.ui.common.SeriesActions(
                    icon = SumikaIcons.Play,
                    label = openLabel,
                    item = next?.name,
                    accent = accent, onAccent = onAccent,
                    favorite = a.favorite,
                    onOpen = { next?.let { AnimeNav.play(animeEngine, it.id) } },
                    onFavorite = {
                        val files = animeEngine.downloads.seriesFiles(a.id)
                        if (a.favorite && files.count > 0) removing = files else scope.launch { library.setFavorite(a.id, !a.favorite) }
                    },
                    seriesId = a.id, kind = "anime", title = a.info().source.title,
                )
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
        if (a.genreList.isNotEmpty()) item { TagChips(a.genreList) { onTag(a.source, it) } }
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 18.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.anime_episodes, episodes.size, episodes.size),
                    fontSize = 20.sp, fontWeight = FontWeight.Bold, color = SumikaColors.textPrimary, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { downloads.enqueue(a.id, episodes.filter { !it.seen }.map { it.id }.asReversed()) }) {
                    Icon(SumikaIcons.Download, stringResource(R.string.anime_download_unwatched), tint = SumikaColors.textSecondary)
                }
                TextButton(onClick = { newestFirst = !newestFirst }) {
                    Icon(SumikaIcons.Sort, null, tint = SumikaColors.textSecondary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(if (newestFirst) R.string.manga_sort_newest else R.string.manga_sort_oldest),
                        color = SumikaColors.textSecondary, fontSize = 13.sp,
                    )
                }
            }
        }
        when {
            episodes.isEmpty() && refreshing -> item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent) }
            }
            episodes.isEmpty() && error != null -> item {
                SourceProblem(error.orEmpty(), webUrl?.let { site?.page(it) }, onRetry = { refreshTick++ }, accent, onAccent)
            }
            episodes.isEmpty() -> item { EmptyState(stringResource(R.string.anime_no_episodes_title), stringResource(R.string.anime_no_episodes_body)) }
            else -> {
                if (error != null) item {
                    if (rememberSiteCheck(error) != null) SiteCheckCard(error, { refreshTick++ }, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), accent, onAccent)
                    else Text(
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
                            paused = s.paused,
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
                            if (ep.seen) add(ListAction(SumikaIcons.Undo, res.getString(R.string.anime_mark_unseen)) { scope.launch { library.setSeen(listOf(ep.id), false) } })
                            else add(ListAction(SumikaIcons.Done, res.getString(R.string.anime_mark_seen)) { scope.launch { library.setSeen(listOf(ep.id), true) } })
                            // Episodes come newest first: the ones after this are the earlier ones.
                            val earlier = episodes.dropWhile { it.id != ep.id }.drop(1)
                            if (earlier.isNotEmpty()) add(ListAction(SumikaIcons.DoneAll, res.getString(R.string.anime_mark_previous_seen)) { scope.launch { library.setSeen(earlier.map { it.id }, true) } })
                            when (dlState) {
                                ItemDownload.Done -> add(ListAction(SumikaIcons.Delete, res.getString(R.string.download_delete)) { downloads.delete(listOf(ep.id)) })
                                is ItemDownload.Queued -> {
                                    if (dlState.error != null) add(ListAction(SumikaIcons.Refresh, res.getString(R.string.update_retry)) { downloads.retry(ep.id) })
                                    add(ListAction(SumikaIcons.Close, res.getString(R.string.download_cancel)) { downloads.cancel(ep.id) })
                                }
                                ItemDownload.None -> add(ListAction(SumikaIcons.Download, res.getString(R.string.manga_download)) { downloads.enqueue(a.id, listOf(ep.id)) })
                            }
                        },
                    )
                }
            }
        }
    }
    }
    io.github.cascodombra.sumika.ui.common.StatusVeil(passed)
    io.github.cascodombra.sumika.ui.common.FloatingOpen(
        state = floating, glass = listGlass, icon = SumikaIcons.Play, label = openLabel, accent = accent,
        onClick = { next?.let { AnimeNav.play(animeEngine, it.id) } },
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBarInset.current + 8.dp),
    )
    io.github.cascodombra.sumika.ui.common.SelectionBar(
        glass = listGlass,
        visible = selecting,
        count = selected.size,
        allSelected = episodes.isNotEmpty() && selected.size == episodes.size,
        accent = accent,
        onToggleAll = { if (selected.size == episodes.size) selected.clear() else { selected.clear(); selected.addAll(episodes.map { it.id }) } },
        onClose = { endSelection() },
        actions = listOf(
            ListAction(SumikaIcons.Download, stringResource(R.string.manga_download)) {
                val ids = episodes.filter { it.id in selected && downloadState[it.id] !is EpisodeDownload.Done }.map { it.id }.asReversed()
                downloads.enqueue(a.id, ids)
                endSelection()
            },
            ListAction(SumikaIcons.DoneAll, stringResource(R.string.selection_watched)) { val ids = selected.toList(); scope.launch { library.setSeen(ids, true) }; endSelection() },
            ListAction(SumikaIcons.Undo, stringResource(R.string.selection_unwatched)) { val ids = selected.toList(); scope.launch { library.setSeen(ids, false) }; endSelection() },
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
            Icon(SumikaIcons.CheckCircle, stringResource(R.string.anime_mark_seen), tint = accent, modifier = Modifier.size(18.dp))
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


/** The ⋮ menu of an anime page. */
@Composable
private fun AnimeMenu(
    hasCustomCover: Boolean,
    webUrl: String?,
    onOpenWeb: () -> Unit,
    title: String,
    onEditInfo: () -> Unit,
    onEditNote: () -> Unit,
    onChangeCover: () -> Unit,
    onResetCover: () -> Unit,
    onMigrate: () -> Unit,
    /** Null for a series out of the library. */
    autoDownload: Boolean?,
    onAutoDownload: (Boolean) -> Unit,
    onAllSeen: () -> Unit,
    onAllUnseen: () -> Unit,
    onClearHistory: () -> Unit,
) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        GlassIconButton(SumikaIcons.More, stringResource(R.string.more_options)) { open = true }
        GlassDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun item(label: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) =
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(stringResource(label), color = SumikaColors.textPrimary) },
                    leadingIcon = { Icon(icon, null, tint = SumikaColors.textPrimary) },
                    onClick = { open = false; action() },
                )
            autoDownload?.let { io.github.cascodombra.sumika.ui.common.AutoDownloadMenuItem(R.string.auto_download_episodes, it, onAutoDownload) }
            item(R.string.series_info_edit, SumikaIcons.ListLines, onEditInfo)
            item(R.string.series_note_edit, SumikaIcons.Edit, onEditNote)
            item(R.string.series_cover_change, SumikaIcons.Image, onChangeCover)
            if (hasCustomCover) item(R.string.series_cover_reset, SumikaIcons.ImageOff, onResetCover)
            item(R.string.migrate_title, SumikaIcons.Migrate, onMigrate)
            item(R.string.series_mark_all_seen, SumikaIcons.DoneAll, onAllSeen)
            item(R.string.series_mark_all_unseen, SumikaIcons.Undo, onAllUnseen)
            item(R.string.series_clear_watch_history, SumikaIcons.History, onClearHistory)
            if (webUrl != null) {
                item(R.string.series_open_web, SumikaIcons.OpenWeb, onOpenWeb)
                item(R.string.series_share, SumikaIcons.Share) {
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
            io.github.cascodombra.sumika.ui.common.BulkSeries(r.anime.id, r.anime.title, r.anime.source, source?.name ?: missing, source != null, r.anime.info().source.title)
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
                    episodes.distinctBy { it.url }.map { e -> e.episode_number.takeIf { it >= 0 } ?: io.github.cascodombra.sumika.data.guessNumber(e.name) },
                )
            }
        },
        owned = { id -> io.github.cascodombra.sumika.data.distinctChapterCount(library.episodesOnce(id).map { it.number }) },
        anime = true,
        migrate = { id, s, t, o -> library.migrate(id, s, t, o) },
        onDismiss = onDismiss,
    )
}