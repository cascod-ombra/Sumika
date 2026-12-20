package io.github.cascodombra.sumika.ui.anime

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
import androidx.compose.runtime.produceState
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
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.AnimeHistoryRow
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.data.MissingSourceException
import io.github.cascodombra.sumika.data.Recommendation
import io.github.cascodombra.sumika.data.normalizeTitle
import io.github.cascodombra.sumika.data.recommendations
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
import io.github.cascodombra.sumika.image.animeSourceHeaders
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
enum class AnimeLibraryPage { UPDATES, HISTORY }

/** Navigation state of the anime side. Reset whenever the mode or the tab changes. */
object AnimeNav {
    var openAnime by mutableStateOf<Long?>(null)
    var playEpisode by mutableStateOf<Long?>(null)
    var libraryPage by mutableStateOf<AnimeLibraryPage?>(null)
    /** A title tapped in Home recommendations: Explore searches it across anime sources. */
    var pendingSearch by mutableStateOf<String?>(null)

    fun reset() {
        openAnime = null
        playEpisode = null
        libraryPage = null
        pendingSearch = null
    }
}

@Composable
private fun engine(): AnimeEngine {
    val app = LocalContext.current.applicationContext as SumikaApplication
    return remember { app.animeEngine() }
}

private object AnimeHomeCache {
    var recSeeds: List<Int> = emptyList()
    var recs: List<Recommendation> = emptyList()
    const val TTL = 30 * 60 * 1000L
}

