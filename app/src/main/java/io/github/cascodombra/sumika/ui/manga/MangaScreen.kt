package io.github.cascodombra.sumika.ui.manga

import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.IconButton
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.foundation.clickable
import io.github.cascodombra.sumika.download.DownloadItem
import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.ui.common.ListAction
import io.github.cascodombra.sumika.ui.common.DetailHeader
import io.github.cascodombra.sumika.ui.common.HeaderLine
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Public
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.alpha
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.network.httpHeaders
import coil3.toBitmap
import eu.kanade.tachiyomi.source.model.SManga
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.ui.explore.safeFilters
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.MangaEntity
import io.github.cascodombra.sumika.data.MissingSourceException
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.designsystem.theme.onColorFor
import io.github.cascodombra.sumika.designsystem.theme.tuneCoverColor
import io.github.cascodombra.sumika.image.coverRequest
import io.github.cascodombra.sumika.image.sourceHeaders
import io.github.cascodombra.sumika.ui.format.TimeFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Dopo quanto la pagina riscarica da sola dettagli e capitoli. */
private const val REFRESH_AFTER_MS = 6 * 3600 * 1000L
private const val SCORES_AFTER_MS = 7 * 24 * 3600 * 1000L

/**
 * Pagina di una serie, come le pagine artista di Hybris: copertina a tutta larghezza che sfuma nel
 * nero, titolo sopra, bottone tondo per leggere. Con "Colori dalle copertine" acceso, l'accento di
 * questa pagina viene dalla copertina.
 */
