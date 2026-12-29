package io.github.cascodombra.sumika.ui

import io.github.cascodombra.sumika.ui.site.SiteDoor
import io.github.cascodombra.sumika.ui.site.SiteScreen
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.outlined.Explore
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.compose.foundation.layout.asPaddingValues
import io.github.cascodombra.sumika.designsystem.components.TrackWindowBlur
import io.github.cascodombra.sumika.designsystem.components.LocalGlassSource
import io.github.cascodombra.sumika.designsystem.components.Glass
import io.github.cascodombra.sumika.ui.common.KeepAliveHost

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.ContentMode
import io.github.cascodombra.sumika.designsystem.components.SegmentedSwitch
import io.github.cascodombra.sumika.mode.ModeStore
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.designsystem.components.BeatVeil
import io.github.cascodombra.sumika.designsystem.components.VEIL_BEAT_MS
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import io.github.cascodombra.sumika.ui.anime.AnimeDetailOverlay
import io.github.cascodombra.sumika.ui.anime.AnimeExplore
import io.github.cascodombra.sumika.ui.anime.AnimeNav
import io.github.cascodombra.sumika.ui.anime.AnimeHome
import io.github.cascodombra.sumika.ui.anime.AnimeLibrary
import io.github.cascodombra.sumika.ui.anime.AnimeOverlays
import io.github.cascodombra.sumika.ui.explore.ExploreRequest
import io.github.cascodombra.sumika.ui.anime.AnimeLibrarySubPage
import io.github.cascodombra.sumika.ui.common.PageHost
import io.github.cascodombra.sumika.ui.common.PageMotion
import io.github.cascodombra.sumika.ui.home.HomeHeader
import io.github.cascodombra.sumika.ui.home.HomeHeaderHeight
import io.github.cascodombra.sumika.ui.home.HomePrefs
import io.github.cascodombra.sumika.ui.home.MangaHome
import io.github.cascodombra.sumika.ui.library.CategoriesPage
import io.github.cascodombra.sumika.ui.library.DownloadsPage
import io.github.cascodombra.sumika.ui.library.HistoryPage
import io.github.cascodombra.sumika.ui.library.LibraryPage
import io.github.cascodombra.sumika.ui.library.LibraryScreen
import io.github.cascodombra.sumika.ui.library.UpdatesPage
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import io.github.cascodombra.sumika.ui.common.steadyStatusBarPadding
import io.github.cascodombra.sumika.ui.common.steadyNavigationBar
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.LaunchSplash
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.sumikaGlass
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.settings.SettingsPage
import io.github.cascodombra.sumika.ui.settings.SettingsScreen
import io.github.cascodombra.sumika.ui.explore.ExploreScreen
import io.github.cascodombra.sumika.ui.manga.MangaScreen
import io.github.cascodombra.sumika.ui.reader.ReaderScreen
import io.github.cascodombra.sumika.anime.tv.TvKeeper
import io.github.cascodombra.sumika.ui.anime.TvBar
import io.github.cascodombra.sumika.ui.anime.TvBarHeight
import io.github.cascodombra.sumika.SumikaApplication
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

/** Schede in basso: icona a contorno, piena quando la scheda è aperta. */
enum class Tab(val label: Int, val icon: ImageVector, val selectedIcon: ImageVector) {
    HOME(R.string.tab_home, SumikaIcons.Home, SumikaIcons.HomeSolid),
    EXPLORE(R.string.tab_explore, Icons.Outlined.Explore, Icons.Filled.Explore),
    LIBRARY(R.string.tab_library, SumikaIcons.Library, SumikaIcons.LibrarySolid),
    SETTINGS(R.string.tab_settings, SumikaIcons.Settings, SumikaIcons.SettingsSolid),
}

/** One screen of the tab bar in one mode. */
private data class ScreenKey(val tab: Tab, val anime: Boolean)

/** Altezza della barra delle schede e margine dal fondo. */
private val TabBarHeight = 60.dp
private val TabBarSide = 20.dp
private val TabBarMargin = 8.dp

/** Time the thumb of the Manga | Anime switch takes to slide. */
private const val SWITCH_SLIDE_MS = 260L

