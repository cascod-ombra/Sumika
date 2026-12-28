package io.github.cascodombra.sumika.ui.explore

import eu.kanade.tachiyomi.network.SiteCheck
import io.github.cascodombra.sumika.ui.site.SiteCheckCard
import io.github.cascodombra.sumika.ui.site.SiteLink
import io.github.cascodombra.sumika.ui.site.SourceProblem
import io.github.cascodombra.sumika.ui.site.errorText
import io.github.cascodombra.sumika.ui.site.rememberSiteCheck
import kotlinx.coroutines.launch
import io.github.cascodombra.sumika.ui.common.Refreshable
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import io.github.cascodombra.sumika.AppPrefs
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import io.github.cascodombra.sumika.ui.library.bleed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.NavigationRow
import io.github.cascodombra.sumika.designsystem.components.PageHeader
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.components.ScreenHeader
import io.github.cascodombra.sumika.ui.common.PageStack
import io.github.cascodombra.sumika.designsystem.components.SearchField
import io.github.cascodombra.sumika.ui.common.focusWhenReady
import androidx.compose.ui.focus.FocusRequester
import io.github.cascodombra.sumika.designsystem.components.SectionTitle
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.extension.Extension
import io.github.cascodombra.sumika.image.coverRequest
import io.github.cascodombra.sumika.image.localCoverStamp
import io.github.cascodombra.sumika.image.resolveEffectiveCover
import io.github.cascodombra.sumika.image.prefetchCovers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.width

/** A source being browsed, with what it was opened for. It keeps its search while the page slides away. */
data class OpenSource<S>(val source: S, val query: String, val tag: String?)