@Composable
fun MangaScreen(
    mangaId: Long,
    onBack: () -> Unit,
    onRead: (Long) -> Unit,
    onOpenManga: (Long) -> Unit = {},
    onGlobalSearch: (String) -> Unit = {},
    onTag: (Long, String) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val missingSource = stringResource(R.string.manga_missing_source)
    val library = app.library
    val scope = rememberCoroutineScope()
    val manga by remember(mangaId) { library.manga(mangaId) }.collectAsStateWithLifecycle(null)
    val chapters by remember(mangaId) { library.chapters(mangaId) }.collectAsStateWithLifecycle(emptyList())
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var newestFirst by rememberSaveable { mutableStateOf(true) }
    val m = manga ?: return Box(Modifier.fillMaxSize().background(SumikaColors.background))
    val source = remember(m.source) { library.source(m.source) }

    LaunchedEffect(mangaId, refreshTick) {
        val current = library.mangaOnce(mangaId) ?: return@LaunchedEffect
        val stale = System.currentTimeMillis() - current.lastRefresh > REFRESH_AFTER_MS
        if (refreshTick == 0 && current.initialized && !stale && library.chaptersOnce(mangaId).isNotEmpty()) return@LaunchedEffect
        refreshing = true
        error = null
        try {
            library.refresh(mangaId)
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

    // Colore della copertina: calcolato una volta e salvato.
    LaunchedEffect(m.thumbnailUrl, m.coverColorDone) {
        if (m.coverColorDone || m.thumbnailUrl.isNullOrBlank()) return@LaunchedEffect
        val color = runCatching {
            val request = ImageRequest.Builder(context).data(m.thumbnailUrl).httpHeaders(sourceHeaders(source))
                .size(160).allowHardware(false).build()
            val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@runCatching null
            withContext(Dispatchers.Default) {
                val palette = Palette.from(result.image.toBitmap()).generate()
                val swatch = palette.vibrantSwatch ?: palette.lightVibrantSwatch ?: palette.darkVibrantSwatch
                    ?: palette.mutedSwatch ?: palette.dominantSwatch
                swatch?.rgb?.let { tuneCoverColor(it) }
            }
        }.getOrNull()
        library.setCoverColor(mangaId, color?.toArgb())
    }

    // Voti AniList e MyAnimeList, al massimo una volta alla settimana.
    LaunchedEffect(m.id, m.initialized) {
        if (!m.initialized || System.currentTimeMillis() - m.scoresAt < SCORES_AFTER_MS) return@LaunchedEffect
        runCatching { app.scores.find(m.title) }.onSuccess { library.saveScores(mangaId, it, SCORES_AFTER_MS, 3 * 3600 * 1000L) }
    }

    val target = m.coverColor?.takeIf { ThemeState.coverColors }?.let { Color(it) } ?: SumikaColors.accent
    val accent by animateColorAsState(target, label = "coverAccent")
    val onAccent = onColorFor(accent)
    val ordered = if (newestFirst) chapters else chapters.asReversed()
    val volumes = remember(ordered) { io.github.cascodombra.sumika.data.Volumes.group(ordered) { it.name } }
    var byVolume by remember { mutableStateOf(io.github.cascodombra.sumika.AppPrefs.chaptersByVolume(context)) }
    val openVolumes = remember(m.id) { androidx.compose.runtime.mutableStateListOf<String>() }
    val closedVolumes = remember(m.id) { androidx.compose.runtime.mutableStateListOf<String>() }
    val continueWith = remember(chapters) { continueChapter(chapters) }
    val downloads = app.downloads
    val isLocal = m.source == io.github.cascodombra.sumika.local.LocalSource.ID
    val downloaded by downloads.downloaded.collectAsStateWithLifecycle()
    val queue by downloads.queue.collectAsStateWithLifecycle()
    val queued = remember(queue) { queue.associateBy { it.chapterId } }
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(emptyList())
    var pickCategories by remember { mutableStateOf(false) }
    var migrating by remember { mutableStateOf(false) }
    fun download(list: List<ChapterEntity>) = downloads.enqueue(
        list.map { DownloadItem(it.id, m.id, m.title, it.name) },
    )
    // Multiple selection: a long press starts it, back or ✕ ends it.
    var selecting by remember(mangaId) { mutableStateOf(false) }
    val selected = remember(mangaId) { androidx.compose.runtime.mutableStateListOf<Long>() }
    fun endSelection() { selecting = false; selected.clear() }
    androidx.activity.compose.BackHandler(selecting) { endSelection() }
    val res = context.resources

    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.fillMaxSize().background(SumikaColors.background),
        contentPadding = PaddingValues(bottom = LocalBarInset.current + if (selecting) 170.dp else 24.dp),
    ) {
        item {
            Header(
                m, source, source?.name ?: stringResource(R.string.manga_missing_source_short),
                onBack, onRefresh = { refreshTick++ }, refreshing = refreshing, onGlobalSearch = { onGlobalSearch(m.title) },
            ) {
                SeriesMenu(
                    canMigrate = !isLocal,
                    webUrl = remember(m.url, source) {
                        (source as? eu.kanade.tachiyomi.source.online.HttpSource)?.let { s ->
                            runCatching { s.getMangaUrl(eu.kanade.tachiyomi.source.model.SManga.create().apply { url = m.url; title = m.title }) }.getOrNull()
                        }
                    },
                    title = m.title,
                    onMigrate = { migrating = true },
                    onCategories = if (m.favorite && categories.isNotEmpty()) ({ pickCategories = true }) else null,
                    onAllRead = { scope.launch { library.setRead(chapters.map { it.id }, true) } },
                    onAllUnread = { scope.launch { library.setRead(chapters.map { it.id }, false) } },
                    onClearHistory = { scope.launch { library.clearHistory(m.id) } },
                )
            }
        }
        item {
            InfoRow(
                manga = m,
                accent = accent,
                onAccent = onAccent,
                continueWith = continueWith,
                onFavorite = {
                    scope.launch {
                        library.setFavorite(m.id, !m.favorite)
                        // Adding to the library with categories defined: ask which ones.
                        if (!m.favorite && categories.isNotEmpty()) pickCategories = true
                    }
                },
                onRead = { continueWith?.let { onRead(it.id) } },
            )
        }
        item { io.github.cascodombra.sumika.tracking.TrackingButton(m.id, "manga", m.title) }
        if (!m.description.isNullOrBlank()) item { Description(m.description) }
        if (m.genreList.isNotEmpty()) item { Genres(m.genreList) { onTag(m.source, it) } }
        item {
            ChaptersHeader(
                count = chapters.size,
                newestFirst = newestFirst,
                onSort = { newestFirst = !newestFirst },
                byVolume = if (volumes != null) byVolume else null,
                onByVolume = { byVolume = it; io.github.cascodombra.sumika.AppPrefs.setChaptersByVolume(context, it) },
                onDownloadUnread = if (isLocal) null else ({ download(chapters.filter { !it.read }.asReversed()) }),
            )
        }
        when {
            chapters.isEmpty() && refreshing -> item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = accent)
                }
            }
            chapters.isEmpty() && error != null -> item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    EmptyState(stringResource(R.string.source_error_title), error.orEmpty(), icon = Icons.Outlined.CloudOff)
                    TextButton(onClick = { refreshTick++ }) {
                        Text(stringResource(R.string.update_retry), color = accent, fontWeight = FontWeight.Bold)
                    }
                }
            }
            chapters.isEmpty() -> item {
                EmptyState(stringResource(R.string.manga_no_chapters_title), stringResource(R.string.manga_no_chapters_body))
            }
            else -> {
                if (error != null) item {
                    Text(
                        stringResource(R.string.manga_refresh_failed, error.orEmpty()),
                        color = SumikaColors.textSecondary, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                val chapterRow: @Composable (ChapterEntity) -> Unit = { chapter ->
                    val state = when {
                        chapter.id in downloaded -> ChapterDownload.Done
                        queued[chapter.id] != null -> queued[chapter.id]!!.let { ChapterDownload.Queued(it.done, it.total, it.error) }
                        else -> ChapterDownload.None
                    }
                    ChapterRow(
                        chapter = chapter,
                        accent = accent,
                        onAccent = onAccent,
                        current = chapter.id == continueWith?.id,
                        selecting = selecting,
                        selected = chapter.id in selected,
                        onClick = {
                            if (!selecting) onRead(chapter.id)
                            else if (chapter.id in selected) selected.remove(chapter.id) else selected.add(chapter.id)
                        },
                        onLongClick = {
                            if (!selecting) { selecting = true; selected.clear() }
                            if (chapter.id !in selected) selected.add(chapter.id)
                        },
                        download = if (isLocal) null else state,
                        menu = buildList {
                            if (chapter.read) add(ListAction(Icons.Outlined.RemoveDone, res.getString(R.string.chapter_mark_unread)) { scope.launch { library.setRead(listOf(chapter.id), false) } })
                            else add(ListAction(Icons.Outlined.Done, res.getString(R.string.chapter_mark_read)) { scope.launch { library.setRead(listOf(chapter.id), true) } })
                            // Chapters come newest first: the ones after this are the earlier ones.
                            val earlier = chapters.dropWhile { it.id != chapter.id }.drop(1)
                            if (earlier.isNotEmpty()) add(ListAction(Icons.Outlined.DoneAll, res.getString(R.string.chapter_mark_previous_read)) { scope.launch { library.setRead(earlier.map { it.id }, true) } })
                            if (!isLocal) add(
                                when (state) {
                                    ChapterDownload.Done -> ListAction(Icons.Outlined.Delete, res.getString(R.string.download_delete)) { downloads.delete(m.id, chapter.id) }
                                    is ChapterDownload.Queued -> ListAction(Icons.Outlined.Close, res.getString(R.string.download_cancel)) { downloads.cancel(chapter.id) }
                                    ChapterDownload.None -> ListAction(Icons.Rounded.Download, res.getString(R.string.manga_download)) { download(listOf(chapter)) }
                                },
                            )
                        },
                    )
                }
                if (byVolume && volumes != null) {
                    volumes.forEach { (vol, list) ->
                        val gid = vol ?: "-"
                        val open = gid in openVolumes || list.any { it.id == continueWith?.id } && gid !in closedVolumes
                        item(key = "vol-$gid") {
                            VolumeHeader(vol, list.size, list.count { it.read }, open) {
                                if (open) { openVolumes.remove(gid); closedVolumes.add(gid) } else { openVolumes.add(gid); closedVolumes.remove(gid) }
                            }
                        }
                        if (open) items(list, key = { it.id }) { chapterRow(it) }
                    }
                } else {
                    items(ordered, key = { it.id }) { chapterRow(it) }
                }
            }
        }
    }
    io.github.cascodombra.sumika.ui.common.SelectionBar(
        visible = selecting,
        count = selected.size,
        allSelected = chapters.isNotEmpty() && selected.size == chapters.size,
        accent = accent,
        onToggleAll = { if (selected.size == chapters.size) selected.clear() else { selected.clear(); selected.addAll(chapters.map { it.id }) } },
        onClose = { endSelection() },
        actions = buildList {
            val picked = { chapters.filter { it.id in selected } }
            if (!isLocal) add(ListAction(Icons.Rounded.Download, stringResource(R.string.manga_download)) {
                download(picked().filter { it.id !in downloaded && queued[it.id] == null }.asReversed()); endSelection()
            })
            add(ListAction(Icons.Outlined.DoneAll, stringResource(R.string.selection_read)) { val ids = selected.toList(); scope.launch { library.setRead(ids, true) }; endSelection() })
            add(ListAction(Icons.Outlined.RemoveDone, stringResource(R.string.selection_unread)) { val ids = selected.toList(); scope.launch { library.setRead(ids, false) }; endSelection() })
        },
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBarInset.current + 8.dp),
    )
    }
    if (pickCategories) CategoryDialog(m.id) { pickCategories = false }
    if (migrating) {
        val extensions by app.extensions.extensions.collectAsStateWithLifecycle()
        val device = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language
        val targets = remember(extensions) {
            val loaded = extensions.filterIsInstance<io.github.cascodombra.sumika.extension.Extension.Loaded>()
            val langs = io.github.cascodombra.sumika.ui.common.SourceLanguages.enabled(
                io.github.cascodombra.sumika.ui.common.SourceLanguages.saved(context, false), device,
                loaded.map { e -> e.sources.mapNotNull { (it as? eu.kanade.tachiyomi.source.CatalogueSource)?.lang }.toSet() },
            )
            loaded.flatMap { it.sources }.filterIsInstance<eu.kanade.tachiyomi.source.CatalogueSource>()
                .filter { it.id != m.source && it.lang in langs }.sortedBy { it.name.lowercase() }
        }
        io.github.cascodombra.sumika.ui.common.MigrateScreen(
            title = m.title,
            fromSource = source?.name ?: stringResource(R.string.manga_missing_source_short),
            sources = targets,
            sourceId = { it.id },
            sourceName = { s -> if (targets.count { it.name == s.name } > 1) "${s.name} (${s.lang.uppercase()})" else s.name },
            search = { s, q -> kotlinx.coroutines.withContext(Dispatchers.IO) { s.getSearchManga(1, q, s.safeFilters()).mangas } },
            resultKey = { it.url },
            resultTitle = { it.title },
            card = { s, t, click -> io.github.cascodombra.sumika.ui.explore.MangaCard(s, t, click) },
            withCategories = true,
            migrate = { s, t, o -> library.migrate(m.id, s, t, o) },
            onDone = { newId -> migrating = false; onOpenManga(newId) },
            onDismiss = { migrating = false },
        )
    }
}

