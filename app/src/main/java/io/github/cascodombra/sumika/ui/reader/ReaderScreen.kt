package io.github.cascodombra.sumika.ui.reader

import io.github.cascodombra.sumika.download.DownloadAhead
import io.github.cascodombra.sumika.ui.site.RetryAfterVisit
import io.github.cascodombra.sumika.ui.site.SiteDoor
import io.github.cascodombra.sumika.ui.site.rememberSiteCheck
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.components.sumikaGlass
import io.github.cascodombra.sumika.designsystem.components.GlassDark
import androidx.compose.animation.core.MutableTransitionState
import dev.chrisbanes.haze.rememberHazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.HazeState
import io.github.cascodombra.sumika.designsystem.components.GlassSheet
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import io.github.cascodombra.sumika.reader.CropBorders
import io.github.cascodombra.sumika.reader.PageLayout
import io.github.cascodombra.sumika.reader.PageScale
import io.github.cascodombra.sumika.reader.ReaderBackground
import io.github.cascodombra.sumika.reader.ReaderOrientation
import io.github.cascodombra.sumika.reader.ReaderPrefs
import io.github.cascodombra.sumika.reader.ReaderSettings
import io.github.cascodombra.sumika.reader.Spread
import io.github.cascodombra.sumika.reader.buildSpreads
import io.github.cascodombra.sumika.reader.findSpreadIndex
import io.github.cascodombra.sumika.reader.formatSpreadIndicator
import io.github.cascodombra.sumika.reader.formatSpreadShort
import io.github.cascodombra.sumika.reader.holdScrollDirection
import io.github.cascodombra.sumika.reader.holdScrollSpeedDp
import io.github.cascodombra.sumika.reader.isDoublePageActive
import io.github.cascodombra.sumika.reader.resolveReaderBackground
import io.github.cascodombra.sumika.reader.resolveReaderOrientation
import io.github.cascodombra.sumika.reader.singleSpreads
import io.github.cascodombra.sumika.reader.visualSpreadOrder
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.source.model.Page
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.MangaEntity
import io.github.cascodombra.sumika.data.ReaderMode
import io.github.cascodombra.sumika.ui.common.LocalPageShown
import io.github.cascodombra.sumika.designsystem.theme.DarkColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.net.NetworkCost
import io.github.cascodombra.sumika.net.rememberNetworkCost
import io.github.cascodombra.sumika.reader.PageLoader
import io.github.cascodombra.sumika.reader.PreparedChapter
import io.github.cascodombra.sumika.reader.PageState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import java.io.File
import kotlin.math.roundToInt

/** Dopo quanto tempo senza girare pagina né toccare lo schermo si smette di contare il tempo di lettura. */
private const val IDLE_AFTER_MS = 3 * 60 * 1000L
private const val FLUSH_EVERY_MS = 15_000L
/** The next chapter is prepared from this many pages before the end, if the reader stays there a moment. */
private const val PREPARE_NEXT_PAGES = 5
private const val PREPARE_NEXT_DELAY_MS = 1_500L
/** Tempo minimo di pressione ferma prima che parta lo scorrimento continuo nella striscia. */
private const val HOLD_SCROLL_DELAY_MS = 250L

/** Lettore a schermo intero. Passando al capitolo seguente resta aperto e cambia solo il capitolo. */
@Composable
fun ReaderScreen(startChapterId: Long, onBack: () -> Unit) {
    var chapterId by rememberSaveable { mutableLongStateOf(startChapterId) }
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val settings by remember { ReaderPrefs.flow(context) }.collectAsState()
    var loadedMangaId by remember { mutableStateOf<Long?>(null) }
    var seriesOrientation by remember { mutableStateOf<String?>(null) }
    var seriesBackground by remember { mutableStateOf<String?>(null) }
    // The next chapter, prepared while the last pages of this one are being read.
    val prepared = remember { PreparedChapter() }
    val effectiveOrientation = resolveReaderOrientation(seriesOrientation, settings.orientation)
    val effectiveBackground = resolveReaderBackground(seriesBackground, settings.background)
    // Full-size pages can otherwise occupy the shared image cache back on Home.
    // Keep a small working set, and leave the cache alone between chapters.
    DisposableEffect(context) {
        onDispose {
            val cache = coil3.SingletonImageLoader.get(context).memoryCache
            if (cache != null && cache.size > 8L * 1024 * 1024) cache.trimToSize(8L * 1024 * 1024)
        }
    }
    // Only while the reader is the one on screen: before, the Home behind it would turn or lose its bars.
    val shown = LocalPageShown.current
    if (shown) Immersive(settings.fullscreen)
    KeepScreenOn(settings.keepScreenOn)
    if (shown) ApplyOrientation(effectiveOrientation)
    Box(Modifier.fillMaxSize().background(backgroundColor(effectiveBackground, ThemeState.light))) {
        key(chapterId) {
            ChapterReader(
                chapterId = chapterId,
                prepared = prepared,
                onBack = onBack,
                onOpenChapter = { chapterId = it },
                seriesOrientation = seriesOrientation,
                seriesBackground = seriesBackground,
                onSeriesLoaded = { mangaId, o, b ->
                    if (loadedMangaId != mangaId) {
                        loadedMangaId = mangaId
                        seriesOrientation = o
                        seriesBackground = b
                    }
                },
                onSeriesOrientation = { seriesOrientation = it },
                onSeriesBackground = { seriesBackground = it },
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun screenOrientation(o: ReaderOrientation): Int = when (o) {
    ReaderOrientation.FREE -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    ReaderOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    ReaderOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
}

@Composable
private fun ApplyOrientation(orientation: ReaderOrientation) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val original = remember(activity) { activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    LaunchedEffect(activity, orientation) {
        activity?.requestedOrientation = screenOrientation(orientation)
    }
    DisposableEffect(activity) {
        onDispose { activity?.requestedOrientation = original }
    }
}

/** Nasconde barra di stato e di navigazione finché il lettore è aperto; un trascinamento dal bordo le mostra. */
@Composable
private fun Immersive(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) controller?.hide(WindowInsetsCompat.Type.systemBars()) else controller?.show(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

@Composable
private fun KeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled) {
        view.keepScreenOn = enabled
        onDispose { view.keepScreenOn = false }
    }
}

private fun backgroundColor(b: ReaderBackground, lightTheme: Boolean): Color = when (b) {
    ReaderBackground.BLACK -> Color.Black
    ReaderBackground.GREY -> Color(0xFF2B2B2B)
    ReaderBackground.WHITE -> Color.White
    ReaderBackground.AUTO -> if (lightTheme) Color.White else Color.Black
}

private sealed interface Load {
    data object Loading : Load
    data class Failed(val message: String) : Load
    data class Ready(
        val manga: MangaEntity,
        val chapter: ChapterEntity,
        val loader: PageLoader,
        val next: ChapterEntity?,
        val previous: ChapterEntity?,
    ) : Load
}

@Composable
private fun ChapterReader(
    chapterId: Long,
    prepared: PreparedChapter,
    onBack: () -> Unit,
    onOpenChapter: (Long) -> Unit,
    seriesOrientation: String?,
    seriesBackground: String?,
    onSeriesLoaded: (Long, String?, String?) -> Unit,
    onSeriesOrientation: (String?) -> Unit,
    onSeriesBackground: (String?) -> Unit,
) {
    val context = LocalContext.current
    val library = (context.applicationContext as SumikaApplication).library
    val scope = rememberCoroutineScope()
    val app = context.applicationContext as SumikaApplication
    val privateReading = remember { Incognito.on }
    val session = remember(chapterId, privateReading) {
        if (privateReading) java.io.File(context.cacheDir, "private-reader/${java.util.UUID.randomUUID()}") else null
    }
    DisposableEffect(session) {
        onDispose {
            if (session != null) {
                scope.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion {
                    app.appScope.launch(Dispatchers.IO) { session.deleteRecursively() }
                }
            }
        }
    }
    var attempt by remember { mutableIntStateOf(0) }
    val missingSource = stringResource(R.string.manga_missing_source)
    val noPages = stringResource(R.string.reader_no_pages)

    val load by produceState<Load>(Load.Loading, chapterId, attempt) {
        value = Load.Loading
        value = try {
            val chapter = library.chapter(chapterId) ?: error("Chapter not found")
            val manga = library.mangaOnce(chapter.mangaId) ?: error("Series not found")
            val source = library.source(manga.source)
            val downloads = (context.applicationContext as SumikaApplication).downloads
            val offline = downloads.pageCount(manga.id, chapter.id)
            // Downloaded chapter: pages come from the app's folder, no network and no extension needed.
            val (pages, dir) = if (offline != null && offline > 0) {
                List(offline) { Page(it) } to downloads.chapterDir(manga.id, chapter.id)
            } else {
                if (source == null) error(missingSource)
                (prepared.take(chapterId).takeIf { attempt == 0 && session == null } ?: library.pages(chapter, manga, session)) to
                    (session?.resolve("pages") ?: PageLoader.chapterDir(context.cacheDir, chapterId))
            }
            if (pages.isEmpty()) error(noPages)
            if (session == null && (offline == null || offline <= 0)) withContext(Dispatchers.IO) { PageLoader.noteList(dir, pages) }
            val (next, previous) = library.neighbours(chapter)
            Load.Ready(manga, chapter, PageLoader(source, pages, dir, scope, session, stored = offline != null && offline > 0), next, previous)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val root = generateSequence(e) { it.cause }.last()
            Load.Failed(root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName)
        }
    }

    when (val l = load) {
        Load.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = DarkColors.accent)
        }
        is Load.Failed -> Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val check = rememberSiteCheck(l.message)
            RetryAfterVisit(check?.host) { attempt++ }
            Text(stringResource(if (check != null) R.string.site_check_title else R.string.reader_error_title), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(l.message, color = DarkColors.textSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Row {
                TextButton(onClick = onBack) { Text(stringResource(R.string.back), color = Color.White) }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { if (check != null) SiteDoor.pass(check) else attempt++ },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkColors.accent, contentColor = DarkColors.onAccent),
                ) { Text(stringResource(if (check != null) R.string.site_check_verify else R.string.update_retry)) }
            }
        }
        is Load.Ready -> LoadedReader(
            state = l,
            prepared = prepared,
            onBack = onBack,
            onOpenChapter = onOpenChapter,
            seriesOrientation = seriesOrientation,
            seriesBackground = seriesBackground,
            onSeriesLoaded = onSeriesLoaded,
            onSeriesOrientation = onSeriesOrientation,
            onSeriesBackground = onSeriesBackground,
        )
    }
}

