package io.github.cascodombra.sumika.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.tracking.Service
import io.github.cascodombra.sumika.SumikaApplication
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import io.github.cascodombra.sumika.reader.ReaderPrefs
import io.github.cascodombra.sumika.ui.reader.ReaderOptions
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.BuildConfig
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.ui.CheckUpdatesButton
import io.github.cascodombra.sumika.ui.UpdateRow
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.GroupTitle
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.NavigationRow
import io.github.cascodombra.sumika.designsystem.components.PageHeader
import io.github.cascodombra.sumika.designsystem.components.ScreenHeader
import io.github.cascodombra.sumika.designsystem.components.SoftCard
import io.github.cascodombra.sumika.designsystem.components.SumikaLogo
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeChoice
import io.github.cascodombra.sumika.designsystem.components.LogoColor
import io.github.cascodombra.sumika.designsystem.components.LogoState
import io.github.cascodombra.sumika.AppIcon
import io.github.cascodombra.sumika.AppIcons
import io.github.cascodombra.sumika.designsystem.theme.ThemeState

/**
 * Pagine delle impostazioni: l'elenco mostra le categorie raggruppate, ognuna apre la sua pagina.
 * [phase] = fase del piano in cui la pagina diventa vera (0 = già pronta).
 */
enum class SettingsPage(
    val title: Int,
    val subtitle: Int,
    val icon: ImageVector,
    val group: Int,
    val phase: Int,
) {
    READER(R.string.settings_reader, R.string.settings_reader_sub, Icons.Outlined.AutoStories, R.string.settings_group_reading, 1),
    PLAYER(R.string.settings_player, R.string.settings_player_sub, Icons.Outlined.SmartDisplay, R.string.settings_group_reading, 0),
    DOWNLOADS(R.string.settings_downloads, R.string.settings_downloads_sub, Icons.Rounded.Download, R.string.settings_group_reading, 3),
    LIBRARY(R.string.settings_library, R.string.settings_library_sub, Icons.Outlined.CollectionsBookmark, R.string.settings_group_library, 3),
    TRACKING(R.string.settings_tracking, R.string.settings_tracking_sub, Icons.Outlined.Sync, R.string.settings_group_library, 4),
    BACKUP(R.string.settings_backup, R.string.settings_backup_sub, Icons.Outlined.Backup, R.string.settings_group_library, 4),
    STORAGE(R.string.settings_storage, R.string.settings_storage_sub, Icons.Outlined.Storage, R.string.settings_group_library, 3),
    EXTENSIONS(R.string.settings_extensions, R.string.settings_extensions_sub, Icons.Outlined.Extension, R.string.settings_group_sources, 0),
    APPEARANCE(R.string.settings_appearance, R.string.settings_appearance_sub, Icons.Outlined.Palette, R.string.settings_group_personalize, 0),
    LANGUAGE(R.string.settings_language, R.string.settings_language_sub, Icons.Outlined.Language, R.string.settings_group_personalize, 0),
    SECURITY(R.string.settings_security, R.string.settings_security_sub, Icons.Outlined.Security, R.string.settings_group_security, 3),
    ABOUT(R.string.settings_about, R.string.settings_about_sub, Icons.Outlined.Info, R.string.settings_group_app, 0),
}

