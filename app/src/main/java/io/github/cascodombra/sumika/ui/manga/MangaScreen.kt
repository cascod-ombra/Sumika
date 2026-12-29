package io.github.cascodombra.sumika.ui.manga

import io.github.cascodombra.sumika.data.info
import io.github.cascodombra.sumika.ui.site.SiteCheckCard
import io.github.cascodombra.sumika.ui.site.SiteLink
import io.github.cascodombra.sumika.ui.site.SourceProblem
import io.github.cascodombra.sumika.ui.site.rememberSiteCheck
import io.github.cascodombra.sumika.ui.common.Refreshable
import io.github.cascodombra.sumika.ui.common.steadyStatusBarHeight
import io.github.cascodombra.sumika.image.CoverColorEffect
import io.github.cascodombra.sumika.ui.common.TagChips
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import dev.chrisbanes.haze.rememberHazeState
import dev.chrisbanes.haze.hazeSource
import io.github.cascodombra.sumika.designsystem.components.GlassIconButton
import io.github.cascodombra.sumika.designsystem.components.GlassDropdownMenu
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.ui.common.CoveredSeries
import io.github.cascodombra.sumika.ui.common.DownloadState
import io.github.cascodombra.sumika.ui.common.SeriesCover
import io.github.cascodombra.sumika.ui.common.rememberSeriesCover
import io.github.cascodombra.sumika.ui.common.ItemDownload
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.toMutableStateList
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import io.github.cascodombra.sumika.download.DownloadItem
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.ui.common.ListAction
import io.github.cascodombra.sumika.ui.common.DetailHeader
import io.github.cascodombra.sumika.ui.common.HeaderLine
import androidx.compose.ui.draw.alpha
import eu.kanade.tachiyomi.source.model.SManga
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.ui.explore.safeFilters
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.MangaEntity
import io.github.cascodombra.sumika.data.MissingSourceException
import io.github.cascodombra.sumika.data.ScanlatorPriority
import io.github.cascodombra.sumika.data.availableScanlators
import io.github.cascodombra.sumika.data.dedupeChapters
import io.github.cascodombra.sumika.data.priorityRankMap
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.designsystem.theme.onColorFor
import io.github.cascodombra.sumika.image.coverRequest
import io.github.cascodombra.sumika.image.coverRequestBuilder
import io.github.cascodombra.sumika.image.effectiveCover
import io.github.cascodombra.sumika.image.localCoverStamp
import io.github.cascodombra.sumika.ui.common.ClearHistoryDialog
import io.github.cascodombra.sumika.ui.common.SeriesNoteCard
import io.github.cascodombra.sumika.ui.common.SeriesNoteDialog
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
    val emptySource = stringResource(R.string.refresh_empty_list)
    val library = app.library
    val scope = rememberCoroutineScope()
    val cover = rememberSeriesCover(mangaId) { library.hiddenSeries() }
    val manga by remember(mangaId) { library.manga(mangaId) }.collectAsStateWithLifecycle(null)
    val chapters by remember(mangaId) { library.chapters(mangaId) }.collectAsStateWithLifecycle(emptyList())
    val scanlatorPriorities by remember(mangaId) { library.scanlatorPriority(mangaId) }.collectAsStateWithLifecycle(emptyList())
    val initialSkipDuplicates = remember(mangaId) { AppPrefs.skipDuplicates(context, mangaId) }
    val skipDuplicates by remember(mangaId) { AppPrefs.skipDuplicatesFlow(context, mangaId) }.collectAsStateWithLifecycle(initialSkipDuplicates)
    val visibleChapters = remember(chapters, scanlatorPriorities, skipDuplicates) {
        dedupeChapters(chapters, priorityRankMap(scanlatorPriorities), skipDuplicates)
    }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var newestFirst by rememberSaveable { mutableStateOf(true) }
    val m = manga ?: return Box(Modifier.fillMaxSize().background(SumikaColors.background))
    val source = remember(m.source) { library.source(m.source) }
    val site = remember(source) { SiteLink.of(source) }
    val webUrl = remember(m.url, source) {
        (source as? eu.kanade.tachiyomi.source.online.HttpSource)?.let { s ->
            runCatching { s.getMangaUrl(eu.kanade.tachiyomi.source.model.SManga.create().apply { url = m.url; title = m.info().source.title }) }.getOrNull()
        }
    }

    LaunchedEffect(mangaId, refreshTick) {
        val current = library.mangaOnce(mangaId) ?: return@LaunchedEffect
        val stale = System.currentTimeMillis() - current.lastRefresh > REFRESH_AFTER_MS
        if (refreshTick == 0 && current.initialized && !stale && library.chaptersOnce(mangaId).isNotEmpty()) return@LaunchedEffect
        refreshing = true
        error = null
        try {
            library.refresh(mangaId)
            io.github.cascodombra.sumika.download.AutoDownload.manga(context, only = mangaId)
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

    // Colore della copertina: calcolato una volta e salvato.
    var coverVersion by remember(mangaId) { mutableIntStateOf(0) }
    val effective = remember(m.customCover, m.thumbnailUrl, coverVersion) { effectiveCover(m) }
    val coverStamp = remember(effective, coverVersion) { localCoverStamp(effective) }
    CoverColorEffect(effective, coverStamp, m.coverColorDone, { coverRequestBuilder(it, source, effective) }) { library.setCoverColor(mangaId, it) }

    // Voti AniList e MyAnimeList, al massimo una volta alla settimana.
    LaunchedEffect(m.id, m.initialized, m.title) {
        if (!m.initialized) return@LaunchedEffect
        val cached = System.currentTimeMillis() - m.scoresAt < SCORES_AFTER_MS
        if (cached && (m.malScore != null || m.malId == null || m.anilistId == null)) return@LaunchedEffect
        runCatching {
            if (cached && m.malId != null && m.anilistId != null) {
                val mean = app.scores.missingMean(m.malId, "MANGA") ?: return@LaunchedEffect
                io.github.cascodombra.sumika.data.Scores(m.anilistId, m.malId, m.anilistScore, mean)
            } else m.info().names.firstNotNullOfOrNull { app.scores.find(it, "MANGA") }
        }.onSuccess { if (it != null) library.saveScores(m.id, it, SCORES_AFTER_MS, 3 * 3600 * 1000L) }
    }

    val target = ThemeState.coverAccent(m.coverColor)
    val accent by animateColorAsState(target, label = "coverAccent")
    val onAccent = onColorFor(accent)
    // Goes back to every chapter by itself when the last bookmark is removed.
    var onlyBookmarked by remember(m.id) { mutableStateOf(false) }
    val hasBookmarks = remember(visibleChapters) { visibleChapters.any { it.bookmark } }
    val filtering = onlyBookmarked && hasBookmarks
    LaunchedEffect(hasBookmarks) { if (!hasBookmarks) onlyBookmarked = false }
    val shownChapters = remember(visibleChapters, filtering) { if (filtering) visibleChapters.filter { it.bookmark } else visibleChapters }
    val ordered = if (newestFirst) shownChapters else shownChapters.asReversed()
    val volumes = remember(ordered) { io.github.cascodombra.sumika.data.Volumes.group(ordered) { it.name } }
    var byVolume by remember { mutableStateOf(AppPrefs.chaptersByVolume(context)) }
    val openVolumes = remember(m.id) { androidx.compose.runtime.mutableStateListOf<String>() }
    val closedVolumes = remember(m.id) { androidx.compose.runtime.mutableStateListOf<String>() }
    val continueWith = remember(visibleChapters) { continueChapter(visibleChapters) }
    val downloads = app.downloads
    val isLocal = m.source == io.github.cascodombra.sumika.local.LocalSource.ID
    val downloaded by downloads.downloaded.collectAsStateWithLifecycle()
    val queue by downloads.queue.collectAsStateWithLifecycle()
    val queued = remember(queue) { queue.associateBy { it.chapterId } }
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(emptyList())
    var pickCategories by remember { mutableStateOf(false) }
    var editScanlators by remember { mutableStateOf(false) }
    var editNote by remember { mutableStateOf(false) }
    var editInfo by rememberSaveable { mutableStateOf(false) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var removing by remember(m.id) { mutableStateOf<io.github.cascodombra.sumika.download.SeriesFiles?>(null) }
    var migrating by remember { mutableStateOf(false) }
    val res = context.resources
    val pickCover = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                library.updateCustomCover(m.id, uri)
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
    if (cover != SeriesCover.NONE) return CoveredSeries(cover, onBack)
    fun download(list: List<ChapterEntity>) = downloads.enqueue(
        list.map { DownloadItem(it.id, m.id, m.title, it.name, sourceId = m.source) },
    )
    // Multiple selection: a long press starts it, back or ✕ ends it.
    var selecting by remember(mangaId) { mutableStateOf(false) }
    val selected = remember(mangaId) { androidx.compose.runtime.mutableStateListOf<Long>() }
    fun endSelection() { selecting = false; selected.clear() }
    LaunchedEffect(shownChapters) {
        if (selected.isNotEmpty()) {
            val ids = shownChapters.mapTo(HashSet(shownChapters.size)) { it.id }
            selected.removeAll { it !in ids }
            if (selected.isEmpty()) selecting = false
        }
    }
    androidx.activity.compose.BackHandler(selecting) { endSelection() }

    val listGlass = rememberHazeState()
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val openLabel = stringResource(if (continueWith != null && continueWith.lastReadAt > 0 && !continueWith.read) R.string.series_continue else R.string.series_start_reading)
    // Item 1 ends with the open button: once it has gone up, the same button floats at the bottom.
    val passed = io.github.cascodombra.sumika.ui.common.rememberPassed(list, 1, steadyStatusBarHeight())
    val floating = remember(mangaId) { androidx.compose.animation.core.MutableTransitionState(false) }
    floating.targetState = passed && !selecting && continueWith != null
    Box(Modifier.fillMaxSize()) {
    Refreshable(refreshing, onRefresh = { refreshTick++ }, enabled = !selecting, top = steadyStatusBarHeight()) {
    LazyColumn(
        Modifier.fillMaxSize().then(if (selecting || floating.currentState || floating.targetState) Modifier.hazeSource(listGlass) else Modifier).background(SumikaColors.background),
        state = list,
        contentPadding = PaddingValues(bottom = LocalBarInset.current + if (selecting) 170.dp else if (continueWith != null) io.github.cascodombra.sumika.ui.common.FloatingOpenSpace else 24.dp),
    ) {
        item {
            Header(
                m, source, source?.name ?: stringResource(R.string.manga_missing_source_short),
                effective, coverStamp,
                onBack, onRefresh = { refreshTick++ }, refreshing = refreshing, onGlobalSearch = { onGlobalSearch(m.info().source.title) },
            ) {
                SeriesMenu(
                    canMigrate = !isLocal,
                    hasCustomCover = !m.customCover.isNullOrBlank(),
                    webUrl = webUrl,
                    onOpenWeb = { webUrl?.let { (site ?: SiteLink(it, null)).page(it).open() } },
                    title = m.title,
                    onEditInfo = { editInfo = true },
                    onEditNote = { editNote = true },
                    onChangeCover = {
                        pickCover.launch(
                            androidx.activity.result.PickVisualMediaRequest(
                                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                            ),
                        )
                    },
                    onResetCover = { scope.launch { library.resetCustomCover(m.id); coverVersion++ } },
                    onMigrate = { migrating = true },
                    onCategories = if (m.favorite && categories.isNotEmpty()) ({ pickCategories = true }) else null,
                    autoDownload = if (m.favorite && !isLocal) m.autoDownload > 0 else null,
                    onAutoDownload = { on -> scope.launch { library.setAutoDownload(m.id, on) } },
                    onScanlatorPriority = { editScanlators = true },
                    onAllRead = { scope.launch { library.setRead(visibleChapters.map { it.id }, true) } },
                    onAllUnread = { scope.launch { library.setRead(visibleChapters.map { it.id }, false) } },
                    onClearHistory = { confirmClearHistory = true },
                )
            }
        }
        item {
            InfoRow(
                manga = m,
                accent = accent,
                onAccent = onAccent,
                continueWith = continueWith,
                openLabel = openLabel,
                onFavorite = {
                    scope.launch {
                        if (m.favorite) {
                            val files = withContext(Dispatchers.IO) { downloads.seriesFiles(m.id) }
                            if (files.count > 0) {
                                removing = files
                                return@launch
                            }
                        }
                        library.setFavorite(m.id, !m.favorite)
                        // Adding to the library with categories defined: ask which ones.
                        if (!m.favorite && categories.isNotEmpty()) pickCategories = true
                    }
                },
                onRead = { continueWith?.let { onRead(it.id) } },
            )
        }
        if (!m.description.isNullOrBlank()) item { Description(m.description) }
        if (!m.note.isNullOrBlank()) item { SeriesNoteCard(m.note, accent, onClick = { editNote = true }) }
        if (m.genreList.isNotEmpty()) item { TagChips(m.genreList) { onTag(m.source, it) } }
        item {
            ChaptersHeader(
                count = shownChapters.size,
                onlyBookmarked = if (hasBookmarks) filtering else null,
                onOnlyBookmarked = { onlyBookmarked = it },
                newestFirst = newestFirst,
                onSort = { newestFirst = !newestFirst },
                byVolume = if (volumes != null) byVolume else null,
                onByVolume = { byVolume = it; AppPrefs.setChaptersByVolume(context, it) },
                onDownloadUnread = if (isLocal) null else ({ download(shownChapters.filter { !it.read }.asReversed()) }),
            )
        }
        when {
            visibleChapters.isEmpty() && refreshing -> item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = accent)
                }
            }
            visibleChapters.isEmpty() && error != null -> item {
                SourceProblem(error.orEmpty(), webUrl?.let { site?.page(it) }, onRetry = { refreshTick++ }, accent, onAccent)
            }
            visibleChapters.isEmpty() -> item {
                EmptyState(stringResource(R.string.manga_no_chapters_title), stringResource(R.string.manga_no_chapters_body))
            }
            else -> {
                if (error != null) item {
                    if (rememberSiteCheck(error) != null) SiteCheckCard(error, { refreshTick++ }, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), accent, onAccent)
                    else Text(
                        stringResource(R.string.manga_refresh_failed, error.orEmpty()),
                        color = SumikaColors.textSecondary, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                val chapterRow: @Composable (ChapterEntity) -> Unit = { chapter ->
                    val state = when {
                        chapter.id in downloaded -> ItemDownload.Done
                        queued[chapter.id] != null -> queued[chapter.id]!!.let { ItemDownload.Queued(it.done, it.total, it.error, it.paused) }
                        else -> ItemDownload.None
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
                            if (chapter.read) add(ListAction(SumikaIcons.Undo, res.getString(R.string.chapter_mark_unread)) { scope.launch { library.setRead(listOf(chapter.id), false) } })
                            else add(ListAction(SumikaIcons.Done, res.getString(R.string.chapter_mark_read)) { scope.launch { library.setRead(listOf(chapter.id), true) } })
                            // Chapters come newest first: the ones after this are the earlier ones.
                            val earlier = visibleChapters.dropWhile { it.id != chapter.id }.drop(1)
                            if (earlier.isNotEmpty()) add(ListAction(SumikaIcons.DoneAll, res.getString(R.string.chapter_mark_previous_read)) { scope.launch { library.setRead(earlier.map { it.id }, true) } })
                            add(
                                ListAction(
                                    if (chapter.bookmark) SumikaIcons.BookmarkSolid else SumikaIcons.Bookmark,
                                    res.getString(if (chapter.bookmark) R.string.chapter_bookmark_remove else R.string.chapter_bookmark),
                                ) { scope.launch { library.setBookmark(listOf(chapter.id), !chapter.bookmark) } },
                            )
                            if (!isLocal) add(
                                when (state) {
                                    ItemDownload.Done -> ListAction(SumikaIcons.Delete, res.getString(R.string.download_delete)) { downloads.delete(m.id, chapter.id) }
                                    is ItemDownload.Queued -> ListAction(SumikaIcons.Close, res.getString(R.string.download_cancel)) { downloads.cancel(chapter.id) }
                                    ItemDownload.None -> ListAction(SumikaIcons.Download, res.getString(R.string.manga_download)) { download(listOf(chapter)) }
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
    }
    io.github.cascodombra.sumika.ui.common.StatusVeil(passed)
    io.github.cascodombra.sumika.ui.common.FloatingOpen(
        state = floating, glass = listGlass, icon = SumikaIcons.Book, label = openLabel, accent = accent,
        onClick = { continueWith?.let { onRead(it.id) } },
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBarInset.current + 8.dp),
    )
    io.github.cascodombra.sumika.ui.common.SelectionBar(
        glass = listGlass,
        visible = selecting,
        count = selected.size,
        allSelected = shownChapters.isNotEmpty() && selected.size == shownChapters.size,
        accent = accent,
        onToggleAll = { if (selected.size == shownChapters.size) selected.clear() else { selected.clear(); selected.addAll(shownChapters.map { it.id }) } },
        onClose = { endSelection() },
        actions = buildList {
            val picked = { shownChapters.filter { it.id in selected } }
            if (!isLocal) add(ListAction(SumikaIcons.Download, stringResource(R.string.manga_download)) {
                download(picked().filter { it.id !in downloaded }.asReversed()); endSelection()
            })
            add(ListAction(SumikaIcons.DoneAll, stringResource(R.string.selection_read)) { val ids = selected.toList(); scope.launch { library.setRead(ids, true) }; endSelection() })
            add(ListAction(SumikaIcons.Undo, stringResource(R.string.selection_unread)) { val ids = selected.toList(); scope.launch { library.setRead(ids, false) }; endSelection() })
            // Takes them off only when every selected chapter already has one.
            val marked = selected.isNotEmpty() && picked().all { it.bookmark }
            add(ListAction(if (marked) SumikaIcons.BookmarkSolid else SumikaIcons.Bookmark, stringResource(if (marked) R.string.chapter_bookmark_remove else R.string.chapter_bookmark)) {
                val ids = selected.toList(); scope.launch { library.setBookmark(ids, !marked) }; endSelection()
            })
        },
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBarInset.current + 8.dp),
    )
    }
    if (pickCategories) CategoryDialog(m.id) { pickCategories = false }
    if (editInfo) {
        io.github.cascodombra.sumika.ui.common.EditInfoDialog(m.info(), onDismiss = { editInfo = false }) { values, restored ->
            editInfo = false
            // Not tied to the page: leaving it at once must not lose what was just saved.
            app.appScope.launch { library.editInfo(m.id, values, restored) }
        }
    }
    if (editNote) {
        SeriesNoteDialog(
            initialNote = m.note,
            onDismiss = { editNote = false },
            onSave = { note ->
                editNote = false
                scope.launch { library.setNote(m.id, note) }
            },
            onDelete = {
                editNote = false
                scope.launch { library.setNote(m.id, null) }
            },
        )
    }
    removing?.let { files ->
        io.github.cascodombra.sumika.ui.common.RemoveFromLibraryDialog(files, isAnime = false, onDismiss = { removing = null }) { deleteFiles ->
            removing = null
            if (deleteFiles) downloads.deleteSeries(m.id)
            scope.launch { library.setFavorite(m.id, false) }
        }
    }
    if (confirmClearHistory) {
        ClearHistoryDialog(
            seriesTitle = m.title,
            isAnime = false,
            onDismiss = { confirmClearHistory = false },
            onConfirm = { markUnread ->
                confirmClearHistory = false
                scope.launch { library.clearHistory(m.id, markUnread) }
            },
        )
    }
    if (editScanlators) {
        ScanlatorPriorityDialog(
            mangaId = m.id,
            chapters = chapters,
            savedPriorities = scanlatorPriorities,
            initialSkipDuplicates = skipDuplicates,
            onDismiss = { editScanlators = false },
        )
    }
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
        val customCovers by remember { library.customCovers() }.collectAsStateWithLifecycle(emptyMap())
        io.github.cascodombra.sumika.ui.common.MigrateScreen(
            title = m.info().source.title,
            fromSource = source?.name ?: stringResource(R.string.manga_missing_source_short),
            sources = targets,
            sourceId = { it.id },
            sourceName = { s -> if (targets.count { it.name == s.name } > 1) "${s.name} (${s.lang.uppercase()})" else s.name },
            search = { s, q -> kotlinx.coroutines.withContext(Dispatchers.IO) { s.getSearchManga(1, q, s.safeFilters()).mangas } },
            resultKey = { it.url },
            resultTitle = { it.title },
            card = { s, t, click -> io.github.cascodombra.sumika.ui.explore.MangaCard(s, t, customCovers[s.id to t.url], click) },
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
    hasCustomCover: Boolean,
    webUrl: String?,
    onOpenWeb: () -> Unit,
    title: String,
    onEditInfo: () -> Unit,
    onEditNote: () -> Unit,
    onChangeCover: () -> Unit,
    onResetCover: () -> Unit,
    onMigrate: () -> Unit,
    onCategories: (() -> Unit)?,
    /** Null where it makes no sense: series out of the library or on the phone. */
    autoDownload: Boolean?,
    onAutoDownload: (Boolean) -> Unit,
    onScanlatorPriority: () -> Unit,
    onAllRead: () -> Unit,
    onAllUnread: () -> Unit,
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
            autoDownload?.let { io.github.cascodombra.sumika.ui.common.AutoDownloadMenuItem(R.string.auto_download_chapters, it, onAutoDownload) }
            item(R.string.series_info_edit, SumikaIcons.ListLines, onEditInfo)
            item(R.string.series_note_edit, SumikaIcons.Edit, onEditNote)
            item(R.string.series_cover_change, SumikaIcons.Image, onChangeCover)
            if (hasCustomCover) item(R.string.series_cover_reset, SumikaIcons.ImageOff, onResetCover)
            if (canMigrate) item(R.string.migrate_title, SumikaIcons.Migrate, onMigrate)
            onCategories?.let { item(R.string.library_categories, SumikaIcons.Tag, it) }
            item(R.string.scanlator_priority_title, SumikaIcons.People, onScanlatorPriority)
            item(R.string.series_mark_all_read, SumikaIcons.DoneAll, onAllRead)
            item(R.string.series_mark_all_unread, SumikaIcons.Undo, onAllUnread)
            item(R.string.series_clear_history, SumikaIcons.History, onClearHistory)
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
internal fun CategoryDialog(mangaId: Long, onDismiss: () -> Unit) {
    val library = (LocalContext.current.applicationContext as SumikaApplication).library
    val scope = rememberCoroutineScope()
    val categories by remember { library.categories() }.collectAsStateWithLifecycle(null)
    val chosen = remember { mutableStateListOf<Long>() }
    LaunchedEffect(mangaId) { chosen.clear(); chosen.addAll(library.categoriesOf(mangaId)) }
    io.github.cascodombra.sumika.ui.library.CategoryPickDialog(
        categories = categories?.map { it.id to it.name },
        chosen = chosen,
        onCreate = { scope.launch { chosen.add(library.addCategory(it)) } },
        onSave = { scope.launch { library.setCategories(mangaId, chosen.toList()); onDismiss() } },
        onDismiss = onDismiss,
    )
}

@Composable
private fun ScanlatorPriorityDialog(
    mangaId: Long,
    chapters: List<ChapterEntity>,
    savedPriorities: List<ScanlatorPriority>,
    initialSkipDuplicates: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val library = (context.applicationContext as SumikaApplication).library
    val scope = rememberCoroutineScope()
    val unknownLabel = stringResource(R.string.scanlator_unknown)
    var skipDuplicates by remember(mangaId) { mutableStateOf(initialSkipDuplicates) }
    val groups = remember(mangaId) {
        availableScanlators(chapters, savedPriorities).toMutableStateList()
    }
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.scanlator_priority_title), color = SumikaColors.textPrimary) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { skipDuplicates = !skipDuplicates }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.scanlator_skip_duplicates),
                            color = SumikaColors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            stringResource(R.string.scanlator_skip_duplicates_hint),
                            color = SumikaColors.textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = skipDuplicates,
                        onCheckedChange = { skipDuplicates = it },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = SumikaColors.accent,
                            checkedThumbColor = SumikaColors.onAccent,
                            uncheckedTrackColor = SumikaColors.textPrimary.copy(alpha = 0.14f),
                            uncheckedBorderColor = SumikaColors.textPrimary.copy(alpha = 0.45f),
                            uncheckedThumbColor = SumikaColors.textPrimary.copy(alpha = 0.85f),
                        ),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.scanlator_priority_hint),
                    color = SumikaColors.textSecondary,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                if (groups.isEmpty()) {
                    Text(
                        stringResource(R.string.scanlator_priority_empty),
                        color = SumikaColors.textSecondary,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(groups, key = { _, name -> name }) { index, name ->
                            val label = if (name.isEmpty()) unknownLabel else name
                            val canMoveUp = index > 0
                            val canMoveDown = index < groups.lastIndex
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(SumikaColors.textPrimary.copy(alpha = 0.06f))
                                    .border(1.dp, SumikaColors.textPrimary.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                                    .padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${index + 1}",
                                    color = if (skipDuplicates && index == 0) SumikaColors.accent else SumikaColors.textSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(24.dp),
                                )
                                Text(
                                    label,
                                    color = SumikaColors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    enabled = canMoveUp,
                                    onClick = {
                                        val prev = groups[index - 1]
                                        groups[index - 1] = groups[index]
                                        groups[index] = prev
                                    },
                                ) {
                                    Icon(
                                        SumikaIcons.Up,
                                        stringResource(R.string.scanlator_move_up),
                                        tint = if (canMoveUp) SumikaColors.textPrimary else SumikaColors.textSecondary.copy(alpha = 0.35f),
                                    )
                                }
                                IconButton(
                                    enabled = canMoveDown,
                                    onClick = {
                                        val next = groups[index + 1]
                                        groups[index + 1] = groups[index]
                                        groups[index] = next
                                    },
                                ) {
                                    Icon(
                                        SumikaIcons.Down,
                                        stringResource(R.string.scanlator_move_down),
                                        tint = if (canMoveDown) SumikaColors.textPrimary else SumikaColors.textSecondary.copy(alpha = 0.35f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val ordered = groups.toList()
                val skip = skipDuplicates
                scope.launch {
                    if (ordered.isNotEmpty()) library.setScanlatorPriority(mangaId, ordered)
                    AppPrefs.setSkipDuplicates(context, mangaId, skip)
                    onDismiss()
                }
            }) {
                Text(stringResource(R.string.save), color = SumikaColors.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary)
            }
        },
    )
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
    coverUrlOrPath: String?,
    coverStamp: Long,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    refreshing: Boolean,
    onGlobalSearch: () -> Unit,
    menu: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val res = context.resources
    val request = remember(coverUrlOrPath, coverStamp) { coverRequest(context, source, coverUrlOrPath) }
    val status = statusLabel(manga.status)
    val lines = buildList {
        add(HeaderLine(statusIcon(manga.status), listOfNotNull(status, sourceName).joinToString(" · ")))
        if (manga.readMillis > 0) add(HeaderLine(SumikaIcons.Clock, res.getString(R.string.manga_read_time, TimeFormat.duration(res, manga.readMillis), TimeFormat.ago(res, manga.lastReadAt))))
    }
    DetailHeader(manga.title, cover = request, backdrop = request, lines = lines, onGlobalSearch = onGlobalSearch) {
        GlassIconButton(SumikaIcons.Back, stringResource(R.string.back), onClick = onBack)
        Spacer(Modifier.weight(1f))
        if (refreshing) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = SumikaColors.textPrimary, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            }
        } else {
            GlassIconButton(SumikaIcons.Refresh, stringResource(R.string.manga_refresh), onClick = onRefresh)
        }
        Spacer(Modifier.width(4.dp))
        menu()
    }
}

/** Icon for a publishing status, shown before it in the header. */
internal fun statusIcon(status: Int): androidx.compose.ui.graphics.vector.ImageVector = when (status) {
    SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> SumikaIcons.DoneAll
    SManga.ONGOING -> SumikaIcons.Ongoing
    SManga.ON_HIATUS -> SumikaIcons.Hiatus
    SManga.CANCELLED, SManga.DROPPED -> SumikaIcons.Cancelled
    else -> SumikaIcons.Info
}

@Composable
private fun InfoRow(
    manga: MangaEntity,
    accent: Color,
    onAccent: Color,
    continueWith: ChapterEntity?,
    openLabel: String,
    onFavorite: () -> Unit,
    onRead: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val by = listOfNotNull(manga.author, manga.artist?.takeIf { it != manga.author }).joinToString(" · ")
        if (by.isNotBlank()) Text(by, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
        io.github.cascodombra.sumika.ui.common.PublicScores("manga", manga.anilistId, manga.anilistScore, manga.malId, manga.malScore)
        Spacer(Modifier.height(12.dp))
        io.github.cascodombra.sumika.ui.common.SeriesActions(
            icon = SumikaIcons.Book,
            label = openLabel,
            item = continueWith?.name,
            accent = accent, onAccent = onAccent,
            favorite = manga.favorite,
            onOpen = onRead, onFavorite = onFavorite,
            seriesId = manga.id, kind = "manga", title = manga.info().source.title,
        )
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

@Composable
private fun ChaptersHeader(count: Int, onlyBookmarked: Boolean?, onOnlyBookmarked: (Boolean) -> Unit, newestFirst: Boolean, onSort: () -> Unit, byVolume: Boolean?, onByVolume: (Boolean) -> Unit, onDownloadUnread: (() -> Unit)?) {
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
        // There only when at least one chapter is bookmarked.
        if (onlyBookmarked != null) IconButton(onClick = { onOnlyBookmarked(!onlyBookmarked) }) {
            Icon(
                if (onlyBookmarked) SumikaIcons.BookmarkSolid else SumikaIcons.Bookmark,
                stringResource(if (onlyBookmarked) R.string.chapters_show_all else R.string.chapters_bookmarked_only),
                tint = if (onlyBookmarked) SumikaColors.accent else SumikaColors.textSecondary,
            )
        }
        if (byVolume != null) IconButton(onClick = { onByVolume(!byVolume) }) {
            Icon(
                if (byVolume) SumikaIcons.ListLines else SumikaIcons.Volumes,
                stringResource(if (byVolume) R.string.manga_view_chapters else R.string.manga_view_volumes),
                tint = if (byVolume) SumikaColors.accent else SumikaColors.textSecondary,
            )
        }
        if (onDownloadUnread != null) IconButton(onClick = onDownloadUnread) {
            Icon(SumikaIcons.Download, stringResource(R.string.manga_download_unread), tint = SumikaColors.textSecondary)
        }
        TextButton(onClick = onSort) {
            Icon(SumikaIcons.Sort, null, tint = SumikaColors.textSecondary, modifier = Modifier.size(18.dp))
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
    download: ItemDownload?,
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
        if (chapter.bookmark) {
            Spacer(Modifier.width(8.dp))
            Icon(SumikaIcons.BookmarkSolid, stringResource(R.string.chapter_bookmarked), tint = accent, modifier = Modifier.size(18.dp))
        }
        if (chapter.read) {
            Spacer(Modifier.width(8.dp))
            Icon(SumikaIcons.CheckCircle, stringResource(R.string.manga_read_mark), tint = SumikaColors.textSecondary, modifier = Modifier.size(18.dp))
        }
        if (download != null && download != ItemDownload.None) {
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
            if (open) SumikaIcons.Up else SumikaIcons.Down,
            null, tint = SumikaColors.textSecondary,
        )
    }
}