/** Esplora: le sorgenti delle estensioni caricate; toccandone una si sfoglia il suo catalogo. */
@Composable
fun ExploreScreen(
    onOpenExtensions: () -> Unit,
    onOpenManga: (Source, SManga) -> Unit,
    pending: ExploreRequest? = null,
    onPendingConsumed: () -> Unit = {},
) {
    val app = LocalContext.current.applicationContext as SumikaApplication
    val manager = app.extensions
    val local = app.library.local
    var localName by remember { mutableStateOf<String?>(null) }
    var localTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(localTick) { localName = withContext(Dispatchers.IO) { local.folderName() } }
    val extensions by manager.extensions.collectAsStateWithLifecycle()
    var openId by rememberSaveable { mutableStateOf<Long?>(null) }
    var openQuery by rememberSaveable { mutableStateOf("") }
    var openTag by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var globalQuery by rememberSaveable { mutableStateOf("") }
    val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            runCatching { local.setFolder(uri) }
            localTick++
            openQuery = ""
            openId = io.github.cascodombra.sumika.local.LocalSource.ID
        }
    }
    val device = LocalConfiguration.current.locales[0].language
    val context = LocalContext.current
    var savedLangs by remember { mutableStateOf(io.github.cascodombra.sumika.ui.common.SourceLanguages.saved(context, false)) }
    var showLangs by remember { mutableStateOf(false) }
    val loadedExts = remember(extensions) { extensions.filterIsInstance<Extension.Loaded>() }
    val allLangs = remember(loadedExts) { io.github.cascodombra.sumika.ui.common.SourceLanguages.sorted(loadedExts.flatMap { e -> e.sources.map { it.lang() } }) }
    val enabledLangs = remember(loadedExts, device, savedLangs) {
        io.github.cascodombra.sumika.ui.common.SourceLanguages.enabled(savedLangs, device, loadedExts.map { e -> e.sources.map { it.lang() }.toSet() })
    }
    // Only the languages switched on in the Languages dialog.
    val sources = remember(loadedExts, enabledLangs) {
        loadedExts.flatMap { it.sources }.filter { it.lang() in enabledLangs }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.lang() }))
    }
    // Read again when a star changes, also while this page sleeps behind another.
    val stars = remember(AppPrefs.favoriteChanges) { AppPrefs.favoriteSources(context, false).toSet() }
    val groups = remember(loadedExts, enabledLangs, stars) {
        groupSources(
            loadedExts.flatMap { x -> x.sources.filter { it.lang() in enabledLangs }.map { SourceEntry(it.id, it.name, it.lang(), x.info.pkg, it is CatalogueSource) } },
            stars,
        )
    }
    var languagesOf by rememberSaveable { mutableStateOf<String?>(null) }
    val star = { id: Long, on: Boolean -> AppPrefs.setFavorite(context, false, id, on) }
    groups.firstOrNull { it.key == languagesOf }?.let { group ->
        SourceLanguagesSheet(group, stars, onOpen = { languagesOf = null; openQuery = ""; openId = it }, onStar = star, onDismiss = { languagesOf = null })
    }
    if (showLangs) {
        io.github.cascodombra.sumika.ui.common.LanguagesDialog(
            available = allLangs,
            enabled = enabledLangs,
            onChange = { savedLangs = it; io.github.cascodombra.sumika.ui.common.SourceLanguages.save(context, false, it) },
            onDismiss = { showLangs = false },
        )
    }

    val list = rememberLazyGridState()
    val field = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var typing by remember { mutableStateOf(false) }

    // Opened from Home: a title to search everywhere, a source to browse, or the field ready to type.
    LaunchedEffect(pending) {
        when (pending) {
            ExploreRequest.Type -> { query = ""; globalQuery = ""; openId = null; openTag = null; typing = true }
            is ExploreRequest.Search -> { query = pending.query; globalQuery = pending.query; openId = null }
            is ExploreRequest.Browse -> { openQuery = ""; openTag = null; openId = pending.sourceId }
            is ExploreRequest.Tag -> { openQuery = ""; openTag = pending.tag; openId = pending.sourceId }
            null -> return@LaunchedEffect
        }
        onPendingConsumed()
    }
    // Not inside the list: an item scrolled away takes its effects with it, and [typing] would stay on.
    // Asked for as it was drawn: on the first visit the effect above has already changed [typing] when this one starts.
    val wantsField = typing
    LaunchedEffect(wantsField) {
        if (!wantsField) return@LaunchedEffect
        list.requestScrollToItem(0)
        try {
            focusWhenReady(field, keyboard, lifecycle)
        } finally {
            typing = false
        }
    }

    val open = openId?.let { id -> if (id == local.id) local else sources.firstOrNull { it.id == id } }
    val closeSource = { openId = null; openTag = null }
    if (globalQuery.isNotBlank()) BackHandler(enabled = open == null) { globalQuery = ""; query = "" }
    BackHandler(enabled = open != null) { closeSource() }

    PageStack(
        page = open?.let { OpenSource(it, openQuery, openTag) },
        pageContent = { (source, text, tag) -> SourceBrowser(source, text, tag, onBack = closeSource, onOpen = { onOpenManga(source, it) }) },
    ) { LazyVerticalGrid(
        columns = sourceColumns(),
        state = list,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBarInset.current + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            ScreenHeader(stringResource(R.string.tab_explore), Modifier.bleed(16.dp)) {
                if (allLangs.size > 1) IconButton(onClick = { showLangs = true }) {
                    Icon(SumikaIcons.Globe, stringResource(R.string.explore_languages), tint = SumikaColors.textPrimary)
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                hint = stringResource(R.string.explore_search_hint),
                onSearch = { globalQuery = query.trim() },
                onClear = { globalQuery = "" },
                focus = field,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
        if (globalQuery.isNotBlank() && sources.isNotEmpty()) {
            items(sources, key = { "g${it.id}:$globalQuery" }, span = { GridItemSpan(maxLineSpan) }) { source ->
                Box(Modifier.bleed(16.dp)) { GlobalSearchRow(
                    source = source,
                    query = globalQuery,
                    onOpenSource = { openQuery = globalQuery; openId = source.id },
                    onOpen = { onOpenManga(source, it) },
                ) }
            }
            return@LazyVerticalGrid
        }
        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(stringResource(R.string.explore_on_device), Modifier.bleed(16.dp)) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            NavigationRow(
                SumikaIcons.Folder,
                stringResource(R.string.local_title),
                localName?.let { stringResource(R.string.local_folder_is, it) } ?: stringResource(R.string.local_pick_hint),
                modifier = Modifier.bleed(16.dp),
            ) {
                if (local.folder == null) pickFolder.launch(null) else { openQuery = ""; openId = local.id }
            }
        }
        if (sources.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    EmptyState(
                        title = stringResource(R.string.explore_empty_title),
                        body = stringResource(R.string.explore_empty_body),
                        icon = SumikaIcons.Puzzle,
                    )
                    Button(
                        onClick = onOpenExtensions,
                        colors = ButtonDefaults.buttonColors(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent),
                    ) {
                        Text(stringResource(R.string.explore_open_extensions), fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            sourceCards(groups, stars, manager::iconOf, onOpen = { openQuery = ""; openId = it }, onStar = star, onLanguages = { languagesOf = it.key })
        }
    } }
}

@Suppress("DEPRECATION")
private fun Source.lang(): String = (this as? eu.kanade.tachiyomi.source.CatalogueSource)?.lang ?: language


private enum class Listing(val label: Int) {
    POPULAR(R.string.source_popular),
    LATEST(R.string.source_latest),
    SEARCH(R.string.source_results),
}

/**
 * Catalogue of one source: Popular, Latest, or search results (query + the source's own filters,
 * such as tags and sort), as a grid that loads the next pages while scrolling.
 */
@Composable
private fun SourceBrowser(source: Source, initialQuery: String, initialTag: String?, onBack: () -> Unit, onOpen: (SManga) -> Unit) {
    val context = LocalContext.current
    val catalogue = source as? CatalogueSource
    var presets by remember(source.id) { mutableStateOf(io.github.cascodombra.sumika.ui.common.FilterPresets.load(context, source.id, anime = false)) }
    val defaultPreset = remember(source.id) { presets.firstOrNull { it.isDefault } }
    val useDefault = remember(source.id, initialQuery, initialTag) {
        initialQuery.isBlank() && initialTag.isNullOrBlank() && defaultPreset != null && catalogue != null
    }
    var filters by remember(source.id) {
        mutableStateOf(
            (catalogue?.safeFilters() ?: FilterList()).also {
                io.github.cascodombra.sumika.ui.common.rememberDefaults(source.id, it)
                if (useDefault && it.isNotEmpty() && defaultPreset != null) {
                    io.github.cascodombra.sumika.ui.common.resetFilters(source.id, it)
                    io.github.cascodombra.sumika.ui.common.FilterPresets.apply(it, defaultPreset.filters)
                }
            },
        )
    }
    var listing by rememberSaveable(source.id) {
        mutableStateOf(if (initialQuery.isNotBlank() || (useDefault && filters.isNotEmpty())) Listing.SEARCH else Listing.POPULAR)
    }
    var query by rememberSaveable(source.id) { mutableStateOf(initialQuery) }
    var searchKey by rememberSaveable(source.id) { mutableIntStateOf(0) }
    var appliedFilters by remember(source.id) {
        mutableStateOf(if (useDefault && filters.isNotEmpty()) io.github.cascodombra.sumika.ui.common.changedFilters(source.id, filters) else 0)
    }
    var activePreset by remember(source.id) {
        mutableStateOf(if (useDefault && filters.isNotEmpty()) defaultPreset?.name else null)
    }
    var version by remember { mutableIntStateOf(0) }
    var showFilters by remember { mutableStateOf(false) }
    val search = SearchRequest(query.trim(), filters)
    // Opened from a tag: the source's genre filter if it has one, else the tag as text.
    LaunchedEffect(source.id, initialTag) {
        val tag = initialTag?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val fresh = catalogue?.safeFilters() ?: FilterList()
        io.github.cascodombra.sumika.ui.common.resetFilters(source.id, fresh)
        if (catalogue != null && io.github.cascodombra.sumika.ui.common.selectTag(fresh, tag)) {
            filters = fresh
            query = ""
            appliedFilters = maxOf(1, io.github.cascodombra.sumika.ui.common.changedFilters(source.id, fresh))
        } else {
            query = tag
        }
        activePreset = null
        listing = Listing.SEARCH
        searchKey++
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        var favorite by remember(source.id) { mutableStateOf(source.id in AppPrefs.favoriteSources(context, false)) }
        PageHeader(source.name, stringResource(R.string.back), onBack, inset = 16.dp) {
            remember(source) { SiteLink.of(source) }?.let { site ->
                IconButton(onClick = { site.open() }) { Icon(SumikaIcons.OpenWeb, stringResource(R.string.series_open_web), tint = SumikaColors.textPrimary) }
            }
            // Favourite source: its Popular list is shown in Home, so one without a catalogue can only lose its star.
            if (catalogue != null || favorite) IconButton(onClick = {
                favorite = !favorite
                AppPrefs.setFavorite(context, false, source.id, favorite)
            }) {
                Icon(
                    if (favorite) SumikaIcons.StarSolid else SumikaIcons.Star,
                    stringResource(if (favorite) R.string.source_unfavorite else R.string.source_favorite),
                    tint = if (favorite) SumikaColors.accent else SumikaColors.textPrimary,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        SearchField(
            value = query,
            onValueChange = { query = it },
            hint = stringResource(R.string.source_search_hint, source.name),
            onSearch = { listing = Listing.SEARCH; searchKey++ },
            onClear = { if (listing == Listing.SEARCH && appliedFilters == 0) listing = Listing.POPULAR else searchKey++ },
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 10.dp)) {
            items(listOf(Listing.POPULAR, Listing.LATEST).filter { it != Listing.LATEST || source.supportsLatest }) { l ->
                PillChip(stringResource(l.label), selected = l == listing) { listing = l }
            }
            if (catalogue != null && filters.isNotEmpty()) {
                item {
                    PillChip(
                        if (appliedFilters > 0) stringResource(R.string.filters_count, appliedFilters) else stringResource(R.string.filters_title),
                        selected = listing == Listing.SEARCH && appliedFilters > 0,
                    ) { showFilters = true }
                }
            }
            if (listing == Listing.SEARCH) item { PillChip(stringResource(R.string.source_results), selected = true) {} }
        }
        key(source.id, listing, if (listing == Listing.SEARCH) searchKey else 0) { MangaGrid(source, listing, search, onOpen) }
    }
    if (showFilters && catalogue != null) {
        FilterSheet(
            filters = filters,
            version = version,
            presets = presets,
            activePreset = activePreset,
            onSavePreset = { name ->
                presets = io.github.cascodombra.sumika.ui.common.FilterPresets.save(
                    context, source.id, anime = false, name = name,
                    entries = io.github.cascodombra.sumika.ui.common.FilterPresets.capture(filters),
                )
                activePreset = name.trim()
            },
            onApplyPreset = { preset ->
                val next = catalogue.safeFilters().also {
                    io.github.cascodombra.sumika.ui.common.resetFilters(source.id, it)
                    io.github.cascodombra.sumika.ui.common.FilterPresets.apply(it, preset.filters)
                }
                filters = next
                activePreset = preset.name
                version++
            },
            onRenamePreset = { oldName, newName ->
                presets = io.github.cascodombra.sumika.ui.common.FilterPresets.rename(context, source.id, anime = false, oldName = oldName, newName = newName)
                if (activePreset?.equals(oldName, ignoreCase = true) == true) activePreset = newName.trim()
            },
            onDeletePreset = { name ->
                presets = io.github.cascodombra.sumika.ui.common.FilterPresets.delete(context, source.id, anime = false, name = name)
                if (activePreset?.equals(name, ignoreCase = true) == true) activePreset = null
            },
            onSetDefaultPreset = { name, isDef ->
                presets = io.github.cascodombra.sumika.ui.common.FilterPresets.setDefault(context, source.id, anime = false, name = name, isDefault = isDef)
            },
            onChanged = { activePreset = null; version++ },
            onApply = {
                appliedFilters = io.github.cascodombra.sumika.ui.common.changedFilters(source.id, filters)
                listing = Listing.SEARCH
                searchKey++
                showFilters = false
            },
            onReset = {
                filters = catalogue.safeFilters().also { io.github.cascodombra.sumika.ui.common.resetFilters(source.id, it) }
                appliedFilters = 0
                activePreset = null
                version++
            },
            onDismiss = { showFilters = false },
        )
    }
}

/** What Home asks Explore to show. */
sealed interface ExploreRequest {
    /** The search field, empty and with the keyboard open. */
    data object Type : ExploreRequest
    data class Search(val query: String) : ExploreRequest
    data class Browse(val sourceId: Long) : ExploreRequest
    /** A tag tapped on a series page: that source, showing works with the tag. */
    data class Tag(val sourceId: Long, val tag: String) : ExploreRequest
}

/** What a search asks the source: the text and the filters as they were when it started. */
private class SearchRequest(val query: String, val filters: FilterList)

/** Some extensions throw while building filters (e.g. before a first request): treat as none. */
internal fun CatalogueSource.safeFilters(): FilterList = try { getFilterList() } catch (_: Throwable) { FilterList() }

/** Pagine già caricate di ogni catalogo: riaprendo una sorgente la griglia è subito pronta. */
private class Catalog {
    val items = mutableStateListOf<SManga>()
    var page by mutableIntStateOf(1)
    var hasNext by mutableStateOf(true)
    var loadedAt = 0L
    /** Ultima pagina scaricata con successo. */
    var requested = 0
}

private val catalogs = HashMap<String, Catalog>()
private const val CATALOG_TTL_MS = 10 * 60 * 1000L

@Composable
private fun MangaGrid(source: Source, listing: Listing, search: SearchRequest, onOpen: (SManga) -> Unit) {
    val context = LocalContext.current
    val catalog = remember(source.id, listing) {
        // Search results are never reused: each search starts fresh.
        if (listing == Listing.SEARCH) return@remember Catalog()
        val key = "${source.id}:$listing"
        catalogs[key]?.takeIf { System.currentTimeMillis() - it.loadedAt < CATALOG_TTL_MS }
            ?: Catalog().also { catalogs[key] = it }
    }
    val items = catalog.items
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val grid = rememberLazyGridState()
    val nearEnd by remember { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= items.size - 6 } }

    suspend fun load(page: Int): MangasPage = withContext(Dispatchers.IO) {
        when (listing) {
            Listing.POPULAR -> source.getPopularManga(page)
            Listing.LATEST -> source.getLatestUpdates(page)
            Listing.SEARCH -> source.getSearchManga(page, search.query, search.filters)
        }
    }

    // Pulled down: the first page again. The grid stays as it is until the new one is here.
    var refreshing by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Trying again after a failed pull means pulling again: the pages already here have nothing left to ask.
    var pullFailed by remember { mutableStateOf(false) }
    // Pulled, but the site wants to see a person first: asked above the titles already here.
    var pullCheck by remember { mutableStateOf<String?>(null) }
    fun refresh() {
        if (refreshing) return
        refreshing = true
        scope.launch {
            try {
                val result = load(1)
                error = null
                pullCheck = null
                pullFailed = false
                if (result.mangas.isNotEmpty()) {
                    items.clear()
                    items.addAll(result.mangas.distinctBy { it.url })
                    catalog.requested = 1
                    catalog.page = 1
                    catalog.hasNext = result.hasNextPage
                    catalog.loadedAt = System.currentTimeMillis()
                    grid.scrollToItem(0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val why = errorText(e)
                if (items.isEmpty()) {
                    pullFailed = true
                    error = why
                } else if (SiteCheck.find(why) != null) {
                    pullCheck = why
                    grid.animateScrollToItem(0)
                } else {
                    // What is on screen is still good, and its next pages too: a short notice is enough.
                    android.widget.Toast.makeText(context, R.string.catalogue_refresh_failed, android.widget.Toast.LENGTH_SHORT).show()
                }
            } finally {
                refreshing = false
            }
        }
    }

    fun again() { if (pullFailed) refresh() else retry++ }

    LaunchedEffect(catalog.page, retry) {
        if (!catalog.hasNext) return@LaunchedEffect
        // Pagina già in memoria (ritorno alla sorgente): niente da scaricare.
        if (catalog.requested >= catalog.page) return@LaunchedEffect
        loading = true
        error = null
        try {
            val result = load(catalog.page)
            pullCheck = null
            val seen = items.mapTo(HashSet()) { it.url }
            val fresh = result.mangas.filter { seen.add(it.url) }
            val first = items.isEmpty()
            items.addAll(fresh)
            catalog.hasNext = result.hasNextPage && result.mangas.isNotEmpty()
            catalog.loadedAt = System.currentTimeMillis()
            catalog.requested = catalog.page
            // Le prime righe le carica la griglia; il resto si scarica in anticipo poco dopo.
            delay(700)
            // Solo le prossime 9: alcuni siti mandano copertine da diversi MB, non si spreca traffico.
            prefetchCovers(context, source, fresh.drop(if (first) 12 else 0).take(9).mapNotNull { it.thumbnail_url })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = errorText(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(nearEnd, loading, refreshing, error) {
        if (nearEnd && !loading && !refreshing && error == null && catalog.hasNext && items.isNotEmpty()) catalog.page++
    }
    val hasNext = catalog.hasNext
    val customCovers by remember { (context.applicationContext as SumikaApplication).library.customCovers() }
        .collectAsStateWithLifecycle(emptyMap())

    when {
        items.isEmpty() && loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = SumikaColors.accent)
        }
        items.isEmpty() && error != null -> Refreshable(refreshing, onRefresh = { again() }) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SourceProblem(error.orEmpty(), remember(source) { SiteLink.of(source) }, onRetry = { again() })
            }
        }
        items.isEmpty() && !hasNext -> Refreshable(refreshing, onRefresh = { refresh() }) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                EmptyState(stringResource(R.string.source_empty_title), stringResource(R.string.source_empty_body))
            }
        }
        else -> Refreshable(refreshing, onRefresh = { refresh() }, enabled = !loading) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = grid,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp),
        ) {
            if (pullCheck != null) item(key = "check", span = { GridItemSpan(maxLineSpan) }) { SiteCheckCard(pullCheck, onRetry = { refresh() }) }
            itemsIndexed(items, key = { _, m -> m.url }) { _, manga -> MangaCard(source, manga, customCovers[source.id to manga.url]) { onOpen(manga) } }
            if (loading || error != null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        if (rememberSiteCheck(error) != null) {
                            SiteCheckCard(error, onRetry = { again() })
                        } else if (error != null) {
                            Button(
                                onClick = { again() },
                                colors = ButtonDefaults.buttonColors(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent),
                            ) { Text(stringResource(R.string.update_retry)) }
                        } else {
                            CircularProgressIndicator(color = SumikaColors.accent)
                        }
                    }
                }
            }
        }
        }
    }
}

