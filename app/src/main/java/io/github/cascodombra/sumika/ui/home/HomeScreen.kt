package io.github.cascodombra.sumika.ui.home

import io.github.cascodombra.sumika.data.info
import io.github.cascodombra.sumika.ui.common.Refreshable
import io.github.cascodombra.sumika.ui.common.UnderHeader
import io.github.cascodombra.sumika.designsystem.components.LocalButtonGlass
import io.github.cascodombra.sumika.designsystem.components.sumikaGlass
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.graphicsLayer
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.ContentMode
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.image.CoverColorEffect
import io.github.cascodombra.sumika.image.coverRequestBuilder
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.HistoryRow
import io.github.cascodombra.sumika.data.categoryLinkMap
import io.github.cascodombra.sumika.data.filterHiddenSeries
import io.github.cascodombra.sumika.data.hiddenSeriesKeys
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.SumikaLogo
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.image.coverRequest
import io.github.cascodombra.sumika.image.effectiveCover
import io.github.cascodombra.sumika.image.resolveEffectiveCover
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.ui.common.ContinueCard
import io.github.cascodombra.sumika.ui.common.CoverCard
import io.github.cascodombra.sumika.ui.common.CoverRow
import io.github.cascodombra.sumika.ui.common.SectionHeader
import io.github.cascodombra.sumika.ui.format.TimeFormat

/**
 * Manga Home: logo and the Manga | Anime switch on top, then "Continue", recently read (with read time
 * and last read), new chapters, Popular on the favourite source, and AniList recommendations.
 */