/** Anime Home: same sections as manga, with watch time and last watched on everything. */
@Composable
fun AnimeHome(header: @Composable () -> Unit, onOpenExplore: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val engine = engine()
    val library = engine.library
    val res = context.resources
    val history by remember { library.history(30) }.collectAsStateWithLifecycle(null)
    val updates by remember { library.updates(20) }.collectAsStateWithLifecycle(emptyList())
    val rows by remember { library.library() }.collectAsStateWithLifecycle(emptyList())
    val extensions by engine.extensions.extensions.collectAsStateWithLifecycle()
    val favorites = remember(extensions) { AppPrefs.favoriteSources(context, true).mapNotNull { library.source(it) as? AnimeCatalogueSource } }
    val scope = rememberCoroutineScope()
    val trending = io.github.cascodombra.sumika.ui.home.rememberTrending("ANIME")
    val known = remember(rows, history) { (rows.map { it.anime.title } + history.orEmpty().map { it.anime.title }).map(::normalizeTitle).toSet() }
    val becauseOf = remember(history) { history.orEmpty().firstOrNull { it.anime.anilistId != null }?.anime }
    val because = io.github.cascodombra.sumika.ui.home.rememberBecause(becauseOf?.anilistId, known)
    val now = remember { System.currentTimeMillis() }
    val left = remember(rows) { io.github.cascodombra.sumika.ui.home.unfinished(rows, now, lastAt = { it.anime.lastWatchedAt }, left = { it.unseen }, total = { it.total }) }
    val pick = remember(rows.size) { io.github.cascodombra.sumika.ui.home.dailyPick(rows) }
    val search: (String) -> Unit = { AnimeNav.pendingSearch = it; onOpenExplore() }
    val seeds = remember(history) { history.orEmpty().mapNotNull { it.anime.anilistId }.distinct().take(6) }
    val recs by produceState(AnimeHomeCache.recs.takeIf { AnimeHomeCache.recSeeds == seeds }.orEmpty(), seeds, rows) {
        if (seeds.isEmpty() || (AnimeHomeCache.recSeeds == seeds && AnimeHomeCache.recs.isNotEmpty())) return@produceState
        val exclude = (rows.map { it.anime.title } + history.orEmpty().map { it.anime.title }).map(::normalizeTitle).toSet()
        runCatching { app.scores.recommendations(seeds, exclude, app.http) }.onSuccess {
            AnimeHomeCache.recSeeds = seeds
            AnimeHomeCache.recs = it
            value = it
        }
    }

    LazyColumn(contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        item { header() }
        val list = history.orEmpty()
        val cont = list.firstOrNull()
        if (cont != null) {
            item(key = "continue") {
                val color = cont.anime.coverColor?.takeIf { ThemeState.coverColors }?.let { Color(it) } ?: SumikaColors.accent
                Column {
                    SectionHeader(stringResource(R.string.anime_continue_watching))
                    ContinueCard(
                        cover = animeCoverRequest(context, library.source(cont.anime.source), cont.anime.thumbnailUrl),
                        color = color,
                        title = cont.anime.title,
                        line1 = continueLine(cont),
                        line2 = res.getString(R.string.anime_watch_time, TimeFormat.duration(res, cont.anime.watchMillis), TimeFormat.ago(res, cont.anime.lastWatchedAt)),
                    ) {
                        val ep = cont.episodeId
                        if (ep != null && cont.episodeSeen != true) AnimeNav.playEpisode = ep else AnimeNav.openAnime = cont.anime.id
                    }
                }
            }
        }
        if (list.isNotEmpty()) {
            item(key = "history") {
                Column {
                    SectionHeader(stringResource(R.string.anime_recent), stringResource(R.string.home_see_all)) { AnimeNav.libraryPage = AnimeLibraryPage.HISTORY }
                    CoverRow(list, key = { it.anime.id }) { h ->
                        CoverCard(
                            title = h.anime.title,
                            cover = animeCoverRequest(context, library.source(h.anime.source), h.anime.thumbnailUrl),
                            subtitle = TimeFormat.duration(res, h.anime.watchMillis) + " · " + TimeFormat.ago(res, h.anime.lastWatchedAt),
                        ) { AnimeNav.openAnime = h.anime.id }
                    }
                }
            }
        }
        if (updates.isNotEmpty()) {
            item(key = "updates") {
                Column {
                    SectionHeader(stringResource(R.string.anime_new_episodes), stringResource(R.string.home_see_all)) { AnimeNav.libraryPage = AnimeLibraryPage.UPDATES }
                    CoverRow(updates, key = { it.episode.id }) { u ->
                        CoverCard(
                            title = u.animeTitle,
                            cover = animeCoverRequest(context, library.source(u.animeSource), u.animeCover),
                            subtitle = u.episode.name,
                            badge = if (u.episode.dateUpload > 0) TimeFormat.ago(res, u.episode.dateUpload) else null,
                            badgeAccent = true,
                        ) { AnimeNav.playEpisode = u.episode.id }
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
                ) { a -> CoverCard(title = a.title, cover = animeCoverRequest(context, src, a.thumbnail_url)) { scope.launch { AnimeNav.openAnime = library.open(src, a) } } }
            }
        }
        if (favorites.isEmpty() && extensions.isNotEmpty()) {
            item(key = "popular-hint") {
                HintCard(stringResource(R.string.home_favorite_hint_title), stringResource(R.string.anime_favorite_hint_body))
            }
        }
        if (becauseOf != null && because.isNotEmpty()) {
            item(key = "because") { io.github.cascodombra.sumika.ui.home.AniListRow(stringResource(R.string.home_because_watched, becauseOf.title), because) { search(it.title) } }
        }
        val trendingNew = trending.filter { normalizeTitle(it.title) !in known }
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
                            cover = animeCoverRequest(context, library.source(r.anime.source), r.anime.thumbnailUrl),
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
                        CoverCard(title = r.anime.title, cover = animeCoverRequest(context, library.source(r.anime.source), r.anime.thumbnailUrl)) { AnimeNav.openAnime = r.anime.id }
                    }
                }
            }
        }
        if (recs.isNotEmpty()) {
            item(key = "recs") {
                Column {
                    SectionHeader(stringResource(R.string.home_recommended))
                    CoverRow(recs.filter { r -> because.none { it.anilistId == r.anilistId } }, key = { it.anilistId }) { r ->
                        CoverCard(title = r.title, cover = r.cover, subtitle = stringResource(R.string.home_rec_tap)) {
                            AnimeNav.pendingSearch = r.title
                            onOpenExplore()
                        }
                    }
                }
            }
        }
        if (history?.isEmpty() == true && updates.isEmpty() && rows.isEmpty()) {
            item {
                EmptyState(stringResource(R.string.anime_home_empty_title), stringResource(R.string.anime_home_empty_body), icon = Icons.Outlined.Movie)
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
        pending = search?.let { ExploreRequest.Search(it) },
        onPendingConsumed = { AnimeNav.pendingSearch = null },
    )
}