/** Copertina 2:3 con il titolo sotto, su due righe. */
@Composable
internal fun MangaCard(source: Source, manga: SManga, customCover: String? = null, onClick: () -> Unit) {
    val context = LocalContext.current
    val cover = resolveEffectiveCover(customCover, manga.thumbnail_url)
    val stamp = localCoverStamp(cover)
    val request = remember(cover, stamp) { coverRequest(context, source, cover) }
    Column(Modifier.clickable(onClick = onClick)) {
        AsyncImage(
            model = request,
            contentDescription = manga.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp))
                .background(SumikaColors.cardSurface),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            manga.title,
            color = SumikaColors.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 16.sp,
        )
    }
}

/** Searches run at most four at a time across sources, so a big extension list does not flood the network. */
private val globalSearchLimit = kotlinx.coroutines.sync.Semaphore(4)

/** One source in a search across all sources: its name, then the first results in a row. */
@Composable
private fun GlobalSearchRow(source: Source, query: String, onOpenSource: () -> Unit, onOpen: (SManga) -> Unit) {
    var attempt by remember(source.id, query) { mutableIntStateOf(0) }
    val result by androidx.compose.runtime.produceState<Result<List<SManga>>?>(null, source.id, query, attempt) {
        value = null
        value = try {
            val filters = (source as? CatalogueSource)?.safeFilters() ?: FilterList()
            val page = globalSearchLimit.withPermit { withContext(Dispatchers.IO) { source.getSearchManga(1, query, filters) } }
            Result.success(page.mangas)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        NavigationRow(
            leading = { io.github.cascodombra.sumika.ui.common.SourceIcon((LocalContext.current.applicationContext as io.github.cascodombra.sumika.SumikaApplication).extensions.iconOf(source.id)) },
            title = source.name,
            subtitle = when {
                result == null -> stringResource(R.string.global_searching)
                result!!.isFailure -> stringResource(R.string.global_failed)
                else -> androidx.compose.ui.res.pluralStringResource(R.plurals.global_count, result!!.getOrThrow().size, result!!.getOrThrow().size)
            },
            onClick = onOpenSource,
        )
        SiteCheckCard(result?.exceptionOrNull()?.let { errorText(it) }, onRetry = { attempt++ }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        val list = result?.getOrNull().orEmpty()
        if (list.isNotEmpty()) {
            val context = LocalContext.current
            val customCovers by remember { (context.applicationContext as SumikaApplication).library.customCovers() }
                .collectAsStateWithLifecycle(emptyMap())
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                items(list.take(12), key = { it.url }) { manga ->
                    Box(Modifier.width(108.dp)) { MangaCard(source, manga, customCovers[source.id to manga.url]) { onOpen(manga) } }
                }
            }
        }
    }
}