/** Filtro colore delle pagine: scala di grigi e/o colori invertiti. */
private fun pageColorFilter(s: ReaderSettings): ColorFilter? {
    if (!s.grayscale && !s.invertColors) return null
    val m = ColorMatrix()
    if (s.grayscale) m.setToSaturation(0f)
    if (s.invertColors) {
        val invert = ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
        m.timesAssign(invert)
    }
    return ColorFilter.colorMatrix(m)
}

/** Opzioni di visualizzazione che servono a ogni pagina. */
private data class PageLook(
    val scale: PageScale,
    val filter: ColorFilter?,
    val crop: Boolean,
    val gapDp: Int,
    val sidePercent: Int,
)

private data class SpreadJump(val spreadIndex: Int, val id: Long)

private class IntRef(var value: Int)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoadedReader(
    state: Load.Ready,
    prepared: PreparedChapter,
    onBack: () -> Unit,
    onOpenChapter: (Long) -> Unit,
    seriesOrientation: String?,
    seriesBackground: String?,
    onSeriesLoaded: (Long, String?, String?) -> Unit,
    onSeriesOrientation: (String?) -> Unit,
    onSeriesBackground: (String?) -> Unit,
) {
    val context = LocalContext.current
    val library = (context.applicationContext as SumikaApplication).library
    val scope = rememberCoroutineScope()
    val settings by remember { ReaderPrefs.flow(context) }.collectAsState()
    val windowSize = LocalWindowInfo.current.containerSize
    val loader = state.loader
    val count = loader.pages.size
    var mode by remember { mutableStateOf(library.readerModeFor(state.manga, settings.defaultMode)) }
    val start = if (state.chapter.read) 0 else state.chapter.lastPage.coerceIn(0, count - 1)
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val layoutWidth = if (containerSize.width > 0 && containerSize.height > 0) containerSize.width else windowSize.width
    val layoutHeight = if (containerSize.width > 0 && containerSize.height > 0) containerSize.height else windowSize.height
    val doublePageActive = isDoublePageActive(mode, settings.pageLayout, layoutWidth, layoutHeight)
    var knownWide by remember(loader) { mutableStateOf(List<Boolean?>(count) { null }) }
    var appliedWide by remember(loader) { mutableStateOf(knownWide) }
    var isPagerScrolling by remember { mutableStateOf(false) }
    val spreads = remember(count, doublePageActive, appliedWide, settings.firstPageAlone) {
        if (doublePageActive) buildSpreads(count, appliedWide, settings.firstPageAlone)
        else singleSpreads(count)
    }
    var anchorPage by remember(state.chapter.id) { mutableIntStateOf(start) }
    var atEnd by remember(state.chapter.id) { mutableStateOf(false) }
    var currentSpreadIndex by remember(state.chapter.id) { mutableIntStateOf(findSpreadIndex(spreads, start)) }
    var current by remember { mutableIntStateOf(start) }
    var showUi by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    var autoRunning by remember { mutableStateOf(false) }
    var showChapters by remember { mutableStateOf(false) }
    var pagePick by remember { mutableStateOf<PagePick?>(null) }
    val bookmarkFlow = remember(state.chapter.id) { library.bookmarked(state.chapter.id) }
    val bookmarked by bookmarkFlow.collectAsState(state.chapter.bookmark)
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val onHold: (PagePick) -> Unit = {
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        autoRunning = false
        pagePick = it
    }
    var touching by remember { mutableStateOf(false) }
    var lastActivity by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var jumpToStrip by remember { mutableStateOf<Int?>(null) }
    var jumpSeq by remember { mutableLongStateOf(0L) }
    var jumpToSpread by remember { mutableStateOf<SpreadJump?>(null) }
    val focus = remember { FocusRequester() }
    val privateSession = remember { Incognito.session.value?.id }
    val privateReading = privateSession != null
    val look = PageLook(settings.scale, pageColorFilter(settings), settings.cropBorders && !privateReading, settings.stripGap, settings.stripSidePadding)
    val currentSpread: Spread? = if (mode == ReaderMode.LONG_STRIP || atEnd || current >= count) null
        else spreads.getOrNull(findSpreadIndex(spreads, anchorPage))

    LaunchedEffect(state.manga.id) {
        onSeriesLoaded(state.manga.id, state.manga.readerOrientation, state.manga.readerBackground)
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    LaunchedEffect(loader, doublePageActive) {
        if (!doublePageActive) return@LaunchedEffect
        (0 until count).map { i ->
            loader.state(i).mapNotNull { s -> (s as? PageState.Ready)?.file?.let { i to it } }
        }.merge().collect { (index, file) ->
            if (knownWide[index] != null) return@collect
            val ratio = withContext(Dispatchers.IO) { imageRatio(file) } ?: return@collect
            val wide = ratio > 1f
            if (knownWide[index] != wide) {
                knownWide = knownWide.toMutableList().also { it[index] = wide }
            }
        }
    }
    LaunchedEffect(knownWide, isPagerScrolling) {
        if (!isPagerScrolling && appliedWide != knownWide) {
            appliedWide = knownWide
        }
    }

    // Fewer pages in advance on mobile data; the next chapter only on a connection that costs nothing.
    val network = rememberNetworkCost()
    val nearEnd = count > 0 && current >= count - PREPARE_NEXT_PAGES
    LaunchedEffect(nearEnd, network, state.next?.id) {
        val next = state.next ?: return@LaunchedEffect
        if (!nearEnd || network != NetworkCost.UNMETERED || privateReading) return@LaunchedEffect
        delay(PREPARE_NEXT_DELAY_MS)
        prepared.prepare(context.applicationContext as SumikaApplication, state.manga, next)
    }

    // "Download ahead": the next chapters, once this one is really being read.
    val aheadLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.chapter.id) {
        val app = context.applicationContext as SumikaApplication
        if (privateReading || state.next == null || io.github.cascodombra.sumika.AppPrefs.downloadAhead(app) <= 0) return@LaunchedEffect
        delay(DownloadAhead.READ_FOR_MS)
        aheadLifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        app.appScope.launch { DownloadAhead.manga(app, state.manga.id, state.chapter.id) }
    }

    // Avanzamento: salvato poco dopo ogni cambio di pagina.
    LaunchedEffect(current, currentSpread, network) {
        loader.ahead = if (network == NetworkCost.METERED) PageLoader.AHEAD_METERED else PageLoader.AHEAD
        lastActivity = System.currentTimeMillis()
        val spread = currentSpread
        if (spread != null) loader.focus(spread.first, spread.last)
        // The strip says by itself which pages are on screen: with short ones there are many.
        else if (mode != ReaderMode.LONG_STRIP) loader.focus(current.coerceAtMost(count - 1))
        delay(400)
        library.saveProgress(state.chapter.id, current.coerceAtMost(count - 1), count, privateSession)
    }

    // "Delete after reading": a downloaded chapter read to the end is deleted when the reader leaves it
    // (not while its pages are still on screen).
    val finished = current >= count - 1
    val finishedState = androidx.compose.runtime.rememberUpdatedState(finished)
    // A bookmark means "I want this one again".
    val keepState = androidx.compose.runtime.rememberUpdatedState(bookmarked)
    val appContext = LocalContext.current.applicationContext
    androidx.compose.runtime.DisposableEffect(state.chapter.id) {
        onDispose {
            if (finishedState.value && !keepState.value && io.github.cascodombra.sumika.AppPrefs.deleteAfterRead(appContext) && !privateReading) {
                (appContext as SumikaApplication).downloads.delete(state.manga.id, state.chapter.id)
            }
        }
    }

    // Tempo di lettura: solo con il lettore in primo piano e qualcuno che legge davvero
    // (lo scorrimento automatico conta come lettura).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var pending = 0L
            try {
                while (true) {
                    delay(1000)
                    if (autoRunning || System.currentTimeMillis() - lastActivity < IDLE_AFTER_MS) pending += 1000
                    if (pending >= FLUSH_EVERY_MS) {
                        library.addReadTime(state.chapter.id, state.manga.id, pending, privateSession)
                        pending = 0
                    }
                }
            } finally {
                if (pending > 0) withContext(NonCancellable) { library.addReadTime(state.chapter.id, state.manga.id, pending, privateSession) }
            }
        }
    }

    val turn: (Int) -> Unit = { delta ->
        lastActivity = System.currentTimeMillis()
        showUi = false
        if (mode == ReaderMode.LONG_STRIP) {
            jumpToStrip = (current + delta).coerceIn(0, count)
        } else {
            val base = jumpToSpread?.spreadIndex ?: currentSpreadIndex
            jumpToSpread = SpreadJump((base + delta).coerceIn(0, spreads.size), ++jumpSeq)
        }
    }
    val latestTurn by rememberUpdatedState(turn)
    val latestAtEnd by rememberUpdatedState(atEnd)

    // Cambio pagina automatico nelle modalità a pagine; si ferma dopo l'ultima pagina o spread.
    LaunchedEffect(autoRunning, mode, settings.autoPageSeconds) {
        if (!autoRunning || mode == ReaderMode.LONG_STRIP) return@LaunchedEffect
        while (true) {
            delay(settings.autoPageSeconds * 1000L)
            if (touching || showUi) continue
            if (latestAtEnd) { autoRunning = false; break }
            latestTurn(1)
        }
    }
    val onTapZone: (Zone) -> Unit = { zone ->
        lastActivity = System.currentTimeMillis()
        val z = when {
            !settings.tapZones -> Zone.MENU
            settings.invertTapZones && zone == Zone.NEXT -> Zone.PREVIOUS
            settings.invertTapZones && zone == Zone.PREVIOUS -> Zone.NEXT
            else -> zone
        }
        when (z) {
            Zone.MENU -> showUi = !showUi
            Zone.NEXT -> turn(1)
            Zone.PREVIOUS -> turn(-1)
        }
    }
    val end: @Composable () -> Unit = {
        EndCard(state.chapter, state.next, onNext = { state.next?.let { onOpenChapter(it.id) } }, onBack = onBack)
    }
    val pageGlass = rememberHazeState()
    val bars = remember { MutableTransitionState(false) }
    bars.targetState = showUi

    Box(
        Modifier
            .fillMaxSize()
            .then(if (mode != ReaderMode.LONG_STRIP) Modifier.onSizeChanged { containerSize = it } else Modifier)
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e ->
                if (!settings.volumeKeys) return@onPreviewKeyEvent false
                val down = e.key == Key.VolumeDown
                val up = e.key == Key.VolumeUp
                if (!down && !up) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) turn(if (down != settings.invertVolumeKeys) 1 else -1)
                true
            }
            .pointerInput(Unit) {
                // Solo osserva: serve a mettere in pausa lo scorrimento automatico mentre si tocca.
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        touching = e.changes.any { it.pressed }
                        if (touching) lastActivity = System.currentTimeMillis()
                    }
                }
            },
    ) {
        // The pages are captured for the glass bars only while the bars are on screen: reading costs nothing more.
        Box(Modifier.fillMaxSize().then(if (bars.currentState || bars.targetState) Modifier.hazeSource(pageGlass) else Modifier)) {
        if (mode == ReaderMode.LONG_STRIP) {
            StripReader(
                loader, anchorPage.coerceIn(0, count - 1), jumpToStrip, look,
                autoSpeedDp = if (autoRunning && !touching && !showUi) settings.autoScrollSpeed else 0,
                holdEnabled = settings.holdToScroll && !showUi,
                holdSpeedDp = holdScrollSpeedDp(settings.holdScrollSpeed),
                edgesTurn = settings.tapZones,
                onAutoEnd = { autoRunning = false },
                onJumped = { jumpToStrip = null },
                onPage = { current = it; anchorPage = it; atEnd = false },
                onTap = onTapZone,
                onHold = onHold,
                end = end,
            )
        } else {
            val initialSpreadIndex = remember(state.chapter.id, mode == ReaderMode.LONG_STRIP) {
                if (atEnd) spreads.size else findSpreadIndex(spreads, anchorPage)
            }
            PagedReader(
                loader = loader,
                mode = mode,
                spreads = spreads,
                initialSpreadIndex = initialSpreadIndex,
                anchorPage = anchorPage,
                atEnd = atEnd,
                swapPages = settings.swapDoublePages,
                jumpToSpread = jumpToSpread,
                look = look,
                animate = settings.animatePageTurns,
                onScrollingChanged = { isPagerScrolling = it },
                onJumped = { jumpToSpread = null },
                onSpreadChanged = { index, spread, isRepair ->
                    currentSpreadIndex = index
                    if (spread == null) {
                        atEnd = true
                        current = count
                    } else {
                        atEnd = false
                        current = spread.last
                        if (!isRepair) {
                            anchorPage = spread.first
                        }
                    }
                },
                onTap = onTapZone,
                onHold = onHold,
                end = end,
            )
        }
        if (settings.dim > 0) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = settings.dim / 100f)))
        }
        }
        if (settings.showPageNumber && !showUi && current < count) {
            val indicator = currentSpread?.let { formatSpreadIndicator(it, count) } ?: "${current + 1} / $count"
            Text(
                indicator,
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }

        AnimatedVisibility(bars, enter = fadeIn(), exit = fadeOut()) {
            ReaderBars(
                glass = pageGlass,
                manga = state.manga,
                chapter = state.chapter,
                page = current.coerceAtMost(count - 1),
                count = count,
                rtl = mode == ReaderMode.RIGHT_TO_LEFT,
                hasNext = state.next != null,
                hasPrevious = state.previous != null,
                autoRunning = autoRunning,
                bookmarked = bookmarked,
                onBookmark = { (appContext as SumikaApplication).appScope.launch { library.setBookmark(listOf(state.chapter.id), !bookmarked) } },
                onPage = {
                    val pages = currentSpread?.pages ?: listOf(current.coerceAtMost(count - 1))
                    pagePick = PagePick(pages, pages.first())
                },
                spreads = if (doublePageActive) spreads else null,
                onBack = onBack,
                onSeek = { page ->
                    val targetPage = page.coerceIn(0, count - 1)
                    if (mode == ReaderMode.LONG_STRIP) {
                        jumpToStrip = targetPage
                    } else {
                        jumpToSpread = SpreadJump(findSpreadIndex(spreads, targetPage), ++jumpSeq)
                    }
                },
                onNext = { state.next?.let { onOpenChapter(it.id) } },
                onPrevious = { state.previous?.let { onOpenChapter(it.id) } },
                onOptions = { showOptions = true },
                onChapters = { showChapters = true },
                onAuto = {
                    autoRunning = !autoRunning
                    if (autoRunning) showUi = false
                },
            )
        }
    }

    pagePick?.let { PageSheet(loader, it, state.manga.title, state.chapter.name) { pagePick = null } }

    if (showChapters) {
        ChapterListSheet(
            library = library,
            mangaId = state.manga.id,
            currentId = state.chapter.id,
            onDismiss = { showChapters = false },
            onOpen = { showChapters = false; onOpenChapter(it) },
        )
    }

    if (showOptions) {
        GlassSheet(onDismissRequest = { showOptions = false }, dark = true) {
            Text(
                stringResource(R.string.ropt_title),
                color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
            Spacer(Modifier.height(14.dp))
            ReaderOptions(
                settings = settings,
                onChange = { change -> ReaderPrefs.update(context, change) },
                seriesMode = mode,
                onSeriesMode = { chosen ->
                    mode = chosen
                    if (chosen == ReaderMode.LONG_STRIP) {
                        jumpToStrip = anchorPage.coerceIn(0, count - 1)
                    }
                    if (!privateReading) scope.launch { library.setReaderMode(state.manga.id, chosen) }
                },
                seriesOrientation = seriesOrientation,
                onSeriesOrientation = { chosen ->
                    onSeriesOrientation(chosen)
                    if (!privateReading) scope.launch { library.setReaderOrientation(state.manga.id, chosen) }
                },
                seriesBackground = seriesBackground,
                onSeriesBackground = { chosen ->
                    onSeriesBackground(chosen)
                    if (!privateReading) scope.launch { library.setReaderBackground(state.manga.id, chosen) }
                },
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            )
        }
    }
}