private enum class AnimeFilter(val label: Int) {
    ALL(R.string.library_filter_all), UNWATCHED(R.string.anime_filter_unwatched),
    NEW(R.string.home_filter_new), COMPLETED(R.string.library_filter_completed),
}

private enum class AnimeSort(val label: Int) {
    LAST_WATCHED(R.string.anime_sort_last_watched), TITLE(R.string.library_sort_title), UNWATCHED(R.string.anime_sort_unwatched),
    LATEST(R.string.anime_sort_latest), ADDED(R.string.library_sort_added),
}

/** Anime library: grid with filters and sort, the new-episodes button and the Updates and History pages. */
@Composable
fun AnimeLibrary() {
    when (AnimeNav.libraryPage) {
        AnimeLibraryPage.UPDATES -> { AnimeUpdatesPage(); return }
        AnimeLibraryPage.HISTORY -> { AnimeHistoryPage(); return }
        null -> Unit
    }
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    val res = context.resources
    val rows by remember { library.library() }.collectAsStateWithLifecycle(null)
    val progress by engine.updater.progress.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf(AnimeFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(AnimeSort.LAST_WATCHED) }
    var query by rememberSaveable { mutableStateOf("") }

    val shown = remember(rows, filter, sort, query) {
        val q = query.trim().lowercase()
        rows.orEmpty()
            .filter { q.isEmpty() || it.anime.title.lowercase().contains(q) }
            .filter {
                when (filter) {
                    AnimeFilter.ALL -> true
                    AnimeFilter.UNWATCHED -> it.unseen > 0
                    AnimeFilter.NEW -> it.fresh > 0
                    AnimeFilter.COMPLETED -> it.anime.status == 2 || it.anime.status == 4
                }
            }
            .let { list ->
                when (sort) {
                    AnimeSort.LAST_WATCHED -> list.sortedByDescending { it.anime.lastWatchedAt }
                    AnimeSort.TITLE -> list.sortedBy { it.anime.title.lowercase() }
                    AnimeSort.UNWATCHED -> list.sortedByDescending { it.unseen }
                    AnimeSort.LATEST -> list.sortedByDescending { it.latestUpload ?: 0 }
                    AnimeSort.ADDED -> list.sortedByDescending { it.anime.dateAdded }
                }
            }
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBarInset.current + 24.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                ScreenHeader(stringResource(R.string.tab_library)) {
                    if (progress.running) {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        }
                    } else {
                        IconButton(onClick = { scope.launch { engine.updater.run(AppPrefs.skipCompleted(context)) } }) {
                            Icon(Icons.Outlined.Sync, stringResource(R.string.anime_check_updates), tint = SumikaColors.textPrimary)
                        }
                    }
                }
                if (progress.running) {
                    Text(stringResource(R.string.updates_checking, progress.done, progress.total), color = SumikaColors.textSecondary, fontSize = 13.sp)
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { if (progress.total == 0) 0f else progress.done / progress.total.toFloat() },
                        color = SumikaColors.accent,
                        trackColor = SumikaColors.cardSurface,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (progress.lastRunAt > 0) {
                    Text(
                        pluralStringResource(R.plurals.anime_updates_result, progress.found.size, progress.found.size, TimeFormat.ago(res, progress.lastRunAt)),
                        color = SumikaColors.textSecondary, fontSize = 13.sp,
                    )
                }
                NavigationRow(Icons.Outlined.NewReleases, stringResource(R.string.library_updates), stringResource(R.string.anime_updates_sub)) {
                    AnimeNav.libraryPage = AnimeLibraryPage.UPDATES
                }
                NavigationRow(Icons.Outlined.History, stringResource(R.string.library_history), stringResource(R.string.anime_history_sub)) {
                    AnimeNav.libraryPage = AnimeLibraryPage.HISTORY
                }
                SearchField(
                    value = query,
                    onValueChange = { query = it },
                    hint = stringResource(R.string.explore_search_hint),
                    onSearch = {},
                    onClear = { query = "" },
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                    items(AnimeFilter.entries) { f -> PillChip(stringResource(f.label), f == filter) { filter = f } }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                    items(AnimeSort.entries) { s -> PillChip(stringResource(s.label), s == sort) { sort = s } }
                }
            }
        }
        if (rows != null && shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                if (rows.orEmpty().isEmpty()) {
                    EmptyState(stringResource(R.string.library_empty_title), stringResource(R.string.anime_library_empty_body), icon = Icons.Outlined.Movie)
                } else {
                    EmptyState(stringResource(R.string.library_empty_title), stringResource(R.string.library_empty_filtered))
                }
            }
        }
        items(shown.size, key = { shown[it].anime.id }) { i ->
            val row = shown[i]
            CoverCard(
                title = row.anime.title,
                cover = animeCoverRequest(context, library.source(row.anime.source), row.anime.thumbnailUrl),
                subtitle = if (row.anime.watchMillis > 0) TimeFormat.duration(res, row.anime.watchMillis) + " · " + TimeFormat.ago(res, row.anime.lastWatchedAt) else null,
                badge = when {
                    row.fresh > 0 -> stringResource(R.string.library_badge_new, row.fresh)
                    row.unseen > 0 -> row.unseen.toString()
                    else -> null
                },
                badgeAccent = row.fresh > 0,
            ) { AnimeNav.openAnime = row.anime.id }
        }
    }
}