/** The ⋮ menu of a series page. */
@Composable
private fun SeriesMenu(
    canMigrate: Boolean,
    webUrl: String?,
    title: String,
    onMigrate: () -> Unit,
    onCategories: (() -> Unit)?,
    onAllRead: () -> Unit,
    onAllUnread: () -> Unit,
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
            if (canMigrate) item(R.string.migrate_title, Icons.Outlined.SwapHoriz, onMigrate)
            onCategories?.let { item(R.string.library_categories, Icons.Outlined.Category, it) }
            item(R.string.series_mark_all_read, Icons.Outlined.DoneAll, onAllRead)
            item(R.string.series_mark_all_unread, Icons.Outlined.RemoveDone, onAllUnread)
            item(R.string.series_clear_history, Icons.Outlined.History, onClearHistory)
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
internal fun CategoryDialog(mangaId: Long, onDismiss: () -> Unit) {
    val library = (LocalContext.current.applicationContext as SumikaApplication).library
    val scope = rememberCoroutineScope()
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(emptyList())
    val chosen = remember { mutableStateListOf<Long>() }
    LaunchedEffect(mangaId) { chosen.clear(); chosen.addAll(library.categoriesOf(mangaId)) }
    GlassDialog(
        onDismissRequest = onDismiss,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.categories_pick), color = SumikaColors.textPrimary) },
        text = {
            Column {
                categories.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().clickable { if (c.id in chosen) chosen.remove(c.id) else chosen.add(c.id) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = c.id in chosen,
                            onCheckedChange = { if (it) chosen.add(c.id) else chosen.remove(c.id) },
                            colors = CheckboxDefaults.colors(checkedColor = SumikaColors.accent, checkmarkColor = SumikaColors.onAccent),
                        )
                        Text(c.name, color = SumikaColors.textPrimary)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { scope.launch { library.setCategories(mangaId, chosen.toList()); onDismiss() } }) {
                Text(stringResource(R.string.ok), color = SumikaColors.accent)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) } },
    )
}