private enum class Zone { PREVIOUS, MENU, NEXT }

/**
 * Zone di tocco: terzo sinistro, centro, terzo destro. Nel manga (da destra a sinistra) il tocco a
 * sinistra va avanti, come girare la pagina di un libro giapponese.
 */
private fun zoneOf(offset: Offset, size: IntSize, mode: ReaderMode): Zone {
    val x = offset.x / size.width.coerceAtLeast(1)
    val y = offset.y / size.height.coerceAtLeast(1)
    return when (mode) {
        ReaderMode.RIGHT_TO_LEFT -> when { x < 1f / 3 -> Zone.NEXT; x > 2f / 3 -> Zone.PREVIOUS; else -> Zone.MENU }
        ReaderMode.LEFT_TO_RIGHT -> when { x < 1f / 3 -> Zone.PREVIOUS; x > 2f / 3 -> Zone.NEXT; else -> Zone.MENU }
        ReaderMode.VERTICAL, ReaderMode.LONG_STRIP -> when { y < 1f / 3 -> Zone.PREVIOUS; y > 2f / 3 -> Zone.NEXT; else -> Zone.MENU }
    }
}

/** File da mostrare per una pagina: l'originale, o la sua copia senza margini (preparata a parte). */
@Composable
private fun pageFile(file: File, crop: Boolean): File? {
    val cropped by produceState<File?>(if (crop) null else file, file, crop) {
        value = if (crop) withContext(Dispatchers.IO) { runCatching { CropBorders.croppedFile(file) }.getOrDefault(file) } else file
    }
    return cropped
}