@Composable
private fun AnimeUpdatesPage() {
    val context = LocalContext.current
    val engine = engine()
    val library = engine.library
    val res = context.resources
    val updates by remember { library.updates() }.collectAsStateWithLifecycle(null)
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
        val list = updates.orEmpty()
        if (updates != null && list.isEmpty()) item {
            EmptyState(stringResource(R.string.anime_updates_empty_title), stringResource(R.string.updates_empty_body))
        }
        items(list, key = { it.episode.id }) { u ->
            val found = stringResource(R.string.updates_found, TimeFormat.ago(res, u.episode.dateFetch))
            MediaListRow(
                cover = animeCoverRequest(context, library.source(u.animeSource), u.animeCover),
                title = u.animeTitle,
                line1 = u.episode.name,
                line2 = if (u.episode.dateUpload > 0) {
                    stringResource(R.string.updates_released, TimeFormat.date(u.episode.dateUpload)) + " · " + found
                } else {
                    stringResource(R.string.updates_release_unknown) + " · " + found
                },
                onClick = { AnimeNav.playEpisode = u.episode.id },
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
    val scope = rememberCoroutineScope()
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
        val list = history.orEmpty()
        if (history != null && list.isEmpty()) item {
            EmptyState(stringResource(R.string.anime_history_empty_title), stringResource(R.string.anime_history_empty_body), icon = Icons.Outlined.History)
        }
        items(list, key = { it.anime.id }) { h ->
            MediaListRow(
                cover = animeCoverRequest(context, library.source(h.anime.source), h.anime.thumbnailUrl),
                title = h.anime.title,
                line1 = continueLine(h),
                line2 = res.getString(R.string.anime_watch_time, TimeFormat.duration(res, h.anime.watchMillis), TimeFormat.ago(res, h.anime.lastWatchedAt)),
                onClick = { AnimeNav.openAnime = h.anime.id },
                trailing = {
                    TextButton(onClick = { scope.launch { library.clearHistory(h.anime.id) } }) {
                        Text(stringResource(R.string.history_remove), color = SumikaColors.textSecondary, fontSize = 12.sp)
                    }
                },
            )
        }
    }
}

/** The anime series page, drawn where the manga series page goes (the tab bar stays on top). */
@Composable
fun AnimeDetailOverlay() {
    val id = AnimeNav.openAnime ?: return
    BackHandler(enabled = AnimeNav.playEpisode == null) { AnimeNav.openAnime = null }
    AnimeDetail(id)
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
private fun AnimeDetail(animeId: Long) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val library = engine().library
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
        io.github.cascodombra.sumika.ui.common.MigrateScreen(
            title = a.title,
            fromSource = source?.name ?: stringResource(R.string.manga_missing_source_short),
            sources = targets,
            sourceId = { it.id },
            sourceName = { s -> if (targets.count { it.name == s.name } > 1) "${s.name} (${s.lang.uppercase()})" else s.name },
            search = { s, q -> kotlinx.coroutines.withContext(Dispatchers.IO) { s.getSearchAnime(1, q, s.safeFilters()).animes } },
            resultKey = { it.url },
            resultTitle = { it.title },
            card = { s, t, click -> AnimeCard(s, t, click) },
            withCategories = false,
            migrate = { s, t, o -> library.migrate(a.id, s, t, o) },
            onDone = { newId -> migrating = false; AnimeNav.openAnime = newId },
            onDismiss = { migrating = false },
        )
    }

    LaunchedEffect(a.thumbnailUrl, a.coverColorDone) {
        if (a.coverColorDone || a.thumbnailUrl.isNullOrBlank()) return@LaunchedEffect
        val color = runCatching {
            val request = ImageRequest.Builder(context).data(a.thumbnailUrl).httpHeaders(animeSourceHeaders(source))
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
        if (!a.initialized || System.currentTimeMillis() - a.scoresAt < SCORES_AFTER_MS) return@LaunchedEffect
        runCatching { app.scores.find(a.title, "ANIME") }.onSuccess { library.saveScores(animeId, it, SCORES_AFTER_MS, 3 * 3600 * 1000L) }
    }

    val target = a.coverColor?.takeIf { ThemeState.coverColors }?.let { Color(it) } ?: SumikaColors.accent
    val accent by animateColorAsState(target, label = "animeAccent")
    val onAccent = onColorFor(accent)
    val ordered = if (newestFirst) episodes else episodes.asReversed()
    val next = remember(episodes) { continueEpisode(episodes) }

    LazyColumn(
        Modifier.fillMaxSize().background(SumikaColors.background),
        contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp),
    ) {
        item {
            Box(Modifier.fillMaxWidth().height(320.dp)) {
                AsyncImage(
                    model = animeCoverRequest(context, source, a.backgroundUrl ?: a.thumbnailUrl),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize().background(SumikaColors.cardSurface),
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.35f), 0.3f to Color.Transparent,
                            0.62f to accent.copy(alpha = 0.18f), 1f to SumikaColors.background,
                        ),
                    ),
                )
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp)) {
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
                        webUrl = remember(a.url, source) {
                            (source as? eu.kanade.tachiyomi.animesource.online.AnimeHttpSource)?.let { s ->
                                runCatching { s.getAnimeUrl(eu.kanade.tachiyomi.animesource.model.SAnime.create().apply { url = a.url; title = a.title }) }.getOrNull()
                            }
                        },
                        title = a.title,
                        onMigrate = { migrating = true },
                        onAllSeen = { scope.launch { library.setSeen(episodes.map { it.id }, true) } },
                        onAllUnseen = { scope.launch { library.setSeen(episodes.map { it.id }, false) } },
                        onClearHistory = { scope.launch { library.clearHistory(a.id) } },
                    )
                }
                // Anime headers often show a still instead of the cover: the cover is drawn next to the title.
                io.github.cascodombra.sumika.ui.common.HeaderTitle(
                    a.title,
                    cover = a.thumbnailUrl?.let { animeCoverRequest(context, source, it) },
                    showCover = a.backgroundUrl != null || androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600,
                    fontSize = 30.sp,
                    modifier = Modifier.align(Alignment.BottomStart),
                )
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                val by = listOfNotNull(a.author, a.artist?.takeIf { it != a.author }).joinToString(" · ")
                if (by.isNotBlank()) Text(by, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                Text(
                    listOf(
                        source?.name ?: stringResource(R.string.manga_missing_source_short),
                        pluralStringResource(R.plurals.anime_episodes, episodes.size, episodes.size),
                    ).joinToString(" · "),
                    color = SumikaColors.textSecondary, fontSize = 13.sp,
                )
                AnimeScores(a)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(
                            Modifier.clip(RoundedCornerShape(50))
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
                            .clickable(enabled = next != null) { next?.let { AnimeNav.playEpisode = it.id } },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.PlayArrow, stringResource(R.string.anime_watch), tint = onAccent, modifier = Modifier.size(32.dp)) }
                }
            }
        }
        if (a.watchMillis > 0) item {
            Text(
                stringResource(R.string.anime_watch_stats, TimeFormat.duration(res, a.watchMillis), TimeFormat.ago(res, a.lastWatchedAt)),
                color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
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
        if (a.genreList.isNotEmpty()) item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                a.genreList.forEach { g ->
                    Text(
                        g, color = SumikaColors.textPrimary, fontSize = 12.sp,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(SumikaColors.cardSurface).padding(horizontal = 10.dp, vertical = 5.dp),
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
                    EpisodeRow(ep, accent, current = ep.id == next?.id, onClick = { AnimeNav.playEpisode = ep.id }) {
                        scope.launch { library.setSeen(listOf(ep.id), !ep.seen) }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeRow(ep: EpisodeEntity, accent: Color, current: Boolean, onClick: () -> Unit, onToggleSeen: () -> Unit) {
    val res = LocalContext.current.resources
    val started = !ep.seen && ep.positionMs > 0 && ep.durationMs > 0
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
                LinearProgressIndicator(
                    progress = { (ep.positionMs / ep.durationMs.toFloat()).coerceIn(0f, 1f) },
                    color = accent, trackColor = SumikaColors.cardSurface, modifier = Modifier.fillMaxWidth(0.6f).height(3.dp),
                )
            }
        }
        IconButton(onClick = onToggleSeen) {
            Icon(
                Icons.Outlined.CheckCircle,
                stringResource(if (ep.seen) R.string.anime_mark_unseen else R.string.anime_mark_seen),
                tint = if (ep.seen) accent else SumikaColors.textSecondary.copy(alpha = 0.5f),
            )
        }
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

/** AniList and MyAnimeList scores, like on the manga page; tapping opens the entry. */
@Composable
private fun AnimeScores(a: AnimeEntity) {
    val context = LocalContext.current
    if (a.anilistScore == null && a.malScore == null) return
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        a.malScore?.let { score ->
            ScoreTag("MAL", String.format(java.util.Locale.ENGLISH, "%.2f", score), Color(0xFF6C8CD5)) {
                a.malId?.let { context.openUrl("https://myanimelist.net/anime/$it") }
            }
        }
        a.anilistScore?.let { score ->
            ScoreTag("AniList", "$score%", Color(0xFF3DB4F2)) { a.anilistId?.let { context.openUrl("https://anilist.co/anime/$it") } }
        }
    }
}

@Composable
private fun ScoreTag(name: String, value: String, color: Color, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).background(SumikaColors.cardSurface).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, color = color, fontSize = 12.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.width(6.dp))
        Text(value, color = SumikaColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

private fun android.content.Context.openUrl(url: String) {
    runCatching {
        startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** The ⋮ menu of an anime page. */
@Composable
private fun AnimeMenu(
    webUrl: String?,
    title: String,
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