/** Download state of one chapter, for the icon at the end of its row. */
sealed interface ChapterDownload {
    data object None : ChapterDownload
    data class Queued(val done: Int, val total: Int, val error: String?) : ChapterDownload
    data object Done : ChapterDownload
}

/**
 * Capitolo da cui riprendere: l'ultimo aperto se non è finito, altrimenti il primo non letto dopo
 * di lui; senza letture, il primo non letto (o il primo in assoluto).
 */
internal fun continueChapter(chapters: List<ChapterEntity>): ChapterEntity? {
    if (chapters.isEmpty()) return null
    val reading = chapters.asReversed()
    val last = reading.filter { it.lastReadAt > 0 }.maxByOrNull { it.lastReadAt }
    if (last != null) {
        if (!last.read) return last
        val i = reading.indexOf(last)
        return reading.drop(i + 1).firstOrNull { !it.read } ?: last
    }
    return reading.firstOrNull { !it.read } ?: reading.first()
}

@Composable
private fun Header(
    manga: MangaEntity,
    source: eu.kanade.tachiyomi.source.Source?,
    sourceName: String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    refreshing: Boolean,
    onGlobalSearch: () -> Unit,
    menu: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val res = context.resources
    val request = remember(manga.thumbnailUrl) { coverRequest(context, source, manga.thumbnailUrl) }
    val status = statusLabel(manga.status)
    val lines = buildList {
        add(HeaderLine(statusIcon(manga.status), listOfNotNull(status, sourceName).joinToString(" · ")))
        if (manga.readMillis > 0) add(HeaderLine(Icons.Outlined.Schedule, res.getString(R.string.manga_read_time, TimeFormat.duration(res, manga.readMillis), TimeFormat.ago(res, manga.lastReadAt))))
    }
    DetailHeader(manga.title, cover = request, backdrop = request, lines = lines, onGlobalSearch = onGlobalSearch) {
        Row(Modifier.fillMaxWidth().padding(4.dp)) {
            CircleButton(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), onBack)
            Spacer(Modifier.weight(1f))
            if (refreshing) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                }
            } else {
                CircleButton(Icons.Outlined.Refresh, stringResource(R.string.manga_refresh), onRefresh)
            }
            Spacer(Modifier.width(6.dp))
            menu()
        }
    }
}