@Composable
private fun PagedReader(
    loader: PageLoader,
    mode: ReaderMode,
    spreads: List<Spread>,
    initialSpreadIndex: Int,
    anchorPage: Int,
    atEnd: Boolean,
    swapPages: Boolean,
    jumpToSpread: SpreadJump?,
    look: PageLook,
    animate: Boolean,
    onScrollingChanged: (Boolean) -> Unit,
    onJumped: () -> Unit,
    onSpreadChanged: (spreadIndex: Int, spread: Spread?, isRepair: Boolean) -> Unit,
    onTap: (Zone) -> Unit,
    onHold: (PagePick) -> Unit,
    end: @Composable () -> Unit,
) {
    val currentSpreads by rememberUpdatedState(spreads)
    val latestOnSpreadChanged by rememberUpdatedState(onSpreadChanged)
    val latestOnScrollingChanged by rememberUpdatedState(onScrollingChanged)
    // Una pagina in più alla fine: la scheda "capitolo finito".
    val pager = rememberPagerState(initialPage = initialSpreadIndex) { currentSpreads.size + 1 }
    var alignedSpreads by remember { mutableStateOf(spreads) }
    val expectedRepairIndex = remember { IntRef(initialSpreadIndex) }

    if (alignedSpreads != spreads) {
        val target = if (atEnd) spreads.size else findSpreadIndex(spreads, anchorPage)
        SideEffect {
            alignedSpreads = spreads
            expectedRepairIndex.value = target
            if (pager.currentPage != target) {
                pager.requestScrollToPage(target)
            }
        }
    }

    LaunchedEffect(pager) {
        snapshotFlow { pager.isScrollInProgress }.collect { latestOnScrollingChanged(it) }
    }
    DisposableEffect(Unit) {
        onDispose { latestOnScrollingChanged(false) }
    }
    LaunchedEffect(pager) {
        snapshotFlow { Triple(pager.currentPage, alignedSpreads, currentSpreads) }
            .collect { (page, aligned, latest) ->
                if (aligned != latest) return@collect
                val expected = expectedRepairIndex.value
                if (expected != -1 && page != expected) return@collect
                val isRepair = expected != -1
                if (isRepair) expectedRepairIndex.value = -1
                latestOnSpreadChanged(page, latest.getOrNull(page), isRepair)
            }
    }
    LaunchedEffect(jumpToSpread) {
        val req = jumpToSpread ?: return@LaunchedEffect
        expectedRepairIndex.value = -1
        val target = req.spreadIndex.coerceIn(0, currentSpreads.size)
        if (animate) pager.animateScrollToPage(target) else pager.scrollToPage(target)
        onJumped()
    }
    val keyFn: (Int) -> Any = { index ->
        val list = currentSpreads
        if (index == list.size) "end"
        else list.getOrNull(index)?.pages?.joinToString("-") ?: "empty-$index"
    }
    val content: @Composable (Int) -> Unit = { index ->
        val list = currentSpreads
        if (index >= list.size) end()
        else PagedSpread(loader, list[index], index, pager, mode, swapPages, look, onTap, onHold)
    }
    if (mode == ReaderMode.VERTICAL) {
        VerticalPager(pager, beyondViewportPageCount = 1, key = keyFn) { content(it) }
    } else {
        HorizontalPager(pager, beyondViewportPageCount = 1, reverseLayout = mode == ReaderMode.RIGHT_TO_LEFT, key = keyFn) { content(it) }
    }
}