@Composable
fun SettingsScreen(page: SettingsPage?, onPage: (SettingsPage?) -> Unit) {
    // Indietro da una pagina torna all'elenco, non alla Home.
    BackHandler(enabled = page != null) { onPage(null) }
    val bottom = LocalBarInset.current + 24.dp

    if (page == null) {
        LazyColumn(contentPadding = PaddingValues(bottom = bottom)) {
            item { ScreenHeader(stringResource(R.string.tab_settings)) }
            item { AppCard() }
            item(key = "update") { UpdateRow() }
            SettingsPage.entries.groupBy { it.group }.forEach { (group, pages) ->
                item(key = "g-$group") {
                    GroupTitle(stringResource(group), modifier = Modifier.padding(horizontal = 16.dp))
                }
                pages.forEach { p ->
                    item(key = p.name) {
                        val sub = if (p == SettingsPage.EXTENSIONS) extensionUpdatesLabel() else null
                        NavigationRow(p.icon, stringResource(p.title), sub ?: stringResource(p.subtitle)) { onPage(p) }
                    }
                }
                // Analytics right under Downloads.
                if (SettingsPage.DOWNLOADS in pages) item(key = "analytics") { io.github.cascodombra.sumika.ui.stats.AnalyticsRows() }
            }
            item(key = "kofi") { KofiRow() }
        }
        return
    }

    // Le Estensioni hanno elenchi lunghi (migliaia di voci): pagina con la sua lista.
    if (page == SettingsPage.EXTENSIONS) {
        ExtensionsPage(onBack = { onPage(null) })
        return
    }

    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = bottom)) {
        item {
            PageHeader(stringResource(page.title), stringResource(R.string.back)) { onPage(null) }
            Spacer(Modifier.height(8.dp))
            when (page) {
                SettingsPage.APPEARANCE -> AppearancePage()
                SettingsPage.LANGUAGE -> LanguagePage()
                SettingsPage.ABOUT -> AboutPage()
                SettingsPage.READER -> {
                    val context = LocalContext.current
                    val settings by remember { ReaderPrefs.flow(context) }.collectAsState()
                    // Le opzioni hanno già il loro margine laterale.
                    ReaderOptions(
                        settings = settings,
                        onChange = { ReaderPrefs.update(context, it) },
                        modifier = Modifier.layout { m, c ->
                            val extra = 16.dp.roundToPx() * 2
                            val p = m.measure(c.copy(maxWidth = c.maxWidth + extra, minWidth = c.minWidth))
                            layout(p.width - extra, p.height) { p.place(-extra / 2, 0) }
                        },
                    )
                }
                SettingsPage.PLAYER -> PlayerSettingsPage()
                SettingsPage.LIBRARY -> LibrarySettingsPage()
                SettingsPage.DOWNLOADS -> DownloadSettingsPage()
                SettingsPage.STORAGE -> StorageSettingsPage()
                SettingsPage.SECURITY -> SecuritySettingsPage()
                SettingsPage.TRACKING -> {
                    val accounts = (LocalContext.current.applicationContext as SumikaApplication).tracking
                    val connected by accounts.connected.collectAsState()
                    Service.entries.forEach { service ->
                        val active = service in connected
                        var confirm by remember(service, active) { mutableStateOf(false) }
                        NavigationRow(Icons.Outlined.Sync, service.label, if (active) "Connected" else "Not connected") {
                            if (active) confirm = true else accounts.login(service)
                        }
                        if (confirm) GlassDialog(
                            onDismissRequest = { confirm = false },
                            title = { Text("Disconnect ${service.label}?") },
                            text = { Text("Progress will stop syncing with this account.") },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirm = false
                                    accounts.logout(service)
                                }) { Text("Disconnect") }
                            },
                            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
                        )
                    }
                }
                SettingsPage.BACKUP -> BackupSettingsPage()
                else -> EmptyState(
                    title = stringResource(R.string.settings_coming_title),
                    body = stringResource(R.string.settings_coming_body, page.phase),
                    icon = page.icon,
                )
            }
        }
    }
}

/** Pagina Ko-fi del progetto, la stessa di Hybris. */
const val KOFI_URL = "https://ko-fi.com/cascodombra"

/** In fondo alle Impostazioni: sostieni il progetto su Ko-fi (apre il browser). */
@Composable
private fun KofiRow() {
    val uri = LocalUriHandler.current
    GroupTitle(stringResource(R.string.kofi_group), modifier = Modifier.padding(horizontal = 16.dp))
    NavigationRow(Icons.Outlined.FavoriteBorder, stringResource(R.string.kofi_title), stringResource(R.string.kofi_sub)) {
        try {
            uri.openUri(KOFI_URL)
        } catch (_: IllegalArgumentException) {
            // Nessun browser installato: non si apre niente.
        }
    }
}

/** Scheda in cima alle impostazioni: logo, nome, versione e tema in uso. */
@Composable
private fun AppCard() {
    SoftCard(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(SumikaColors.textPrimary.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) { SumikaLogo(38.dp) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Sumika", color = SumikaColors.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.settings_version, BuildConfig.VERSION_NAME, stringResource(themeLabel(ThemeState.choice))),
                color = SumikaColors.textSecondary,
                fontSize = 13.sp,
            )
        }
    }
}

fun themeLabel(choice: ThemeChoice): Int = when (choice) {
    ThemeChoice.GREEN -> R.string.theme_green
    ThemeChoice.WHITE -> R.string.theme_white
    ThemeChoice.INDIGO -> R.string.theme_indigo
    ThemeChoice.CYAN -> R.string.theme_cyan
    ThemeChoice.AMBER -> R.string.theme_amber
    ThemeChoice.CORAL -> R.string.theme_coral
    ThemeChoice.LAVENDER -> R.string.theme_lavender
    ThemeChoice.CRIMSON -> R.string.theme_crimson
}

