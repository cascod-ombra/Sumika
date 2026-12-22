package io.github.cascodombra.sumika.ui

import androidx.compose.foundation.layout.asPaddingValues
import io.github.cascodombra.sumika.designsystem.components.TrackWindowBlur
import io.github.cascodombra.sumika.designsystem.components.LocalGlassSource
import io.github.cascodombra.sumika.designsystem.components.Glass
import io.github.cascodombra.sumika.ui.common.KeepAliveHost

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.ContentMode
import io.github.cascodombra.sumika.designsystem.components.SegmentedSwitch
import io.github.cascodombra.sumika.mode.ModeStore
import io.github.cascodombra.sumika.ui.anime.AnimeDetailOverlay
import io.github.cascodombra.sumika.ui.anime.AnimeExplore
import io.github.cascodombra.sumika.ui.anime.AnimeNav
import io.github.cascodombra.sumika.ui.anime.AnimeHome
import io.github.cascodombra.sumika.ui.anime.AnimeLibrary
import io.github.cascodombra.sumika.ui.anime.AnimeOverlays
import io.github.cascodombra.sumika.ui.explore.ExploreRequest
import io.github.cascodombra.sumika.ui.home.HomeHeader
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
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
import io.github.cascodombra.sumika.SumikaApplication
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

/** Schede in basso: icona a contorno, piena quando la scheda è aperta. */
enum class Tab(val label: Int, val icon: ImageVector, val selectedIcon: ImageVector) {
    HOME(R.string.tab_home, Icons.Outlined.Home, Icons.Filled.Home),
    EXPLORE(R.string.tab_explore, Icons.Outlined.Explore, Icons.Filled.Explore),
    LIBRARY(R.string.tab_library, Icons.Outlined.CollectionsBookmark, Icons.Filled.CollectionsBookmark),
    SETTINGS(R.string.tab_settings, Icons.Outlined.Settings, Icons.Filled.Settings),
}

/** One screen of the tab bar in one mode. */
private data class ScreenKey(val tab: Tab, val anime: Boolean)