private fun contentScaleFor(scale: PageScale, file: File): ContentScale = when (scale) {
    PageScale.FIT_SCREEN -> ContentScale.Fit
    PageScale.FIT_WIDTH -> ContentScale.FillWidth
    PageScale.FIT_HEIGHT -> ContentScale.FillHeight
    PageScale.ORIGINAL -> ContentScale.None
    // Le doppie pagine (più larghe che alte) riempiono l'altezza e si scorrono di lato.
    PageScale.SMART -> if ((imageRatio(file) ?: 0f) > 1f) ContentScale.FillHeight else ContentScale.Fit
}

/** Dove parte la pagina quando è più grande dello schermo: dall'alto, e dal lato da cui si legge. */
private fun alignmentFor(scale: ContentScale, rtl: Boolean): Alignment = when (scale) {
    ContentScale.FillWidth -> Alignment.TopCenter
    ContentScale.FillHeight -> if (rtl) Alignment.CenterEnd else Alignment.CenterStart
    ContentScale.None -> if (rtl) Alignment.TopEnd else Alignment.TopStart
    else -> Alignment.Center
}

@Composable
private fun PagedSpread(
    loader: PageLoader,
    spread: Spread,
    spreadIndex: Int,
    pager: PagerState,
    mode: ReaderMode,
    swapPages: Boolean,
    look: PageLook,
    onTap: (Zone) -> Unit,
    onHold: (PagePick) -> Unit,
) {
    if (!spread.isPair) {
        PagedPage(loader, spread.first, spreadIndex, pager, mode, look, onTap, onHold)
        return
    }
    val ordered = remember(spread, mode, swapPages) {
        visualSpreadOrder(spread, rtl = mode == ReaderMode.RIGHT_TO_LEFT, swap = swapPages)
    }
    val zoom = rememberZoomableState()
    LaunchedEffect(pager.settledPage, spreadIndex) {
        if (pager.settledPage != spreadIndex && !pager.isScrollInProgress) zoom.resetZoom(animationSpec = snap())
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val currentSize by rememberUpdatedState(size)
    val currentMode by rememberUpdatedState(mode)
    val currentOnTap by rememberUpdatedState(onTap)

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                Modifier
                    .fillMaxSize()
                    .zoomable(
                        state = zoom,
                        onClick = { currentOnTap(zoneOf(it, currentSize, currentMode)) },
                        onLongClick = { onHold(PagePick(spread.pages, ordered[if (it.x < currentSize.width / 2f) 0 else 1])) },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SpreadHalf(
                    loader = loader,
                    pageIndex = ordered[0],
                    look = look,
                    alignment = Alignment.CenterEnd,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                SpreadHalf(
                    loader = loader,
                    pageIndex = ordered[1],
                    look = look,
                    alignment = Alignment.CenterStart,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun SpreadHalf(
    loader: PageLoader,
    pageIndex: Int,
    look: PageLook,
    alignment: Alignment,
    modifier: Modifier,
) {
    val state by loader.state(pageIndex).collectAsState()
    Box(modifier, contentAlignment = alignment) {
        when (val s = state) {
            is PageState.Ready -> {
                val shown = pageFile(s.file, look.crop) ?: return@Box
                AsyncImage(
                    model = shown,
                    contentDescription = null,
                    colorFilter = look.filter,
                    contentScale = ContentScale.Fit,
                    alignment = alignment,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else -> PagePlaceholder(
                index = pageIndex,
                state = s,
                onRetry = { loader.retry(pageIndex) },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun PagedPage(
    loader: PageLoader,
    index: Int,
    pagerIndex: Int,
    pager: PagerState,
    mode: ReaderMode,
    look: PageLook,
    onTap: (Zone) -> Unit,
    onHold: (PagePick) -> Unit,
) {
    val state by loader.state(index).collectAsState()
    var size by remember { mutableStateOf(IntSize.Zero) }
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }, contentAlignment = Alignment.Center) {
        when (val s = state) {
            is PageState.Ready -> {
                val zoom = rememberZoomableImageState(rememberZoomableState())
                // Tornando su una pagina già vista la si ritrova non ingrandita.
                LaunchedEffect(pager.settledPage, pagerIndex) {
                    if (pager.settledPage != pagerIndex && !pager.isScrollInProgress) zoom.zoomableState.resetZoom(animationSpec = snap())
                }
                val shown = pageFile(s.file, look.crop) ?: return@Box
                val scale = remember(shown, look.scale) { contentScaleFor(look.scale, shown) }
                ZoomableAsyncImage(
                    model = shown,
                    contentDescription = null,
                    state = zoom,
                    colorFilter = look.filter,
                    contentScale = scale,
                    alignment = alignmentFor(scale, mode == ReaderMode.RIGHT_TO_LEFT),
                    modifier = Modifier.fillMaxSize(),
                    onClick = { onTap(zoneOf(it, size, mode)) },
                    onLongClick = { onHold(PagePick(listOf(index), index)) },
                )
            }
            else -> PagePlaceholder(index, s, onRetry = { loader.retry(index) }, modifier = Modifier.fillMaxSize().pointerInput(mode) {
                detectTapGestures { onTap(zoneOf(it, size, mode)) }
            })
        }
    }
}

@Composable
private fun PagePlaceholder(index: Int, state: PageState, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (state is PageState.Error) {
                Text(stringResource(R.string.reader_page_error, index + 1), color = Color.White, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(state.message, color = DarkColors.textSecondary, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 32.dp))
                Spacer(Modifier.height(12.dp))
                val check = rememberSiteCheck(state.message)
                RetryAfterVisit(check?.host, onRetry)
                Button(
                    onClick = { if (check != null) SiteDoor.pass(check) else onRetry() },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkColors.accent, contentColor = DarkColors.onAccent),
                ) { Text(stringResource(if (check != null) R.string.site_check_verify else R.string.update_retry)) }
            } else {
                CircularProgressIndicator(color = DarkColors.accent, strokeWidth = 3.dp)
                Spacer(Modifier.height(10.dp))
                Text((index + 1).toString(), color = DarkColors.textSecondary, fontSize = 14.sp)
            }
        }
    }
}

/** Striscia continua per i webtoon: le pagine una sotto l'altra, a tutta larghezza. */
@Composable
private fun StripReader(
    loader: PageLoader,
    start: Int,
    jumpTo: Int?,
    look: PageLook,
    autoSpeedDp: Int,
    holdEnabled: Boolean,
    holdSpeedDp: Int,
    /** With tap zones on, the edges turn pages at once and only the centre waits for a second tap. */
    edgesTurn: Boolean,
    onAutoEnd: () -> Unit,
    onJumped: () -> Unit,
    onPage: (Int) -> Unit,
    onTap: (Zone) -> Unit,
    onHold: (PagePick) -> Unit,
    end: @Composable () -> Unit,
) {
    val count = loader.pages.size
    val list = rememberLazyListState(initialFirstVisibleItemIndex = start)
    var size by remember { mutableStateOf(IntSize.Zero) }
    val currentSize by rememberUpdatedState(size)
    var holdDirection by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val zoom = remember(loader, list) { StripZoom(list) }
    val scope = rememberCoroutineScope()
    val currentOnHold by rememberUpdatedState(onHold)
    val currentOnTap by rememberUpdatedState(onTap)
    LaunchedEffect(list) {
        snapshotFlow {
            val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            // Arrivati alla scheda finale il capitolo è letto tutto.
            if (last >= count) count - 1 else list.firstVisibleItemIndex.coerceAtMost(count - 1)
        }.collect(onPage)
    }
    LaunchedEffect(list, loader) {
        snapshotFlow {
            val visible = list.layoutInfo.visibleItemsInfo
            val first = visible.firstOrNull()?.index ?: list.firstVisibleItemIndex
            val last = visible.lastOrNull()?.index ?: first
            first.coerceAtMost(count - 1) to last.coerceAtMost(count - 1)
        }.collect { (first, last) -> loader.focus(first, last) }
    }
    LaunchedEffect(jumpTo) {
        val target = jumpTo
        if (target != null) {
            val step = size.height * 0.8f / zoom.scale
            when {
                // Tocco in alto o in basso: scorre di quasi uno schermo, non di una pagina intera.
                target == list.firstVisibleItemIndex + 1 && step > 0 -> zoom.finish(step - list.animateScrollBy(step))
                target == list.firstVisibleItemIndex - 1 && step > 0 -> zoom.finish(-step - list.animateScrollBy(-step))
                else -> { list.scrollToItem(target.coerceIn(0, count)); zoom.toTop() }
            }
        }
        onJumped()
    }
    // Scorrimento automatico: avanza di poco a ogni fotogramma.
    LaunchedEffect(autoSpeedDp) {
        if (autoSpeedDp <= 0) return@LaunchedEffect
        val pxPerSecond = with(density) { autoSpeedDp.dp.toPx() }
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (last != 0L) {
                val dy = pxPerSecond * (now - last) / 1_000_000_000f
                var rest = 0f
                list.scroll { rest = dy - scrollBy(dy / zoom.scale) * zoom.scale }
                val moved = zoom.zoomed && zoom.scrollRest(-rest) != 0f
                if (!list.canScrollForward && !moved) { onAutoEnd(); break }
            }
            last = now
        }
    }
    // Hold-to-scroll: scrolls smoothly while held still in the upper or lower third.
    LaunchedEffect(holdDirection, holdSpeedDp) {
        if (holdDirection == 0 || holdSpeedDp <= 0) return@LaunchedEffect
        val pxPerSecond = with(density) { holdSpeedDp.dp.toPx() } * holdDirection
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (last != 0L) {
                val dy = pxPerSecond * (now - last) / 1_000_000_000f
                var rest = 0f
                list.scroll { rest = dy - scrollBy(dy / zoom.scale) * zoom.scale }
                if (zoom.zoomed && zoom.scrollRest(-rest) != 0f) { last = now; continue }
                if (holdDirection > 0 && !list.canScrollForward) break
                if (holdDirection < 0 && !list.canScrollBackward) break
            }
            last = now
        }
    }
    val side = (size.width * look.sidePercent / 100f)
    // Pages are read again in full detail only while zoomed, and only once the zoom has settled.
    val sharp by produceState(false, zoom) {
        snapshotFlow { zoom.scale > 1.2f }.collectLatest { on -> if (on) delay(150); value = on }
    }
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { size = it; zoom.size = it }
            .pointerInput(zoom) { detectStripZoom(zoom, scope) }
            .pointerInput(holdEnabled) {
                if (!holdEnabled) {
                    holdDirection = 0
                    return@pointerInput
                }
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val zoneDir = holdScrollDirection(down.position.y, currentSize.height)
                    if (zoneDir == 0) return@awaitEachGesture
                    // Returns null when the timeout expires without lifting, dragging, or adding a finger.
                    val interrupted = withTimeoutOrNull(HOLD_SCROLL_DELAY_MS) {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val active = event.changes.filter { it.pressed }
                            if (active.size != 1) return@withTimeoutOrNull true
                            val change = active.first()
                            if (change.id != down.id) return@withTimeoutOrNull true
                            if ((change.position - down.position).getDistance() > slop) return@withTimeoutOrNull true
                            if (change.isConsumed) return@withTimeoutOrNull true
                        }
                    }
                    if (interrupted != null) return@awaitEachGesture
                    holdDirection = zoneDir
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                // Consume lift so holding never triggers a tap toggle/page jump on release.
                                change.consume()
                                break
                            }
                            if (event.changes.count { it.pressed } > 1) break
                            if ((change.position - down.position).getDistance() > slop) break
                            change.consume()
                        }
                    } finally {
                        holdDirection = 0
                    }
                }
            }
            .pointerInput(zoom, edgesTurn) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var held = true
                    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation().also { held = false } }
                    if (held) {
                        // Where hold-to-scroll works (top and bottom) the strip is already moving: only the rest opens the page.
                        if (holdDirection != 0) return@awaitEachGesture
                        val y = (down.position.y - zoom.pan.y) / zoom.scale
                        list.layoutInfo.visibleItemsInfo.firstOrNull { it.index < count && y >= it.offset && y < it.offset + it.size }
                            ?.let { currentOnHold(PagePick(listOf(it.index), it.index)) }
                        // Lifting the finger afterwards is not a tap.
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        return@awaitEachGesture
                    }
                    if (up == null) return@awaitEachGesture
                    // Moving a zoomed page sideways is not a tap: the list, which scrolls only up and down, does not take it.
                    if ((up.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                    up.consume()
                    val zone = zoneOf(up.position, currentSize, ReaderMode.LONG_STRIP)
                    if (edgesTurn && zone != Zone.MENU) { currentOnTap(zone); return@awaitEachGesture }
                    val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() }
                    if (second == null) { currentOnTap(zone); return@awaitEachGesture }
                    val lifted = waitForUpOrCancellation()
                    if (lifted == null) currentOnTap(zone) else { lifted.consume(); zoom.toggle(scope, lifted.position) }
                }
            },
    ) {
        LazyColumn(
            state = list,
            verticalArrangement = Arrangement.spacedBy(look.gapDp.dp),
            contentPadding = PaddingValues(horizontal = with(density) { side.toDp() }),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = zoom.scale; scaleY = zoom.scale
                    translationX = zoom.pan.x; translationY = zoom.pan.y
                }
                .nestedScroll(zoom),
        ) {
            items(count, key = { it }) { index -> StripPage(loader, index, look, if (sharp) size.width - 2 * side else null) }
            item(key = "end") { Box(Modifier.fillMaxWidth().height(420.dp)) { end() } }
        }
    }
}