/** Aspetto: il colore dell'app da cerchi pieni, con la spunta su quello scelto. Vale subito. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearancePage() {
    val context = LocalContext.current
    GroupTitle(stringResource(R.string.appearance_mode))
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(false to R.string.appearance_mode_dark, true to R.string.appearance_mode_light).forEach { (light, label) ->
            val selected = ThemeState.light == light
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (light) Color.White else Color.Black)
                    .border(if (selected) 2.dp else 1.dp, if (selected) SumikaColors.accent else SumikaColors.outline, RoundedCornerShape(16.dp))
                    .clickable {
                        ThemeState.light = light
                        AppPrefs.setLightTheme(context, light)
                    }
                    .padding(vertical = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                val ink = if (light) Color(0xFF111114) else Color.White
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (selected) androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Check, null, tint = ink, modifier = Modifier.size(18.dp))
                    Text(stringResource(label), color = ink, fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
    Spacer(Modifier.height(24.dp))
    GroupTitle(stringResource(R.string.appearance_theme), stringResource(R.string.appearance_theme_hint))
    Spacer(Modifier.height(12.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        maxItemsInEachRow = 3,
        modifier = Modifier.fillMaxWidth(),
    ) {
        ThemeChoice.entries.forEach { choice ->
            val selected = ThemeState.choice == choice
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable {
                        ThemeState.choice = choice
                        AppPrefs.setTheme(context, choice)
                    }
                    .padding(vertical = 8.dp),
            ) {
                val fill = Brush.linearGradient(listOf(choice.base, choice.base))
                Box(
                    Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(fill)
                        .border(if (selected) 2.dp else 0.dp, if (selected) SumikaColors.textPrimary else Color.Transparent, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) Icon(Icons.Outlined.Check, contentDescription = null, tint = choice.onBase)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(themeLabel(choice)),
                    color = if (selected) SumikaColors.textPrimary else SumikaColors.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
    Spacer(Modifier.height(22.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable {
                ThemeState.coverColors = !ThemeState.coverColors
                AppPrefs.setCoverColors(context, ThemeState.coverColors)
            }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.appearance_cover_colors), color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(stringResource(R.string.appearance_cover_colors_hint), color = SumikaColors.textSecondary, fontSize = 13.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = ThemeState.coverColors,
            onCheckedChange = {
                ThemeState.coverColors = it
                AppPrefs.setCoverColors(context, it)
            },
            colors = SwitchDefaults.colors(checkedTrackColor = SumikaColors.accent, checkedThumbColor = SumikaColors.onAccent),
        )
    }
    Spacer(Modifier.height(26.dp))
    LogoColorPicker()
    Spacer(Modifier.height(26.dp))
    AppIconPicker()
}

/** Logo colour inside the app: the logo on dark round tiles, ticked when chosen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LogoColorPicker() {
    val context = LocalContext.current
    GroupTitle(stringResource(R.string.appearance_logo), stringResource(R.string.appearance_logo_hint))
    Spacer(Modifier.height(12.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        maxItemsInEachRow = 4,
        modifier = Modifier.fillMaxWidth(),
    ) {
        LogoColor.entries.forEach { option ->
            val selected = LogoState.color == option
            val tint = option.color ?: SumikaColors.accent
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable {
                        LogoState.color = option
                        AppPrefs.setLogo(context, option)
                    }
                    .padding(vertical = 6.dp),
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(SumikaColors.textPrimary.copy(alpha = 0.06f))
                        .border(2.dp, if (selected) tint else Color.Transparent, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { SumikaLogo(40.dp, tint = tint) }
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(logoLabel(option)),
                    color = if (selected) SumikaColors.textPrimary else SumikaColors.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

/** Launcher icon: previews of the adaptive icon (rounded square) for every variant. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppIconPicker() {
    val context = LocalContext.current
    var current by remember { mutableStateOf(AppIcons.current(context)) }
    GroupTitle(stringResource(R.string.appearance_icon), stringResource(R.string.appearance_icon_hint))
    Spacer(Modifier.height(12.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        maxItemsInEachRow = 4,
        modifier = Modifier.fillMaxWidth(),
    ) {
        AppIcon.entries.forEach { icon ->
            val selected = current == icon
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable {
                        if (!selected) {
                            AppIcons.set(context, icon)
                            current = icon
                        }
                    }
                    .padding(vertical = 6.dp),
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(icon.background)
                        .border(2.dp, if (selected) SumikaColors.textPrimary else SumikaColors.textPrimary.copy(alpha = 0.12f), RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center,
                ) { SumikaLogo(36.dp, tint = icon.mark) }
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(iconLabel(icon)),
                    color = if (selected) SumikaColors.textPrimary else SumikaColors.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

private fun logoLabel(c: LogoColor): Int = when (c) {
    LogoColor.INK -> R.string.logo_ink
    LogoColor.ACCENT -> R.string.logo_accent
    LogoColor.CRIMSON -> R.string.theme_crimson
    LogoColor.AMBER -> R.string.theme_amber
    LogoColor.GREEN -> R.string.theme_green
    LogoColor.INDIGO -> R.string.theme_indigo
    LogoColor.LAVENDER -> R.string.theme_lavender
    LogoColor.CYAN -> R.string.theme_cyan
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

/**
 * Lingua: per ora l'app è solo in inglese (regola del progetto); le traduzioni arrivano in una
 * fase apposita, poi qui tornerà il collegamento alla lingua per app di Android 13+.
 */
@Composable
private fun LanguagePage() {
    Text(stringResource(R.string.language_english_only), color = SumikaColors.textSecondary, fontSize = 14.sp)
}

@Composable
private fun AboutPage() {
    GroupTitle("Sumika ${BuildConfig.VERSION_NAME}", stringResource(R.string.about_tagline))
    // Updates right under the version they compare with.
    CheckUpdatesButton()
    Spacer(Modifier.height(12.dp))
    GroupTitle(stringResource(R.string.about_license), stringResource(R.string.about_license_body))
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
