package io.github.cascodombra.sumika.ui.settings

import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.cascodombra.sumika.ui.common.PageStack
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.AppIcon
import io.github.cascodombra.sumika.AppIcons
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.BuildConfig
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.designsystem.components.CardGroup
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.designsystem.components.LinkRow
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.OptionRow
import io.github.cascodombra.sumika.designsystem.components.PageHeader
import io.github.cascodombra.sumika.designsystem.components.ScreenHeader
import io.github.cascodombra.sumika.designsystem.components.SoftCard
import io.github.cascodombra.sumika.designsystem.components.SumikaLogo
import io.github.cascodombra.sumika.designsystem.components.SwitchRow
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeChoice
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.reader.ReaderPrefs
import io.github.cascodombra.sumika.tracking.Service
import io.github.cascodombra.sumika.ui.CheckUpdatesButton
import io.github.cascodombra.sumika.ui.UpdateRow
import io.github.cascodombra.sumika.ui.reader.ReaderOptions
import io.github.cascodombra.sumika.ui.stats.AnalyticsPage

/** Settings pages: the list shows them in three groups, each opens its own page. */
enum class SettingsPage(val title: Int, val icon: ImageVector, val group: Int) {
    READER(R.string.settings_reader, SumikaIcons.Book, R.string.settings_group_reading),
    PLAYER(R.string.settings_player, SumikaIcons.Player, R.string.settings_group_reading),
    DOWNLOADS(R.string.settings_downloads, SumikaIcons.Download, R.string.settings_group_reading),
    ANALYTICS(R.string.analytics_stats, SumikaIcons.Chart, R.string.settings_group_reading),
    LIBRARY(R.string.settings_library, SumikaIcons.Library, R.string.settings_group_library),
    TRACKING(R.string.settings_tracking, SumikaIcons.Tracking, R.string.settings_group_library),
    BACKUP(R.string.settings_backup, SumikaIcons.Backup, R.string.settings_group_library),
    STORAGE(R.string.settings_storage, SumikaIcons.Storage, R.string.settings_group_library),
    APPEARANCE(R.string.settings_appearance, SumikaIcons.Theme, R.string.settings_group_app),
    HOME(R.string.tab_home, SumikaIcons.Home, R.string.settings_group_app),
    LANGUAGE(R.string.settings_language, SumikaIcons.Globe, R.string.settings_group_app),
    EXTENSIONS(R.string.settings_extensions, SumikaIcons.Puzzle, R.string.settings_group_app),
    SECURITY(R.string.settings_security, SumikaIcons.Shield, R.string.settings_group_app),
    ABOUT(R.string.settings_about, SumikaIcons.Info, R.string.settings_group_app),
}