@Composable
fun MangaHome(
    header: @Composable () -> Unit,
    onOpenManga: (Long) -> Unit,
    onRead: (Long) -> Unit,
    onSeeHistory: () -> Unit,
    onSeeUpdates: () -> Unit,
    onOpenCatalogManga: (Source, SManga) -> Unit,
    onBrowseSource: (Long) -> Unit,
    onSearch: (String) -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val library = app.library
    val res = context.resources
    val shownRows = HomePrefs.rememberRows(anime = false).filter { it.on }.map { it.row }
    val history by rememberHomeFeed("manga.history", library) { library.history() }
    val updatesState by rememberHomeFeed("manga.updates", library) { library.updates() }
    val rowsState by rememberHomeFeed("manga.library", library) { library.library() }
    val categoriesState by rememberHomeFeed("manga.categories", library) { library.categories() }
    val linkListState by rememberHomeFeed("manga.links", library) { library.categoryLinks() }
    val rows = rowsState.orEmpty()
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    // Also a sleeping page follows it: one that found out only when opened again would show for a moment what was just hidden.
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsState()
    // Nothing from the library is drawn before the hidden categories are known: otherwise a hidden series could show for a moment.
    val privacyReady = hiddenRevealed || (categoriesState != null && linkListState != null)
    val links = remember(linkList) { categoryLinkMap(linkList, { it.mangaId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleHistory = remember(history, links, hiddenIds, hiddenRevealed, privacyReady) {
        history?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { h -> h.manga.id }.take(30) }
    }
    val visibleUpdates = remember(updatesState, links, hiddenIds, hiddenRevealed, privacyReady) {
        updatesState?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { u -> u.chapter.mangaId } }
    }
    val newChapters = remember(visibleUpdates) { newBySeries(visibleUpdates.orEmpty(), { it.chapter.mangaId }, { it.chapter.read }).take(20) }
    val visibleRows = remember(rowsState, links, hiddenIds, hiddenRevealed, privacyReady) {
        rowsState?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { r -> r.manga.id } }
    }
    val hiddenKeys = remember(categoriesState, linkListState, rowsState, history, links, hiddenIds, hiddenRevealed) {
        when {
            hiddenRevealed -> io.github.cascodombra.sumika.data.HiddenSeriesKeys()
            categoriesState == null -> null
            hiddenIds.isEmpty() -> io.github.cascodombra.sumika.data.HiddenSeriesKeys()
            linkListState == null || rowsState == null || history == null -> null
            else -> hiddenSeriesKeys(
                items = rows.map { it.manga } + history.orEmpty().map { it.manga },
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
    val extensions by app.extensions.extensions.collectAsStateWithLifecycle()
    val favorites = remember(extensions, AppPrefs.favoriteChanges) { AppPrefs.favoriteSources(context, false).mapNotNull { library.source(it) as? CatalogueSource } }
    val discovery = io.github.cascodombra.sumika.ui.home.rememberSuggestions("MANGA", hiddenKeys, shownRows)
    val becauseOf = discovery.source
    val because = discovery.because
    val recs = discovery.recommended
    val now = remember { System.currentTimeMillis() }
    val left = remember(visibleRows) { unfinished(visibleRows.orEmpty(), now, lastAt = { it.manga.lastReadAt }, left = { it.unread }, total = { it.total }) }
    val pick = remember(visibleRows) { dailyPick(visibleRows.orEmpty()) }


    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    UnderHeader(header, { scroll.firstVisibleItemIndex to scroll.firstVisibleItemScrollOffset }) {
    Refreshable(HomeRefresh.manga.running, onRefresh = { HomeRefresh.manga.ask() }, top = HomeHeaderHeight) {
    LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        // The header stays above the list: this is the room it takes, so at rest nothing is under it.
        item { Spacer(Modifier.height(HomeHeaderHeight)) }
        val list = visibleHistory.orEmpty()
        val cont = list.firstOrNull()
        for (row in shownRows) when (row) {
            HomeRow.CONTINUE -> {
                if (cont != null) {
                    item(key = "continue") {
                        val source = library.source(cont.manga.source)
                        val color = ThemeState.coverAccent(cont.manga.coverColor)
                        val cover = effectiveCover(cont.manga)
                        CoverColorEffect(cover, cont.manga.id, cont.manga.coverColorDone, { coverRequestBuilder(it, source, cover) }) { library.setCoverColor(cont.manga.id, it) }
                        // A finished chapter is not opened again: the series page names the next one.
                        val chapter = cont.chapterId.takeIf { cont.chapterRead == false }
                        Column {
                            SectionHeader(stringResource(R.string.home_continue))
                            ContinueCard(
                                cover = coverRequest(context, source, cover),
                                color = color,
                                title = cont.manga.title,
                                line1 = continueLine(cont),
                                line2 = res.getString(R.string.history_time, TimeFormat.duration(res, cont.manga.readMillis), TimeFormat.ago(res, cont.manga.lastReadAt)),
                                progress = continueProgress(cont.chapterRead, (cont.chapterPage ?: 0) + 1L, (cont.chapterPages ?: 0).toLong()),
                                icon = SumikaIcons.Book,
                                action = stringResource(if (chapter != null) R.string.series_continue else R.string.home_open_series),
                            ) { if (chapter != null) onRead(chapter) else onOpenManga(cont.manga.id) }
                        }
                    }
                }
            }
            HomeRow.HISTORY -> {
                if (list.isNotEmpty()) {
                    item(key = "history") {
                        Column {
                            SectionHeader(stringResource(R.string.home_recent), stringResource(R.string.home_see_all), onSeeHistory)
                            CoverRow(list, key = { it.manga.id }) { h ->
                                CoverCard(
                                    title = h.manga.title,
                                    cover = coverRequest(context, library.source(h.manga.source), effectiveCover(h.manga)),
                                    subtitle = TimeFormat.duration(res, h.manga.readMillis) + " · " + TimeFormat.ago(res, h.manga.lastReadAt),
                                ) { onOpenManga(h.manga.id) }
                            }
                        }
                    }
                }
            }
            HomeRow.UPDATES -> {
                if (newChapters.isNotEmpty()) {
                    item(key = "updates") {
                        Column {
                            SectionHeader(stringResource(R.string.home_new_chapters), stringResource(R.string.home_see_all), onSeeUpdates)
                            CoverRow(newChapters, key = { it.newest.chapter.mangaId }) { (u, count) ->
                                val date = if (u.chapter.dateUpload > 0) TimeFormat.ago(res, u.chapter.dateUpload) else null
                                CoverCard(
                                    title = u.mangaTitle,
                                    cover = coverRequest(context, library.source(u.mangaSource), effectiveCover(u)),
                                    subtitle = if (count > 1) date ?: u.chapter.name else u.chapter.name,
                                    badge = if (count > 1) stringResource(R.string.home_new_count, count) else date,
                                    badgeAccent = true,
                                ) { if (count > 1) onOpenManga(u.chapter.mangaId) else onRead(u.chapter.id) }
                            }
                        }
                    }
                }
            }
            HomeRow.SOON -> Unit
            HomeRow.POPULAR -> {
                favorites.forEach { src ->
                    item(key = "popular-${src.id}") {
                        PopularSection(
                            HomeRefresh.manga,
                            sourceId = src.id,
                            sourceName = src.name,
                            options = remember(src) {
                                PopularSort.options(res.getString(R.string.home_sort_popular), res.getString(R.string.home_sort_latest), src.supportsLatest, PopularSort.mangaSortValues(src))
                            },
                            load = { PopularSort.loadManga(src, it) },
                            key = { it.url },
                            onSeeAll = { onBrowseSource(src.id) },
                        ) { m -> CoverCard(title = m.title, cover = coverRequest(context, src, resolveEffectiveCover(customCovers[src.id to m.url], m.thumbnail_url))) { onOpenCatalogManga(src, m) } }
                    }
                }
            }
            HomeRow.BECAUSE -> {
                if (becauseOf != null && because.isNotEmpty()) {
                    item(key = "because") { AniListRow(stringResource(R.string.home_because_read, becauseOf), because) { onSearch(it.title) } }
                }
            }
            HomeRow.RECOMMENDED -> {
                if (recs.isNotEmpty()) {
                    item(key = "recs") {
                        Column {
                            SectionHeader(stringResource(R.string.home_recommended))
                            CoverRow(recs, key = { it.anilistId }) { r ->
                                CoverCard(title = r.title, cover = r.cover) { onSearch(r.title) }
                            }
                        }
                    }
                }
            }
            HomeRow.TRENDING -> {
                val trendingNew = discovery.trending
                if (trendingNew.isNotEmpty()) {
                    item(key = "trending") { AniListRow(stringResource(R.string.home_trending_manga), trendingNew) { onSearch(it.title) } }
                }
            }
            HomeRow.UNFINISHED -> {
                if (left.isNotEmpty()) {
                    item(key = "unfinished") {
                        Column {
                            SectionHeader(stringResource(R.string.home_unfinished))
                            CoverRow(left, key = { it.manga.id }) { r ->
                                CoverCard(
                                    title = r.manga.title,
                                    cover = coverRequest(context, library.source(r.manga.source), effectiveCover(r.manga)),
                                    subtitle = res.getString(R.string.home_unfinished_sub, r.unread, TimeFormat.ago(res, r.manga.lastReadAt)),
                                ) { onOpenManga(r.manga.id) }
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
                            CoverRow(pick, key = { it.manga.id }) { r ->
                                CoverCard(title = r.manga.title, cover = coverRequest(context, library.source(r.manga.source), effectiveCover(r.manga))) { onOpenManga(r.manga.id) }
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
                EmptyState(stringResource(R.string.home_empty_title), stringResource(R.string.home_empty_body), icon = SumikaIcons.Book)
            }
        }
        // Only once the page has its content (alone it flashed as a different screen, then the rows pushed it down), and never under the empty-page message.
        if (!nothingYet && HomeRow.POPULAR in shownRows && favorites.isEmpty() && visibleHistory != null && visibleRows != null && discovery.settled) {
            item(key = "popular-hint") {
                HintCard(stringResource(R.string.home_favorite_hint_title), stringResource(R.string.home_favorite_hint_body))
            }
        }
    }
    }
    }
}

@Composable
private fun continueLine(h: HistoryRow): String {
    val res = LocalContext.current.resources
    val name = h.chapterName ?: return stringResource(R.string.home_continue_open)
    if (h.chapterRead == true) return stringResource(R.string.home_continue_read, name)
    return if (h.chapterRead == false && (h.chapterPages ?: 0) > 0) {
        "$name · " + res.getString(R.string.manga_page_of, (h.chapterPage ?: 0) + 1, h.chapterPages)
    } else {
        name
    }
}

@Composable
fun HintCard(title: String, body: String, onClick: (() -> Unit)? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 18.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(SumikaColors.cardSurface)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(16.dp),
    ) {
        Text(title, color = SumikaColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Spacer(Modifier.height(4.dp))
        Text(body, color = SumikaColors.textSecondary, fontSize = 13.sp)
    }
}

/** The header with its margins. */
internal val HomeHeaderHeight = 68.dp

/** Room for two buttons, kept on both sides of [HomeHeader] so its middle stays in the exact centre. */
private val HomeHeaderSide = 92.dp

/** The logo alone: the left side when, on a small screen or with large text, the switch needs the rest to be readable. */
private val HomeHeaderNarrowSide = 40.dp

/** Width of the two names of the switch at normal text size, with a little air. */
private const val SWITCH_TEXT_DP = 104

/** Logo, the mode switch (or a plain title when it is turned off) in the exact centre, search and incognito: the two sides are equally wide. */
@Composable
fun HomeHeader(onSearch: () -> Unit, switch: @Composable () -> Unit) {
    val searchLabel = stringResource(R.string.explore_search_hint)
    val screen = LocalConfiguration.current
    val centred = screen.screenWidthDp - 44 - HomeHeaderSide.value * 2 >= SWITCH_TEXT_DP * screen.fontScale
    val fade = io.github.cascodombra.sumika.designsystem.components.LocalHeaderFade.current
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp).height(HomeHeaderHeight - 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(if (centred) HomeHeaderSide else HomeHeaderNarrowSide).graphicsLayer { alpha = fade() }, contentAlignment = Alignment.CenterStart) { SumikaLogo(34.dp) }
        Box(Modifier.weight(1f).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
            when (val choice = HomePrefs.rememberSwitch()) {
                HomeSwitch.BOTH -> switch()
                else -> Text(
                    stringResource(when (choice.only) { ContentMode.MANGA -> R.string.mode_manga; ContentMode.ANIME -> R.string.mode_anime; null -> R.string.tab_home }),
                    color = SumikaColors.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.graphicsLayer { alpha = fade() },
                )
            }
        }
        Row(Modifier.width(HomeHeaderSide), horizontalArrangement = Arrangement.End) {
            HeaderCircle(
                SumikaIcons.Search, on = false,
                Modifier.clickable(role = Role.Button, onClick = onSearch)
                    .semantics { contentDescription = searchLabel },
            )
            IncognitoToggle()
        }
    }
}

/** A round glass button of the Home header, filled with the accent while [on]; the finger has the whole 46 dp. */
@Composable
private fun HeaderCircle(icon: ImageVector, on: Boolean, action: Modifier) {
    Box(Modifier.size(46.dp).clip(CircleShape).then(action), contentAlignment = Alignment.Center) {
        // Solid while on: where nothing can be blurred the glass is a card colour, and the state must still show.
        val surface = if (on) {
            Modifier.clip(CircleShape).background(SumikaColors.accent)
        } else {
            Modifier.sumikaGlass(LocalButtonGlass.current, CircleShape, elevation = 0.dp, blur = 14.dp)
        }
        Box(Modifier.size(42.dp).then(surface), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = if (on) SumikaColors.onAccent else SumikaColors.textPrimary, modifier = Modifier.size(23.dp))
        }
    }
}

/** Quiet while off; filled with the accent while on, so it is noticed when it matters. */
@Composable
private fun IncognitoToggle() {
    val session = rememberIncognitoId()
    val on = session != null
    val title = stringResource(R.string.settings_incognito)
    HeaderCircle(
        SumikaIcons.Incognito, on,
        Modifier.toggleable(value = on, role = Role.Switch) { Incognito.set(it) }
            .semantics { contentDescription = title },
    )
}