@Composable
private fun StripPage(
    loader: PageLoader,
    index: Int,
    look: PageLook,
    /** While zoomed, how wide the page is laid out: only a wider file has more detail to show. */
    zoomedWidth: Float?,
) {
    val state by loader.state(index).collectAsState()
    when (val s = state) {
        is PageState.Ready -> {
            // Proporzioni lette dal file prima di disegnarlo: la striscia non salta mentre carica.
            // Con il ritaglio dei bordi le proporzioni cambiano, quindi si lascia decidere all'immagine.
            val shown = pageFile(s.file, look.crop)
            if (shown == null) {
                Box(Modifier.fillMaxWidth().height(520.dp))
                return
            }
            val bounds = remember(shown) { imageBounds(shown) }
            val ratio = bounds?.let { it.width.toFloat() / it.height }
            val context = androidx.compose.ui.platform.LocalContext.current
            // Very tall strips (some webtoons put a whole chapter in one image) are decoded at most
            // MAX_STRIP_HEIGHT pixels tall: a full-width bitmap of them could take hundreds of MB.
            val model = remember(shown, ratio) {
                val r = ratio
                if (r == null || r >= TALL_RATIO) shown
                else coil3.request.ImageRequest.Builder(context).data(shown)
                    .size(coil3.size.Size((MAX_STRIP_HEIGHT * r).toInt().coerceAtLeast(1), MAX_STRIP_HEIGHT))
                    .build()
            }
            val shape = Modifier.fillMaxWidth().let { if (ratio != null) it.aspectRatio(ratio) else it }
            Box {
                AsyncImage(
                    model = model, contentDescription = null, contentScale = ContentScale.FillWidth,
                    colorFilter = look.filter, modifier = shape,
                )
                // Normally a page is decoded as wide as the screen. Zoomed, its full detail is laid over it when
                // ready, and dropped (never kept in the cache) when the zoom ends.
                if (zoomedWidth != null && bounds != null && bounds.width > zoomedWidth && ratio != null && ratio >= TALL_RATIO) AsyncImage(
                    model = remember(shown) {
                        coil3.request.ImageRequest.Builder(context).data(shown)
                            .size(coil3.size.Size(MAX_SHARP_WIDTH, coil3.size.Dimension.Undefined))
                            .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build()
                    },
                    contentDescription = null, contentScale = ContentScale.FillWidth,
                    colorFilter = look.filter, modifier = Modifier.matchParentSize(),
                )
            }
        }
        else -> PagePlaceholder(index, s, onRetry = { loader.retry(index) }, modifier = Modifier.fillMaxWidth().height(520.dp))
    }
}