/** Icon for a publishing status, shown before it in the header. */
internal fun statusIcon(status: Int): androidx.compose.ui.graphics.vector.ImageVector = when (status) {
    SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> Icons.Outlined.DoneAll
    SManga.ONGOING -> Icons.Outlined.Autorenew
    SManga.ON_HIATUS -> Icons.Outlined.PauseCircleOutline
    SManga.CANCELLED, SManga.DROPPED -> Icons.Outlined.Block
    else -> Icons.Outlined.Public
}

@Composable
private fun CircleButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.45f))) {
        Icon(icon, label, tint = Color.White)
    }
}

@Composable
private fun InfoRow(
    manga: MangaEntity,
    accent: Color,
    onAccent: Color,
    continueWith: ChapterEntity?,
    onFavorite: () -> Unit,
    onRead: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val by = listOfNotNull(manga.author, manga.artist?.takeIf { it != manga.author }).joinToString(" · ")
        if (by.isNotBlank()) Text(by, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
        Scores(manga)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .border(1.dp, if (manga.favorite) accent else SumikaColors.textSecondary, RoundedCornerShape(50))
                        .clickable(onClick = onFavorite)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (manga.favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = null,
                        tint = if (manga.favorite) accent else SumikaColors.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(if (manga.favorite) R.string.manga_in_library else R.string.manga_add_library),
                        color = if (manga.favorite) accent else SumikaColors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (continueWith != null) {
                    Spacer(Modifier.height(8.dp))
                    val label = if (continueWith.lastReadAt > 0 && !continueWith.read) R.string.manga_continue else R.string.manga_start
                    Text(
                        stringResource(label, continueWith.name),
                        color = SumikaColors.textSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Box(
                Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(if (continueWith != null) accent else SumikaColors.elevatedSurface)
                    .clickable(enabled = continueWith != null, onClick = onRead),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Outlined.MenuBook, stringResource(R.string.manga_read), tint = onAccent, modifier = Modifier.size(28.dp))
            }
        }
    }
}

/** Voti AniList e MyAnimeList, come IMDb nelle app di film; toccandoli si apre la scheda. */
@Composable
private fun Scores(manga: MangaEntity) {
    val context = LocalContext.current
    if (manga.anilistScore == null && manga.malScore == null) return
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        manga.malScore?.let { score ->
            ScoreChip("MAL", String.format(java.util.Locale.ENGLISH, "%.2f", score), Color(0xFF6C8CD5)) {
                manga.malId?.let { context.open("https://myanimelist.net/manga/$it") }
            }
        }
        manga.anilistScore?.let { score ->
            ScoreChip("AniList", "$score%", Color(0xFF3DB4F2)) {
                manga.anilistId?.let { context.open("https://anilist.co/manga/$it") }
            }
        }
    }
}