/** Altezza della barra delle schede e margine dal fondo. */
private val TabBarHeight = 60.dp
private val TabBarMargin = 12.dp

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

    // The anime engine sleeps in manga mode: created on the first switch to Anime, released on the way back.
    LaunchedEffect(mode) {
        when (mode) {
            ContentMode.ANIME -> { app.cancelAnimeEngineRelease(); app.animeEngine() }
            ContentMode.MANGA -> { AnimeNav.reset(); app.releaseAnimeEngineLater() }
            null -> Unit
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

    BackHandler(
        enabled = tab != Tab.HOME && settingsPage == null && openManga == null && libraryPage == null &&
            AnimeNav.openAnime == null && AnimeNav.libraryPage == null && AnimeNav.playEpisode == null,
    ) { tab = Tab.HOME }
    BackHandler(enabled = libraryPage != null && openManga == null && openChapter == null) { libraryPage = null }
    BackHandler(enabled = openManga != null && openChapter == null) { openManga = null }

    val modeSwitch: @Composable () -> Unit = {
        SegmentedSwitch(
            options = listOf(stringResource(R.string.mode_manga), stringResource(R.string.mode_anime)),
            selected = if (mode == ContentMode.ANIME) 1 else 0,
            onSelect = { i ->
                val next = if (i == 1) ContentMode.ANIME else ContentMode.MANGA
                if (next != mode) {
                    libraryPage = null
                    openManga = null
                    AnimeNav.reset()
                    scope.launch { ModeStore.set(context, next) }
                }
            },
            modifier = Modifier.width(196.dp),
        )
    }

    TrackWindowBlur()
    // Space taken at the bottom by the floating bar and by the system one, so the end of a list clears both.
    val barInset = TabBarHeight + TabBarMargin * 2 + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    CompositionLocalProvider(LocalGlassSource provides hazeState, LocalBarInset provides barInset) {
    Box(Modifier.fillMaxSize().background(SumikaColors.background)) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .background(SumikaColors.background)
                    .statusBarsPadding(),
            ) {
                val anime = mode == ContentMode.ANIME
                // Screens already visited stay asleep instead of being rebuilt on every tab or mode switch;
                // anime ones go when the anime engine is released.
                val here = ScreenKey(tab, anime)
                if (mode != null && here !in visited) visited += here
                LaunchedEffect(animeAlive) { if (!animeAlive && !anime) visited.removeAll { it.anime } }
                if (mode != null) KeepAliveHost(here, visited.toList()) { (screenTab, screenAnime) -> when (screenTab) {
                    Tab.HOME -> if (screenAnime) {
                        AnimeHome(header = { HomeHeader(modeSwitch) }, onOpenExplore = { tab = Tab.EXPLORE }, onOpenLibrary = { tab = Tab.LIBRARY })
                    } else if (mode != null) {
                        MangaHome(
                            header = { HomeHeader(modeSwitch) },
                            onOpenManga = { openManga = it },
                            onRead = { openChapter = it },
                            onSeeHistory = { tab = Tab.LIBRARY; libraryPage = LibraryPage.HISTORY },
                            onSeeUpdates = { tab = Tab.LIBRARY; libraryPage = LibraryPage.UPDATES },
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
            }
            if (tab == Tab.LIBRARY && mode == ContentMode.MANGA) {
                libraryPage?.let { page ->
                    Box(Modifier.fillMaxSize().hazeSource(hazeState)) {
                        val back = { libraryPage = null }
                        when (page) {
                            LibraryPage.UPDATES -> UpdatesPage(back, onOpenManga = { openManga = it }, onRead = { openChapter = it })
                            LibraryPage.HISTORY -> HistoryPage(back, onOpenManga = { openManga = it }, onRead = { openChapter = it })
                            LibraryPage.DOWNLOADS -> DownloadsPage(back)
                            LibraryPage.CATEGORIES -> CategoriesPage(back)
                        }
                    }
                }
            }
        }
        if (mode == ContentMode.ANIME && AnimeNav.openAnime != null) {
            Box(Modifier.fillMaxSize().hazeSource(hazeState)) {
                AnimeDetailOverlay(
                    onGlobalSearch = { AnimeNav.openAnime = null; AnimeNav.pendingSearch = it; tab = Tab.EXPLORE },
                    onTag = { source, tag -> AnimeNav.openAnime = null; AnimeNav.pendingTag = source to tag; tab = Tab.EXPLORE },
                )
            }
        }
        openManga?.let { id ->
            Box(Modifier.fillMaxSize().hazeSource(hazeState)) {
                MangaScreen(
                    mangaId = id, onBack = { openManga = null }, onRead = { openChapter = it }, onOpenManga = { openManga = it },
                    onGlobalSearch = { openManga = null; tab = Tab.EXPLORE; exploreRequest = ExploreRequest.Search(it) },
                    onTag = { source, tag -> openManga = null; tab = Tab.EXPLORE; exploreRequest = ExploreRequest.Tag(source, tag) },
                )
            }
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
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 16.dp, vertical = TabBarMargin)
                .sumikaGlass(hazeState),
        )
        openChapter?.let { id -> io.github.cascodombra.sumika.designsystem.theme.SumikaDarkTheme { ReaderScreen(startChapterId = id, onBack = { openChapter = null }) } }
        if (mode == ContentMode.ANIME) AnimeOverlays()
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
            val color by animateColorAsState(if (isSelected) Glass.onPill else SumikaColors.textPrimary.copy(alpha = 0.82f), label = "tabColor")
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
                Icon(if (isSelected) t.selectedIcon else t.icon, contentDescription = label, tint = color, modifier = Modifier.size(24.dp))
                Spacer(Modifier.height(1.dp))
                Text(
                    label,
                    color = color,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    maxLines = 1,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}