/** Taller than this (width / height) a strip page is capped; normal pages are untouched. */
private const val TALL_RATIO = 0.25f
private const val MAX_STRIP_HEIGHT = 12000

/** Widest a page is decoded while zoomed. */
private const val MAX_SHARP_WIDTH = 2400

private fun imageRatio(file: File): Float? = imageBounds(file)?.let { it.width.toFloat() / it.height }

private fun imageBounds(file: File): IntSize? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, o)
    return if (o.outWidth > 0 && o.outHeight > 0) IntSize(o.outWidth, o.outHeight) else null
}

@Composable
private fun EndCard(chapter: ChapterEntity, next: ChapterEntity?, onNext: () -> Unit, onBack: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.reader_finished), color = DarkColors.textSecondary, fontSize = 14.sp)
        Spacer(Modifier.height(4.dp))
        Text(chapter.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        if (next != null) {
            Text(stringResource(R.string.reader_next), color = DarkColors.textSecondary, fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            Text(next.name, color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onNext,
                colors = ButtonDefaults.buttonColors(containerColor = DarkColors.accent, contentColor = DarkColors.onAccent),
            ) { Text(stringResource(R.string.reader_read_next), fontWeight = FontWeight.Bold) }
        } else {
            Text(stringResource(R.string.reader_no_next), color = DarkColors.textSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onBack,
                colors = ButtonDefaults.buttonColors(containerColor = DarkColors.accent, contentColor = DarkColors.onAccent),
            ) { Text(stringResource(R.string.reader_back_to_series), fontWeight = FontWeight.Bold) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderBars(
    glass: HazeState,
    manga: MangaEntity,
    chapter: ChapterEntity,
    page: Int,
    count: Int,
    rtl: Boolean,
    hasNext: Boolean,
    hasPrevious: Boolean,
    autoRunning: Boolean,
    bookmarked: Boolean,
    onBookmark: () -> Unit,
    onPage: () -> Unit,
    spreads: List<Spread>?,
    onBack: () -> Unit,
    onSeek: (Int) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOptions: () -> Unit,
    onChapters: () -> Unit,
    onAuto: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .fillMaxWidth()
                .sumikaGlass(glass, RoundedCornerShape(28.dp), GlassDark)
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(SumikaIcons.Back, stringResource(R.string.back), tint = Color.White) }
            // Tap the titles to open the chapter list.
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(onClick = onChapters).padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(manga.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        chapter.name, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(
                        SumikaIcons.Down, stringResource(R.string.reader_chapters),
                        tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(18.dp),
                    )
                }
            }
            IconButton(onClick = onBookmark) {
                Icon(
                    if (bookmarked) SumikaIcons.BookmarkSolid else SumikaIcons.Bookmark,
                    stringResource(if (bookmarked) R.string.chapter_bookmark_remove else R.string.chapter_bookmark),
                    tint = if (bookmarked) DarkColors.accent else Color.White,
                )
            }
            IconButton(onClick = onAuto) {
                Icon(
                    if (autoRunning) SumikaIcons.Pause else SumikaIcons.Play,
                    stringResource(if (autoRunning) R.string.reader_auto_pause else R.string.reader_auto_play),
                    tint = Color.White,
                )
            }
            IconButton(onClick = onOptions) { Icon(SumikaIcons.Sliders, stringResource(R.string.ropt_title), tint = Color.White) }
        }
        // Floating page bar: chapter buttons at the ends, page numbers around a slider with a mark per page.
        var dragging by remember { mutableStateOf<Float?>(null) }
        val shownPage = dragging?.roundToInt() ?: page
        val shownSpread = spreads?.getOrNull(findSpreadIndex(spreads, shownPage))
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            io.github.cascodombra.sumika.designsystem.components.GlassIconButton(
                SumikaIcons.Share, stringResource(R.string.page_actions), Modifier.align(Alignment.CenterEnd),
                source = glass, look = GlassDark, tint = Color.White, onClick = onPage,
            )
            if (dragging != null) Text(
                if (shownSpread != null && shownSpread.isPair) {
                    stringResource(R.string.reader_pages_of, shownSpread.first + 1, shownSpread.last + 1, count)
                } else {
                    stringResource(R.string.reader_page_of, shownPage + 1, count)
                },
                color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.sumikaGlass(glass, RoundedCornerShape(50), GlassDark)
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            )
            }
            Spacer(Modifier.height(8.dp))
            // In manga the bar runs right to left, like the pages.
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Row(
                    Modifier.fillMaxWidth().sumikaGlass(glass, RoundedCornerShape(28.dp), GlassDark)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChapterButton(
                        if (rtl) SumikaIcons.Next else SumikaIcons.Previous,
                        stringResource(R.string.reader_previous_chapter), hasPrevious, onPrevious,
                    )
                    Text(
                        if (shownSpread != null) formatSpreadShort(shownSpread) else "${shownPage + 1}",
                        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 6.dp),
                    )
                    io.github.cascodombra.sumika.designsystem.components.SumikaSlider(
                        track = Color.White.copy(alpha = 0.18f),
                        value = dragging ?: page.toFloat(),
                        onValueChange = { dragging = it },
                        onValueChangeFinished = {
                            dragging?.let { onSeek(it.roundToInt()) }
                            dragging = null
                        },
                        valueRange = 0f..(count - 1).coerceAtLeast(1).toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                    Text("$count", color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 6.dp))
                    ChapterButton(
                        if (rtl) SumikaIcons.Previous else SumikaIcons.Next,
                        stringResource(R.string.reader_next_chapter), hasNext, onNext,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChapterButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(if (enabled) Color.White.copy(alpha = 0.1f) else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = if (enabled) Color.White else Color.White.copy(alpha = 0.25f), modifier = Modifier.size(22.dp)) }
}

