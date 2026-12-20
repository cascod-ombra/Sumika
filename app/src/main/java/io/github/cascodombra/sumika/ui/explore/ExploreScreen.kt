package io.github.cascodombra.sumika.ui.explore

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Public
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
import androidx.compose.ui.graphics.Color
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
import eu.kanade.tachiyomi.source.Source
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
import io.github.cascodombra.sumika.designsystem.components.SectionTitle
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.extension.Extension
import io.github.cascodombra.sumika.image.coverRequest
import io.github.cascodombra.sumika.image.prefetchCovers
import io.github.cascodombra.sumika.ui.SearchPill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Esplora: le sorgenti delle estensioni caricate; toccandone una si sfoglia il suo catalogo. */
@Composable
fun ExploreScreen(onOpenExtensions: () -> Unit, onOpenManga: (Source, SManga) -> Unit) {
    val manager = (LocalContext.current.applicationContext as SumikaApplication).extensions
    val extensions by manager.extensions.collectAsStateWithLifecycle()
    var openId by rememberSaveable { mutableStateOf<Long?>(null) }
    val device = LocalConfiguration.current.locales[0].language
    val sources = remember(extensions, device) {
        // Un'estensione multilingua (es. MangaDex) crea una sorgente per lingua: di quelle si mostrano
        // solo la lingua del telefono e "Multi". Le estensioni di una sola lingua si vedono sempre.
        extensions.filterIsInstance<Extension.Loaded>().flatMap { ext ->
            val langs = ext.sources.map { it.lang() }.toSet()
            if (langs.size <= 1) ext.sources else ext.sources.filter { it.lang() == device || it.lang() == "all" }
        }.sortedWith(compareBy({ it.name.lowercase() }, { it.lang() }))
    }

    val open = openId?.let { id -> sources.firstOrNull { it.id == id } }
    if (open != null) {
        BackHandler { openId = null }
        SourceBrowser(open, onBack = { openId = null }, onOpen = { onOpenManga(open, it) })
        return
    }

    LazyColumn(contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        item { ScreenHeader(stringResource(R.string.tab_explore)) }
        item { SearchPill(stringResource(R.string.explore_search_hint)) }
        item { SectionTitle(stringResource(R.string.explore_sources)) }
        if (sources.isEmpty()) {
            item {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    EmptyState(
                        title = stringResource(R.string.explore_empty_title),
                        body = stringResource(R.string.explore_empty_body),
                        icon = Icons.Outlined.Extension,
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
            items(sources, key = { it.id }) { source ->
                NavigationRow(Icons.Outlined.Public, source.name, languageName(source.lang())) { openId = source.id }
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun Source.lang(): String = (this as? eu.kanade.tachiyomi.source.CatalogueSource)?.lang ?: language

private fun languageName(code: String): String = when (code) {
    "all", "mul" -> "Multi"
    "", "und", "other" -> "—"
    else -> java.util.Locale.forLanguageTag(code).let { it.getDisplayLanguage(it).replaceFirstChar(Char::uppercase) }
}

private enum class Listing(val label: Int) { POPULAR(R.string.source_popular), LATEST(R.string.source_latest) }

/** Catalogo di una sorgente: Popolari o Recenti, a griglia, con le pagine successive caricate scorrendo. */
@Composable
private fun SourceBrowser(source: Source, onBack: () -> Unit, onOpen: (SManga) -> Unit) {
    var listing by rememberSaveable(source.id) { mutableStateOf(Listing.POPULAR) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        PageHeader(source.name, stringResource(R.string.back), onBack)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 10.dp)) {
            items(Listing.entries.filter { it != Listing.LATEST || source.supportsLatest }) { l ->
                PillChip(stringResource(l.label), selected = l == listing) { listing = l }
            }
        }
        key(source.id, listing) { MangaGrid(source, listing, onOpen) }
    }
}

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
private fun MangaGrid(source: Source, listing: Listing, onOpen: (SManga) -> Unit) {
    val context = LocalContext.current
    val catalog = remember(source.id, listing) {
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

    LaunchedEffect(catalog.page, retry) {
        if (!catalog.hasNext) return@LaunchedEffect
        // Pagina già in memoria (ritorno alla sorgente): niente da scaricare.
        if (catalog.requested >= catalog.page) return@LaunchedEffect
        loading = true
        error = null
        try {
            val result: MangasPage = withContext(Dispatchers.IO) {
                when (listing) {
                    Listing.POPULAR -> source.getPopularManga(catalog.page)
                    Listing.LATEST -> source.getLatestUpdates(catalog.page)
                }
            }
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
            error = generateSequence(e) { it.cause }.last().let { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
        } finally {
            loading = false
        }
    }
    LaunchedEffect(nearEnd, loading, error) {
        if (nearEnd && !loading && error == null && catalog.hasNext && items.isNotEmpty()) catalog.page++
    }
    val hasNext = catalog.hasNext

    when {
        items.isEmpty() && loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = SumikaColors.accent)
        }
        items.isEmpty() && error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            EmptyState(stringResource(R.string.source_error_title), error.orEmpty(), icon = Icons.Outlined.CloudOff)
            Button(
                onClick = { retry++ },
                colors = ButtonDefaults.buttonColors(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent),
            ) { Text(stringResource(R.string.update_retry)) }
        }
        items.isEmpty() && !hasNext -> EmptyState(stringResource(R.string.source_empty_title), stringResource(R.string.source_empty_body))
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = grid,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp),
        ) {
            itemsIndexed(items, key = { _, m -> m.url }) { _, manga -> MangaCard(source, manga) { onOpen(manga) } }
            if (loading || error != null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        if (error != null) {
                            Button(
                                onClick = { retry++ },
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

/** Copertina 2:3 con il titolo sotto, su due righe. */
@Composable
private fun MangaCard(source: Source, manga: SManga, onClick: () -> Unit) {
    val context = LocalContext.current
    val request = remember(manga.thumbnail_url) { coverRequest(context, source, manga.thumbnail_url) }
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
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 16.sp,
        )
    }
}