@Composable
fun SumikaApp(showSplash: Boolean, openUpdates: Boolean = false, onUpdatesOpened: () -> Unit = {}) {
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var settingsPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var splash by rememberSaveable { mutableStateOf(showSplash) }
    // Pages opened over the tabs: a library page, the series (with the tab bar) and the reader (full screen).
    var libraryPage by rememberSaveable { mutableStateOf<LibraryPage?>(null) }
    var openManga by rememberSaveable { mutableStateOf<Long?>(null) }
    var openChapter by rememberSaveable { mutableStateOf<Long?>(null) }
    var exploreRequest by remember { mutableStateOf<ExploreRequest?>(null) }
    val hazeState = rememberHazeState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = context.applicationContext as SumikaApplication
    val library = app.library
    val mode by remember { ModeStore.flow(context) }.collectAsStateWithLifecycle(null)
    val animeAlive by app.animeEngineAlive.collectAsStateWithLifecycle()
    val visited = remember { mutableStateListOf<ScreenKey>() }
    val showManga: (Source, SManga) -> Unit = { source, manga ->
        scope.launch { openManga = library.open(source, manga) }
    }

    // The side on screen: it follows [mode], but only once what it needs is ready.
    var shown by remember { mutableStateOf<ContentMode?>(null) }
    var beating by remember { mutableStateOf(false) }

    // The anime engine sleeps in manga mode: created on the first switch to Anime, released on the way back.
    // The first time a side is opened its page takes a few tenths of a second to build. The logo beats meanwhile:
    // first the switch slides, then the engine is made in the background, and only then the page is built.
    LaunchedEffect(mode) {
        val next = mode ?: return@LaunchedEffect
        val anime = next == ContentMode.ANIME
        if (anime) app.cancelAnimeEngineRelease() else { AnimeNav.reset(); app.releaseAnimeEngineLater() }
        val first = shown != null && shown != next && ScreenKey(tab, anime) !in visited
        beating = first
        val start = System.nanoTime()
        if (first) delay(SWITCH_SLIDE_MS)
        if (anime) withContext(Dispatchers.Default) { app.animeEngine() }
        shown = next
        if (first) {
            repeat(3) { withFrameNanos { } }
            delay((VEIL_BEAT_MS - (System.nanoTime() - start) / 1_000_000).coerceAtLeast(0))
            beating = false
        }
    }

    // Tapping the "new chapters" notification opens the Updates page.
    LaunchedEffect(openUpdates) {
        if (openUpdates) {
            tab = Tab.LIBRARY
            libraryPage = LibraryPage.UPDATES
            openManga = null
            openChapter = null
            onUpdatesOpened()
        }
    }

    // First, so every other handler comes before it. Back from a main page would close the activity and end the
    // incognito session with it: the session ends when it is turned off or when the app is closed for good.
    val incognito by Incognito.session.collectAsStateWithLifecycle()
    val activity = androidx.activity.compose.LocalActivity.current
    BackHandler(enabled = incognito != null) { activity?.moveTaskToBack(true) }
    BackHandler(
        enabled = tab != Tab.HOME && settingsPage == null && openManga == null && libraryPage == null &&
            AnimeNav.openAnime == null && AnimeNav.libraryPage == null && AnimeNav.playEpisode == null,
    ) { tab = Tab.HOME }
    BackHandler(enabled = libraryPage != null && openManga == null && openChapter == null) { libraryPage = null }
    BackHandler(enabled = openManga != null && openChapter == null) { openManga = null }

    val switchMode: (ContentMode) -> Unit = { next ->
        libraryPage = null
        openManga = null
        AnimeNav.reset()
        scope.launch { ModeStore.set(context, next) }
    }
    // "Manga only" and "Anime only" in Settings › Home: the other side is left at once, wherever the choice came from.
    val only = HomePrefs.rememberSwitch().only
    LaunchedEffect(only, mode) { if (only != null && mode != null && mode != only) switchMode(only) }

    val modeSwitch: @Composable () -> Unit = {
        SegmentedSwitch(
            options = listOf(stringResource(R.string.mode_manga), stringResource(R.string.mode_anime)),
            selected = if (mode == ContentMode.ANIME) 1 else 0,
            onSelect = { i ->
                val next = if (i == 1) ContentMode.ANIME else ContentMode.MANGA
                if (next != mode) switchMode(next)
            },
            modifier = Modifier.widthIn(max = 196.dp).fillMaxWidth(),
        )
    }

    // By [mode], not by the page on screen: while the switch is sliding that is still the side being left.
    val typeToSearch = {
        if (mode == ContentMode.ANIME) AnimeNav.pendingTyping = true else exploreRequest = ExploreRequest.Type
        tab = Tab.EXPLORE
    }
    // Left before Explore was there to answer: it must not open the keyboard on a later visit, nor leave it over another tab.
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(tab) {
        if (tab != Tab.EXPLORE) {
            AnimeNav.pendingTyping = false
            if (exploreRequest == ExploreRequest.Type) exploreRequest = null
            keyboard?.hide()
        }
    }

    TrackWindowBlur()
    // Another page is open over the tab: Back is that page's, and the keyboard of a search left under it goes away.
    // Only what is really shown: a page asked for on the other side stays out of sight.
    val covered = openManga != null || openChapter != null || if (shown == ContentMode.ANIME) {
        AnimeNav.openAnime != null || AnimeNav.libraryPage != null || AnimeNav.playEpisode != null
    } else libraryPage != null
    LaunchedEffect(covered) { if (covered) keyboard?.hide() }
    // Space taken at the bottom by the floating bar and by the system one, so the end of a list clears both.
    val onTelevision by TvKeeper.shown.collectAsStateWithLifecycle()
    val barInset = TabBarHeight + TabBarMargin * 2 + (if (onTelevision != null) TvBarHeight + TabBarMargin else 0.dp) + steadyNavigationBar.asPaddingValues().calculateBottomPadding()
    CompositionLocalProvider(LocalGlassSource provides hazeState, LocalBarInset provides barInset) {
    Box(Modifier.fillMaxSize().background(SumikaColors.background)) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .background(SumikaColors.background)
                    .steadyStatusBarPadding(),
            ) {
                val anime = shown == ContentMode.ANIME
                // Screens already visited stay asleep instead of being rebuilt on every tab or mode switch;
                // anime ones go when the anime engine is released.
                val here = ScreenKey(tab, anime)
                if (shown != null && here !in visited) visited += here
                LaunchedEffect(animeAlive) { if (!animeAlive && !anime) visited.removeAll { it.anime } }
                if (shown != null) KeepAliveHost(here, visited.toList(), covered) { (screenTab, screenAnime) -> when (screenTab) {
                    Tab.HOME -> if (screenAnime) {
                        AnimeHome(header = { HomeHeader(typeToSearch, modeSwitch) }, onOpenExplore = { tab = Tab.EXPLORE })
                    } else if (shown != null) {
                        MangaHome(
                            header = { HomeHeader(typeToSearch, modeSwitch) },
                            onOpenManga = { openManga = it },
                            onRead = { openChapter = it },
                            onSeeHistory = { libraryPage = LibraryPage.HISTORY },
                            onSeeUpdates = { libraryPage = LibraryPage.UPDATES },
                            onOpenCatalogManga = showManga,
                            onBrowseSource = { tab = Tab.EXPLORE; exploreRequest = ExploreRequest.Browse(it) },
                            onSearch = { tab = Tab.EXPLORE; exploreRequest = ExploreRequest.Search(it) },
                        )
                    }
                    Tab.EXPLORE -> if (screenAnime) {
                        AnimeExplore(onOpenExtensions = { settingsPage = SettingsPage.EXTENSIONS; tab = Tab.SETTINGS })
                    } else {
                        ExploreScreen(
                            onOpenExtensions = { settingsPage = SettingsPage.EXTENSIONS; tab = Tab.SETTINGS },
                            onOpenManga = showManga,
                            pending = exploreRequest,
                            onPendingConsumed = { exploreRequest = null },
                        )
                    }
                    Tab.LIBRARY -> if (screenAnime) {
                        AnimeLibrary()
                    } else {
                        LibraryScreen(onOpenManga = { openManga = it }, onPage = { libraryPage = it })
                    }
                    Tab.SETTINGS -> SettingsScreen(page = settingsPage, onPage = { settingsPage = it })
                } }
                // Under the header, where the switch goes on sliding.
                androidx.compose.animation.AnimatedVisibility(
                    beating && tab == Tab.HOME, Modifier.fillMaxSize().padding(top = HomeHeaderHeight),
                    enter = fadeIn(tween(120)), exit = fadeOut(tween(180)),
                ) { BeatVeil(Modifier.fillMaxSize()) }
            }
            PageHost(libraryPage.takeIf { shown != ContentMode.ANIME }, hazeState) { page ->
                val back = { libraryPage = null }
                when (page) {
                    LibraryPage.UPDATES -> UpdatesPage(back, onOpenManga = { openManga = it }, onRead = { openChapter = it })
                    LibraryPage.HISTORY -> HistoryPage(back, onOpenManga = { openManga = it }, onRead = { openChapter = it })
                    LibraryPage.DOWNLOADS -> DownloadsPage(back, onOpenManga = { openManga = it })
                    LibraryPage.CATEGORIES -> CategoriesPage(back)
                }
            }
            PageHost(AnimeNav.libraryPage.takeIf { shown == ContentMode.ANIME }, hazeState) { AnimeLibrarySubPage(it) }
        }
        PageHost(AnimeNav.openAnime.takeIf { shown == ContentMode.ANIME }, hazeState) { id ->
            key(id) { AnimeDetailOverlay(
                id,
                onGlobalSearch = { AnimeNav.openAnime = null; AnimeNav.libraryPage = null; AnimeNav.pendingSearch = it; tab = Tab.EXPLORE },
                onTag = { source, tag -> AnimeNav.openAnime = null; AnimeNav.libraryPage = null; AnimeNav.pendingTag = source to tag; tab = Tab.EXPLORE },
            ) }
        }
        PageHost(openManga, hazeState) { id ->
            key(id) { MangaScreen(
                mangaId = id, onBack = { openManga = null }, onRead = { openChapter = it }, onOpenManga = { openManga = it },
                onGlobalSearch = { openManga = null; libraryPage = null; tab = Tab.EXPLORE; exploreRequest = ExploreRequest.Search(it) },
                onTag = { source, tag -> openManga = null; libraryPage = null; tab = Tab.EXPLORE; exploreRequest = ExploreRequest.Tag(source, tag) },
            ) }
        }
        GlassTabBar(
            selected = tab,
            onSelect = { t ->
                openManga = null
                libraryPage = null
                AnimeNav.openAnime = null
                AnimeNav.libraryPage = null
                // Un secondo tocco su Impostazioni torna all'elenco delle categorie.
                if (t == Tab.SETTINGS && tab == Tab.SETTINGS) settingsPage = null
                tab = t
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(steadyNavigationBar)
                .padding(horizontal = TabBarSide, vertical = TabBarMargin)
                .sumikaGlass(hazeState),
        )
        onTelevision?.let { now ->
            TvBar(
                now,
                // With "Manga only" there is no anime side to open: it can still be paused and stopped.
                onOpen = {
                    if (mode != ContentMode.ANIME) switchMode(ContentMode.ANIME)
                    AnimeNav.playEpisode = now.episodeId
                }.takeIf { only != ContentMode.MANGA },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(steadyNavigationBar)
                    .padding(start = TabBarSide, end = TabBarSide, bottom = TabBarHeight + TabBarMargin * 2)
                    .sumikaGlass(hazeState),
            )
        }
        PageHost(openChapter, motion = PageMotion.FADE) { id -> io.github.cascodombra.sumika.designsystem.theme.SumikaDarkTheme { key(id) { ReaderScreen(startChapterId = id, onBack = { openChapter = null }) } } }
        if (shown == ContentMode.ANIME) AnimeOverlays()
        // Over everything, because any screen may need it: the site asking to see a person, or opened from a menu.
        PageHost(SiteDoor.visit) { visit -> key(visit) { SiteScreen(visit, onClose = { SiteDoor.close(it) }) } }
        UpdateDialog()
        if (splash) LaunchSplash(onDone = { splash = false })
    }
    }
}

@Composable
private fun GlassTabBar(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().height(TabBarHeight).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Tab.entries.forEach { t ->
            val isSelected = t == selected
            val color by animateColorAsState(if (isSelected) Glass.onPill else SumikaColors.textPrimary, label = "tabColor")
            val pill by animateColorAsState(if (isSelected) Glass.pill else Glass.pill.copy(alpha = 0f), label = "tabPill")
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale by animateFloatAsState(if (pressed) 0.88f else 1f, label = "tabPress")
            val label = stringResource(t.label)
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .background(pill, RoundedCornerShape(50))
                    .clickable(interactionSource = interaction, indication = null) { onSelect(t) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(if (isSelected) t.selectedIcon else t.icon, contentDescription = label, tint = color, modifier = Modifier.size(25.dp))
                Spacer(Modifier.height(1.dp))
                Text(
                    label,
                    color = SumikaColors.textPrimary,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    maxLines = 1,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}