@Composable
fun SettingsScreen(page: SettingsPage?, onPage: (SettingsPage?) -> Unit) {
    // Indietro da una pagina torna all'elenco, non alla Home.
    BackHandler(enabled = page != null) { onPage(null) }
    val bottom = LocalBarInset.current + 24.dp

    PageStack(page, pageContent = { p -> SettingsPageContent(p, bottom) { onPage(null) } }) {
        LazyColumn(contentPadding = PaddingValues(bottom = bottom)) {
            item { ScreenHeader(stringResource(R.string.tab_settings)) }
            item { AppCard() }
            item(key = "update") { UpdateRow() }
            item(key = "space") { Spacer(Modifier.height(16.dp)) }
            SettingsPage.entries.groupBy { it.group }.forEach { (group, pages) ->
                item(key = "g-$group") {
                    CardGroup(stringResource(group), modifier = Modifier.padding(horizontal = 16.dp)) {
                        pages.forEach { p -> LinkRow(p.icon, stringResource(p.title), valueOf(p)) { onPage(p) } }
                        if (SettingsPage.ABOUT in pages) KofiRow()
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPageContent(page: SettingsPage, bottom: androidx.compose.ui.unit.Dp, onBack: () -> Unit) {
    when (page) {
        // Long lists of their own.
        SettingsPage.EXTENSIONS -> return ExtensionsPage(onBack)
        SettingsPage.ANALYTICS -> return AnalyticsPage(onBack)
        else -> Unit
    }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottom)) {
        item {
            PageHeader(stringResource(page.title), stringResource(R.string.back), onBack = onBack, inset = 16.dp)
            Spacer(Modifier.height(8.dp))
            when (page) {
                SettingsPage.APPEARANCE -> AppearancePage()
                SettingsPage.HOME -> HomeSettingsPage()
                SettingsPage.LANGUAGE -> LanguagePage()
                SettingsPage.ABOUT -> AboutPage()
                SettingsPage.READER -> {
                    val context = LocalContext.current
                    val settings by remember { ReaderPrefs.flow(context) }.collectAsState()
                    ReaderOptions(settings = settings, onChange = { ReaderPrefs.update(context, it) })
                }
                SettingsPage.PLAYER -> PlayerSettingsPage()
                SettingsPage.LIBRARY -> LibrarySettingsPage()
                SettingsPage.DOWNLOADS -> DownloadSettingsPage()
                SettingsPage.STORAGE -> StorageSettingsPage()
                SettingsPage.SECURITY -> SecuritySettingsPage()
                SettingsPage.TRACKING -> TrackingPage()
                SettingsPage.BACKUP -> BackupSettingsPage()
                SettingsPage.EXTENSIONS, SettingsPage.ANALYTICS -> Unit
            }
        }
    }
}

/** What the list says next to a page: only when there is something to know without opening it. */
@Composable
private fun valueOf(page: SettingsPage): String? = when (page) {
    SettingsPage.APPEARANCE -> stringResource(themeLabel(ThemeState.choice))
    SettingsPage.LANGUAGE -> stringResource(R.string.language_english)
    SettingsPage.EXTENSIONS -> extensionUpdatesLabel()
    SettingsPage.TRACKING -> {
        val connected by (LocalContext.current.applicationContext as SumikaApplication).tracking.connected.collectAsState()
        connected.joinToString(", ") { it.label }.ifEmpty { null }
    }
    else -> null
}

/** Pagina Ko-fi del progetto, la stessa di Hybris. */
const val KOFI_URL = "https://ko-fi.com/cascodombra"

/** Sostieni il progetto su Ko-fi (apre il browser). */
@Composable
private fun KofiRow() {
    val uri = LocalUriHandler.current
    LinkRow(SumikaIcons.Cup, stringResource(R.string.kofi_group), "Ko-fi") {
        try {
            uri.openUri(KOFI_URL)
        } catch (_: IllegalArgumentException) {
            // Nessun browser installato: non si apre niente.
        }
    }
}

/** Scheda in cima alle impostazioni: l'icona scelta, nome e versione. */
@Composable
private fun AppCard() {
    val context = LocalContext.current
    val icon = remember { AppIcons.current(context) }
    SoftCard(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        IconTile(icon, 52.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Sumika", color = SumikaColors.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME), color = SumikaColors.textSecondary, fontSize = 13.sp)
        }
    }
}

/** The launcher icon drawn like the launcher draws it. */
@Composable
private fun IconTile(icon: AppIcon, size: Dp, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(size * 0.28f)
    Box(
        modifier.size(size).clip(shape).background(icon.background).border(1.dp, SumikaColors.textPrimary.copy(alpha = 0.12f), shape),
        contentAlignment = Alignment.Center,
    ) { SumikaLogo(size * 0.6f, tint = icon.mark) }
}

fun themeLabel(choice: ThemeChoice): Int = when (choice) {
    ThemeChoice.DARK -> R.string.theme_dark
    ThemeChoice.INDIGO -> R.string.theme_indigo
    ThemeChoice.PLUM -> R.string.theme_plum
    ThemeChoice.WHITE -> R.string.theme_white
    ThemeChoice.PINK -> R.string.theme_pink
    ThemeChoice.GREEN -> R.string.theme_green
}

/** Aspetto: tema (o due, uno per il giorno e uno per la notte), colori delle copertine, icona dell'app. */
@Composable
private fun AppearancePage() {
    val context = LocalContext.current
    CardGroup {
        SwitchRow(stringResource(R.string.appearance_follow_system), stringResource(R.string.appearance_follow_system_hint), ThemeState.followSystem) {
            ThemeState.followSystem = it
            AppPrefs.saveTheme(context)
        }
        SwitchRow(stringResource(R.string.appearance_cover_colors), stringResource(R.string.appearance_cover_colors_hint), ThemeState.coverColors) {
            ThemeState.coverColors = it
            AppPrefs.setCoverColors(context, it)
        }
    }
    ThemeTiles(stringResource(R.string.appearance_dark_themes), ThemeChoice.entries.filter { !it.light })
    ThemeTiles(stringResource(R.string.appearance_light_themes), ThemeChoice.entries.filter { it.light })
    Text(
        stringResource(R.string.appearance_reader_note), color = SumikaColors.textSecondary, fontSize = 13.sp,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp),
    )
    AppIconPicker()
}

@Composable
private fun ThemeTiles(title: String, themes: List<ThemeChoice>) {
    val context = LocalContext.current
    Text(
        title, color = SumikaColors.textSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
    )
    Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        themes.forEach { t ->
            // Following the system, one dark and one light theme are chosen at the same time.
            val selected = if (ThemeState.followSystem) t == ThemeState.darkPick || t == ThemeState.lightPick else t == ThemeState.choice
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                    .selectable(selected, role = Role.RadioButton) {
                        ThemeState.pick(t)
                        AppPrefs.saveTheme(context)
                    }
                    .padding(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ThemePreview(t, selected)
                Text(
                    stringResource(themeLabel(t)),
                    color = if (selected) SumikaColors.textPrimary else SumikaColors.textSecondary,
                    fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }
}

/** A tiny Home page in the colours of the theme. */
@Composable
private fun ThemePreview(theme: ThemeChoice, selected: Boolean) {
    val p = theme.palette
    val shape = RoundedCornerShape(18.dp)
    Box(
        Modifier.fillMaxWidth().height(116.dp).clip(shape).background(p.background)
            .border(if (selected) 2.5.dp else 1.dp, if (selected) SumikaColors.accent else SumikaColors.outline, shape)
            .padding(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(38.dp, 7.dp).clip(CircleShape).background(p.textPrimary))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(7.dp)).background(p.accent))
                Box(Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(7.dp)).background(p.elevatedSurface))
            }
            Box(Modifier.size(30.dp, 5.dp).clip(CircleShape).background(p.textSecondary))
        }
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(16.dp).clip(CircleShape).background(p.cardSurface).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(4) { i -> Box(Modifier.size(5.dp).clip(CircleShape).background(if (i == 0) p.accent else p.textSecondary)) }
        }
        if (selected) Box(
            Modifier.align(Alignment.TopEnd).size(22.dp).clip(CircleShape).background(p.accent), contentAlignment = Alignment.Center,
        ) { Icon(SumikaIcons.Done, contentDescription = null, tint = p.onAccent, modifier = Modifier.size(15.dp)) }
    }
}