private fun android.content.Context.open(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
private fun ScoreChip(name: String, value: String, color: Color, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(SumikaColors.cardSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, color = color, fontSize = 12.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.width(6.dp))
        Text(value, color = SumikaColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Description(text: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Text(
        text.trim(),
        color = SumikaColors.textSecondary,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        maxLines = if (expanded) Int.MAX_VALUE else 4,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable { expanded = !expanded }
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Genres(genres: List<String>, onClick: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        genres.forEach { g ->
            Text(
                g,
                color = SumikaColors.textPrimary,
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(SumikaColors.cardSurface)
                    .clickable { onClick(g) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun ChaptersHeader(count: Int, newestFirst: Boolean, onSort: () -> Unit, byVolume: Boolean?, onByVolume: (Boolean) -> Unit, onDownloadUnread: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 18.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            pluralStringResource(R.plurals.manga_chapters, count, count),
            color = SumikaColors.textPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        if (byVolume != null) IconButton(onClick = { onByVolume(!byVolume) }) {
            Icon(
                if (byVolume) Icons.AutoMirrored.Outlined.List else Icons.Outlined.CollectionsBookmark,
                stringResource(if (byVolume) R.string.manga_view_chapters else R.string.manga_view_volumes),
                tint = if (byVolume) SumikaColors.accent else SumikaColors.textSecondary,
            )
        }
        if (onDownloadUnread != null) IconButton(onClick = onDownloadUnread) {
            Icon(Icons.Rounded.Download, stringResource(R.string.manga_download_unread), tint = SumikaColors.textSecondary)
        }
        TextButton(onClick = onSort) {
            Icon(Icons.Outlined.SwapVert, null, tint = SumikaColors.textSecondary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(if (newestFirst) R.string.manga_sort_newest else R.string.manga_sort_oldest),
                color = SumikaColors.textSecondary,
                fontSize = 13.sp,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChapterRow(
    chapter: ChapterEntity,
    accent: Color,
    onAccent: Color,
    current: Boolean,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    download: ChapterDownload?,
    menu: List<ListAction>,
) {
    val res = LocalContext.current.resources
    val haptic = LocalHapticFeedback.current
    val details = buildList {
        if (chapter.dateUpload > 0) add(TimeFormat.date(chapter.dateUpload))
        chapter.scanlator?.let { add(it) }
        if (!chapter.read && chapter.lastPage > 0 && chapter.pageCount > 0) {
            add(res.getString(R.string.manga_page_of, chapter.lastPage + 1, chapter.pageCount))
        }
        if (chapter.readMillis > 0) {
            add(res.getString(R.string.manga_chapter_read_time, TimeFormat.duration(res, chapter.readMillis), TimeFormat.ago(res, chapter.lastReadAt)))
        }
    }
    val bg by animateColorAsState(if (selected) accent.copy(alpha = 0.14f) else Color.Transparent, label = "selected")
    Row(
        Modifier
            .fillMaxWidth()
            .background(bg)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            )
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        io.github.cascodombra.sumika.ui.common.SelectTick(selecting, selected, accent, onAccent)
        Column(Modifier.weight(1f)) {
            Text(
                chapter.name,
                color = when {
                    current -> accent
                    chapter.read -> SumikaColors.textSecondary.copy(alpha = 0.7f)
                    else -> SumikaColors.textPrimary
                },
                fontSize = 15.sp,
                fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (details.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    details.joinToString(" · "),
                    color = SumikaColors.textSecondary.copy(alpha = if (chapter.read) 0.6f else 1f),
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (chapter.read) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Outlined.CheckCircle, stringResource(R.string.manga_read_mark), tint = SumikaColors.textSecondary, modifier = Modifier.size(18.dp))
        }
        if (download != null && download != ChapterDownload.None) {
            Spacer(Modifier.width(8.dp))
            DownloadState(download, accent)
        }
        // While selecting, the row menu steps aside: the bar below acts on the selection.
        androidx.compose.animation.AnimatedVisibility(!selecting, enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
            io.github.cascodombra.sumika.ui.common.RowMenu(menu)
        }
        if (selecting) Spacer(Modifier.width(12.dp))
    }
}

/** Download state next to a chapter: a ring while queued (filling with progress), a tick once downloaded. */
@Composable
private fun DownloadState(state: ChapterDownload, accent: Color) {
    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        when (state) {
            ChapterDownload.None -> Unit
            ChapterDownload.Done -> Icon(Icons.Rounded.DownloadDone, stringResource(R.string.manga_downloaded), tint = accent, modifier = Modifier.size(20.dp))
            is ChapterDownload.Queued -> if (state.error != null) {
                Icon(Icons.Outlined.ErrorOutline, state.error, tint = Color(0xFFFF6B7A), modifier = Modifier.size(22.dp))
            } else if (state.total > 0) {
                CircularProgressIndicator(
                    progress = { state.done / state.total.toFloat() },
                    color = accent, trackColor = SumikaColors.outline, strokeWidth = 2.5.dp, modifier = Modifier.size(18.dp),
                )
            } else {
                CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun statusLabel(status: Int): String? = when (status) {
    SManga.ONGOING -> stringResource(R.string.status_ongoing)
    SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> stringResource(R.string.status_completed)
    SManga.LICENSED -> stringResource(R.string.status_licensed)
    SManga.CANCELLED, SManga.DROPPED -> stringResource(R.string.status_cancelled)
    SManga.ON_HIATUS -> stringResource(R.string.status_hiatus)
    SManga.UPCOMING -> stringResource(R.string.status_upcoming)
    else -> null
}

/** A volume's row in the grouped list: number, chapters read, and an arrow to open or close it. */
@Composable
private fun VolumeHeader(volume: String?, count: Int, read: Int, open: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SumikaColors.cardSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (volume != null) stringResource(R.string.manga_volume, volume) else stringResource(R.string.manga_no_volume),
                color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            )
            Text(
                pluralStringResource(R.plurals.manga_chapters, count, count) + " · " + stringResource(R.string.manga_volume_read, read, count),
                color = if (read == count) SumikaColors.accent else SumikaColors.textSecondary, fontSize = 13.sp,
            )
        }
        Icon(
            if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            null, tint = SumikaColors.textSecondary,
        )
    }
}
