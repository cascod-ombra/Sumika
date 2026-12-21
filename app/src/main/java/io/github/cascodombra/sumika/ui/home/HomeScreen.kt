package io.github.cascodombra.sumika.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import io.github.cascodombra.sumika.AppPrefs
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    val history by rememberHomeFeed("manga.history", library) { library.history() }
    val updatesState by rememberHomeFeed("manga.updates", library) { library.updates() }
    val rowsState by rememberHomeFeed("manga.library", library) { library.library() }
    val categoriesState by rememberHomeFeed("manga.categories", library) { library.categories() }
    val linkListState by rememberHomeFeed("manga.links", library) { library.categoryLinks() }
    val rows = rowsState.orEmpty()
    val categories = categoriesState.orEmpty()
    val linkList = linkListState.orEmpty()
    val hiddenRevealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    // Nothing from the library is drawn before the hidden categories are known: otherwise a hidden series could show for a moment.
    val privacyReady = hiddenRevealed || (categoriesState != null && linkListState != null)
    val links = remember(linkList) { categoryLinkMap(linkList, { it.mangaId }, { it.categoryId }) }
    val hiddenIds = remember(categories) { categories.filter { it.hidden }.mapTo(HashSet()) { it.id } }
    val visibleHistory = remember(history, links, hiddenIds, hiddenRevealed, privacyReady) {
        history?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { h -> h.manga.id }.take(30) }
    }
    val visibleUpdates = remember(updatesState, links, hiddenIds, hiddenRevealed, privacyReady) {
        updatesState?.takeIf { privacyReady }?.let { filterHiddenSeries(it, links, hiddenIds, hiddenRevealed) { u -> u.chapter.mangaId }.take(20) }
    }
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
                title = { it.title },
            )
        }
    }
    val customCovers by remember { library.customCovers() }.collectAsStateWithLifecycle(emptyMap())
    val extensions by app.extensions.extensions.collectAsStateWithLifecycle()
    val favorites = remember(extensions) { AppPrefs.favoriteSources(context, false).mapNotNull { library.source(it) as? CatalogueSource } }
    val discovery = io.github.cascodombra.sumika.ui.home.rememberSuggestions("MANGA", hiddenKeys)
    val becauseOf = discovery.source
    val because = discovery.because
    val recs = discovery.recommended
    val now = remember { System.currentTimeMillis() }
    val left = remember(visibleRows) { unfinished(visibleRows.orEmpty(), now, lastAt = { it.manga.lastReadAt }, left = { it.unread }, total = { it.total }) }
    val pick = remember(visibleRows) { dailyPick(visibleRows.orEmpty()) }


    LazyColumn(contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        item { header() }
        val list = visibleHistory.orEmpty()
        val cont = list.firstOrNull()
        if (cont != null) {
            item(key = "continue") {
                val source = library.source(cont.manga.source)
                val color = cont.manga.coverColor?.takeIf { ThemeState.coverColors }?.let { Color(it) } ?: SumikaColors.accent
                Column {
                    SectionHeader(stringResource(R.string.home_continue))
                    ContinueCard(
                        cover = coverRequest(context, source, effectiveCover(cont.manga)),
                        color = color,
                        title = cont.manga.title,
                        line1 = continueLine(cont),
                        line2 = res.getString(R.string.history_time, TimeFormat.duration(res, cont.manga.readMillis), TimeFormat.ago(res, cont.manga.lastReadAt)),
                    ) { cont.chapterId?.let(onRead) ?: onOpenManga(cont.manga.id) }
                }
            }
        }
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
        val newChapters = visibleUpdates.orEmpty()
        if (newChapters.isNotEmpty()) {
            item(key = "updates") {
                Column {
                    SectionHeader(stringResource(R.string.home_new_chapters), stringResource(R.string.home_see_all), onSeeUpdates)
                    CoverRow(newChapters, key = { it.chapter.id }) { u ->
                        CoverCard(
                            title = u.mangaTitle,
                            cover = coverRequest(context, library.source(u.mangaSource), effectiveCover(u)),
                            subtitle = u.chapter.name,
                            badge = if (u.chapter.dateUpload > 0) TimeFormat.ago(res, u.chapter.dateUpload) else null,
                            badgeAccent = true,
                        ) { onRead(u.chapter.id) }
                    }
                }
            }
        }
        favorites.forEach { src ->
            item(key = "popular-${src.id}") {
                PopularSection(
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
        if (becauseOf != null && because.isNotEmpty()) {
            item(key = "because") { AniListRow(stringResource(R.string.home_because_read, becauseOf), because) { onSearch(it.title) } }
        }
        if (recs.isNotEmpty()) {
            item(key = "recs") {
                Column {
                    SectionHeader(stringResource(R.string.home_recommended))
                    CoverRow(recs, key = { it.anilistId }) { r ->
                        CoverCard(title = r.title, cover = r.cover, subtitle = stringResource(R.string.home_rec_tap)) { onSearch(r.title) }
                    }
                }
            }
        }
        val trendingNew = discovery.trending
        if (trendingNew.isNotEmpty()) {
            item(key = "trending") { AniListRow(stringResource(R.string.home_trending_manga), trendingNew) { onSearch(it.title) } }
        }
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
        if (visibleHistory?.isEmpty() == true && visibleUpdates?.isEmpty() == true && visibleRows?.isEmpty() == true) {
            item {
                EmptyState(stringResource(R.string.home_empty_title), stringResource(R.string.home_empty_body), icon = Icons.Outlined.AutoStories)
            }
        }
        // Only once the page has its content: drawn alone first, it flashed as a different screen.
        if (favorites.isEmpty() && visibleHistory != null && visibleRows != null) {
            item(key = "popular-hint") {
                HintCard(stringResource(R.string.home_favorite_hint_title), stringResource(R.string.home_favorite_hint_body))
            }
        }
    }
}

@Composable
private fun continueLine(h: HistoryRow): String {
    val res = LocalContext.current.resources
    val name = h.chapterName ?: return stringResource(R.string.home_continue_open)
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
            .clip(RoundedCornerShape(14.dp))
            .background(SumikaColors.cardSurface)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(16.dp),
    ) {
        Text(title, color = SumikaColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Spacer(Modifier.height(4.dp))
        Text(body, color = SumikaColors.textSecondary, fontSize = 13.sp)
    }
}

/** Centre the mode switch and reserve space on both sides for the header actions. */
@Composable
fun HomeHeader(switch: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(64.dp), contentAlignment = Alignment.CenterStart) { SumikaLogo(48.dp) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { switch() }
        IncognitoToggle()
    }
}

@Composable
private fun IncognitoToggle() {
    val context = LocalContext.current
    var incognito by remember(context) { mutableStateOf(AppPrefs.incognito(context)) }
    val shape = RoundedCornerShape(percent = 50)
    val title = stringResource(R.string.settings_incognito)
    val status = stringResource(if (incognito) R.string.home_incognito_on else R.string.home_incognito_off)
    val foreground = if (incognito) SumikaColors.onAccent else SumikaColors.textPrimary
    Box(
        modifier = Modifier.size(width = 64.dp, height = 48.dp)
            .clip(shape)
            .toggleable(value = incognito, role = Role.Switch) {
                AppPrefs.setIncognito(context, it)
                incognito = it
            }
            .semantics {
                contentDescription = title
                stateDescription = status
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.width(64.dp).height(34.dp)
                .clip(shape)
                .background(if (incognito) SumikaColors.accent else SumikaColors.cardSurface)
                .border(1.dp, if (incognito) SumikaColors.accent else SumikaColors.textSecondary, shape),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        ) {
            Icon(painterResource(R.drawable.ic_incognito), contentDescription = null, tint = foreground,
                modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(4.dp))
            Text(status, color = foreground, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}