/** Launcher icon: every variant as the launcher shows it. */
@Composable
private fun AppIconPicker() {
    val context = LocalContext.current
    var current by remember { mutableStateOf(AppIcons.current(context)) }
    CardGroup(stringResource(R.string.appearance_icon), note = stringResource(R.string.appearance_icon_hint)) {
        AppIcon.entries.chunked(4).forEach { line ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                line.forEach { icon ->
                    val selected = current == icon
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                            .selectable(selected, role = Role.RadioButton) {
                                if (!selected) {
                                    AppIcons.set(context, icon)
                                    current = icon
                                }
                            }
                            .padding(vertical = 8.dp),
                    ) {
                        Box(
                            Modifier.border(2.dp, if (selected) SumikaColors.accent else Color.Transparent, RoundedCornerShape(20.dp)).padding(4.dp),
                        ) { IconTile(icon, 54.dp) }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(iconLabel(icon)),
                            color = if (selected) SumikaColors.textPrimary else SumikaColors.textSecondary,
                            fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

private fun iconLabel(i: AppIcon): Int = when (i) {
    AppIcon.INK -> R.string.logo_ink
    AppIcon.PAPER -> R.string.logo_paper
    AppIcon.CRIMSON -> R.string.theme_crimson
    AppIcon.AMBER -> R.string.theme_amber
    AppIcon.GREEN -> R.string.theme_green
    AppIcon.INDIGO -> R.string.theme_indigo
    AppIcon.LAVENDER -> R.string.theme_lavender
    AppIcon.CYAN -> R.string.theme_cyan
}

@Composable
private fun TrackingPage() {
    val app = LocalContext.current.applicationContext as SumikaApplication
    val accounts = app.tracking
    val pulls by io.github.cascodombra.sumika.tracking.TrackPull.state.collectAsState()
    val connected by accounts.connected.collectAsState()
    var leaving by remember { mutableStateOf<Service?>(null) }
    CardGroup(note = stringResource(R.string.tracking_note)) {
        Service.entries.forEach { service ->
            val active = service in connected
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(if (service == Service.ANILIST) Color(0xFF0B1622) else Color(0xFF2E51A2)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (service == Service.ANILIST) "AL" else "MAL", fontSize = if (service == Service.ANILIST) 16.sp else 13.sp,
                        color = if (service == Service.ANILIST) Color(0xFF3DB4F2) else Color.White, fontWeight = FontWeight.Black,
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(service.label, color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Text(
                        stringResource(if (active) R.string.tracking_connected else R.string.tracking_not_connected),
                        color = SumikaColors.textSecondary, fontSize = 13.sp,
                    )
                }
                TextButton(onClick = { if (active) leaving = service else accounts.login(service) }) {
                    Text(
                        stringResource(if (active) R.string.tracking_disconnect else R.string.tracking_connect),
                        color = if (active) SumikaColors.danger else SumikaColors.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (active) {
                var pull by remember { mutableStateOf(AppPrefs.trackPull(app, service.name)) }
                SwitchRow(
                    stringResource(R.string.tracking_pull, service.label),
                    listOfNotNull(stringResource(R.string.tracking_pull_hint, service.label), if (pull) pullLine(pulls[service], service) else null).joinToString("\n"),
                    pull,
                ) { on ->
                    pull = on
                    AppPrefs.setTrackPull(app, service.name, on)
                    if (on) io.github.cascodombra.sumika.tracking.TrackPull.start(app, service)
                }
            }
        }
    }
    leaving?.let { service ->
        GlassDialog(
            onDismissRequest = { leaving = null },
            title = { Text(stringResource(R.string.tracking_disconnect_title, service.label)) },
            text = { Text(stringResource(R.string.tracking_disconnect_body)) },
            confirmButton = {
                TextButton(onClick = {
                    leaving = null
                    accounts.logout(service)
                }) { Text(stringResource(R.string.tracking_disconnect), color = SumikaColors.danger, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { leaving = null }) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) } },
        )
    }
}

/** What the last look at the account did, under its switch. */
@Composable
private fun pullLine(state: io.github.cascodombra.sumika.tracking.PullState?, service: Service): String? = when {
    state == null -> null
    state.running -> stringResource(R.string.tracking_pull_running)
    state.failed -> stringResource(R.string.tracking_pull_failed, service.label)
    state.linked == 0 -> stringResource(R.string.tracking_pull_no_links)
    state.marked == 0 -> stringResource(R.string.tracking_pull_none)
    else -> androidx.compose.ui.res.pluralStringResource(R.plurals.tracking_pull_marked, state.marked, state.marked)
}

/**
 * Lingua: per ora l'app è solo in inglese (regola del progetto); le traduzioni arrivano in una
 * fase apposita, poi qui tornerà il collegamento alla lingua per app di Android 13+.
 */
@Composable
private fun LanguagePage() {
    CardGroup(note = stringResource(R.string.language_english_only)) {
        OptionRow(stringResource(R.string.language_english), selected = true) {}
    }
}

@Composable
private fun AboutPage() {
    CardGroup {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text("Sumika ${BuildConfig.VERSION_NAME}", color = SumikaColors.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.about_tagline), color = SumikaColors.textSecondary, fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            // Updates right under the version they compare with.
            CheckUpdatesButton()
        }
    }
    CardGroup(stringResource(R.string.about_license)) {
        Text(
            stringResource(R.string.about_license_body), color = SumikaColors.textSecondary, fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

/** "2 extension updates available" when the current mode has some, else null. */
@Composable
private fun extensionUpdatesLabel(): String? {
    val context = LocalContext.current
    val app = context.applicationContext as io.github.cascodombra.sumika.SumikaApplication
    val mode by remember { io.github.cascodombra.sumika.mode.ModeStore.flow(context) }.collectAsStateWithLifecycle(null)
    val anime = mode == io.github.cascodombra.sumika.ContentMode.ANIME
    val manager = remember(anime) { if (anime) app.animeEngine().extensions else app.extensions }
    val updates by manager.updates.collectAsStateWithLifecycle(emptyList<io.github.cascodombra.sumika.extension.repo.Available>())
    val n = updates.count()
    return if (n == 0) null
    else androidx.compose.ui.res.pluralStringResource(R.plurals.ext_updates_available, n, n)
}