/** Scrollable list of the series' chapters; opens scrolled to the one being read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChapterListSheet(
    library: io.github.cascodombra.sumika.data.Library,
    mangaId: Long,
    currentId: Long,
    onDismiss: () -> Unit,
    onOpen: (Long) -> Unit,
) {
    val chapters by library.visibleChapters(mangaId).collectAsState(initial = null)
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(chapters != null) {
        val i = chapters?.indexOfFirst { it.id == currentId } ?: -1
        if (i > 2) listState.scrollToItem(i - 2)
    }
    GlassSheet(onDismissRequest = onDismiss, dark = true) {
        Text(
            stringResource(R.string.reader_chapters), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 20.dp, bottom = 8.dp),
        )
        androidx.compose.foundation.lazy.LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().height(520.dp),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp),
        ) {
            items(chapters.orEmpty(), key = { it.id }) { c ->
                val current = c.id == currentId
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(if (current) DarkColors.accent.copy(alpha = 0.18f) else Color.Transparent)
                        .clickable(enabled = !current) { onOpen(c.id) }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            c.name, color = if (c.read && !current) DarkColors.textSecondary else Color.White, fontSize = 15.sp,
                            fontWeight = if (current) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        val sub = listOfNotNull(
                            c.dateUpload.takeIf { it > 0 }?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) },
                            c.scanlator?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (sub.isNotEmpty()) Text(sub, color = DarkColors.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(10.dp))
                    if (c.bookmark) {
                        Icon(SumikaIcons.BookmarkSolid, stringResource(R.string.chapter_bookmarked), tint = DarkColors.accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    when {
                        current -> Text(stringResource(R.string.reader_reading_now), color = DarkColors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        c.read -> Text(stringResource(R.string.reader_read), color = DarkColors.textSecondary, fontSize = 12.sp)
                        c.lastPage > 0 -> Text(stringResource(R.string.reader_page_short, c.lastPage + 1), color = DarkColors.textSecondary, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
