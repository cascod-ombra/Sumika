package io.github.cascodombra.sumika.ui.settings

import android.app.Activity
import android.text.format.Formatter
import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.designsystem.components.GroupTitle
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.security.LockTimeout
import io.github.cascodombra.sumika.security.findFragmentActivity
import io.github.cascodombra.sumika.work.UpdateScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** On/off setting: title, hint, switch on the right. The whole row toggles. */
@Composable
fun ToggleRow(
    title: String,
    hint: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.clickable { onChange(!checked) } else Modifier)
            .alpha(if (enabled) 1f else 0.55f)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (hint != null) {
                Spacer(Modifier.height(2.dp))
                Text(hint, color = SumikaColors.textSecondary, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = SumikaColors.accent, checkedThumbColor = SumikaColors.onAccent),
        )
    }
}

/** A setting with a few fixed choices shown as pills. */
@Composable
fun <T> ChoiceRow(title: String, hint: String?, options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(title, color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        if (hint != null) Text(hint, color = SumikaColors.textSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(options) { o -> PillChip(label(o), o == selected) { onSelect(o) } }
        }
    }
}

/** A value with an action on the right (e.g. a cache size and "Clear"). */
@Composable
fun ActionRow(title: String, value: String?, action: String, enabled: Boolean = true, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (value != null) Text(value, color = SumikaColors.textSecondary, fontSize = 13.sp)
        }
        TextButton(enabled = enabled, onClick = onAction) { Text(action, color = if (enabled) SumikaColors.accent else SumikaColors.textSecondary, fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun LibrarySettingsPage() {
    val context = LocalContext.current
    var hours by remember { mutableIntStateOf(AppPrefs.updateHours(context)) }
    var wifi by remember { mutableStateOf(AppPrefs.updateWifiOnly(context)) }
    var both by remember { mutableStateOf(AppPrefs.checkBothModes(context)) }
    var skip by remember { mutableStateOf(AppPrefs.skipCompleted(context)) }
    GroupTitle(stringResource(R.string.settings_updates_group))
    ChoiceRow(
        title = stringResource(R.string.settings_update_interval),
        hint = stringResource(R.string.settings_update_interval_hint),
        options = listOf(0, 6, 12, 24, 48, 168),
        selected = hours,
        label = { h ->
            when (h) {
                0 -> stringResource(R.string.settings_update_off)
                168 -> stringResource(R.string.settings_update_weekly)
                else -> stringResource(R.string.settings_update_hours, h)
            }
        },
    ) { hours = it; AppPrefs.setUpdateHours(context, it); UpdateScheduler.apply(context) }
    ToggleRow(stringResource(R.string.settings_update_wifi), stringResource(R.string.settings_update_wifi_hint), wifi) {
        wifi = it; AppPrefs.setUpdateWifiOnly(context, it); UpdateScheduler.apply(context)
    }
    ToggleRow(stringResource(R.string.settings_update_both), stringResource(R.string.settings_update_both_hint), both) {
        both = it; AppPrefs.setCheckBothModes(context, it)
    }
    ToggleRow(stringResource(R.string.settings_update_skip_completed), stringResource(R.string.settings_update_skip_completed_hint), skip) {
        skip = it; AppPrefs.setSkipCompleted(context, it)
    }
    if (io.github.cascodombra.sumika.BuildConfig.DEBUG) {
        ActionRow("Debug: background check", null, "Run now") { UpdateScheduler.runOnceNow(context) }
    }
}

@Composable
fun DownloadSettingsPage() {
    val context = LocalContext.current
    var wifi by remember { mutableStateOf(AppPrefs.downloadWifiOnly(context)) }
    var parallel by remember { mutableIntStateOf(AppPrefs.downloadParallel(context)) }
    var delete by remember { mutableStateOf(AppPrefs.deleteAfterRead(context)) }
    var animeQuality by remember { mutableStateOf(PlayerSettings.downloadQuality(context)) }
    var animeWifi by remember { mutableStateOf(PlayerSettings.downloadWifiOnly(context)) }
    var animeParallel by remember { mutableIntStateOf(PlayerSettings.downloadParallel(context)) }
    var animeDelete by remember { mutableStateOf(PlayerSettings.deleteAfterWatched(context)) }

    GroupTitle(stringResource(R.string.mode_manga))
    ToggleRow(stringResource(R.string.settings_download_wifi), stringResource(R.string.settings_download_wifi_hint), wifi) {
        wifi = it; AppPrefs.setDownloadWifiOnly(context, it)
        // Queued chapters switch to the new rule at once (turning it on stops a download on mobile data).
        (context.applicationContext as SumikaApplication).downloads.start(restartRunning = it && io.github.cascodombra.sumika.net.currentNetworkCost(context) != io.github.cascodombra.sumika.net.NetworkCost.UNMETERED)
    }
    ChoiceRow(
        title = stringResource(R.string.settings_download_parallel),
        hint = stringResource(R.string.settings_download_parallel_hint),
        options = listOf(1, 2, 3, 4, 5),
        selected = parallel,
        label = { it.toString() },
    ) { parallel = it; AppPrefs.setDownloadParallel(context, it) }
    ToggleRow(stringResource(R.string.settings_delete_after_read), stringResource(R.string.settings_delete_after_read_hint), delete) {
        delete = it; AppPrefs.setDeleteAfterRead(context, it)
    }

    GroupTitle(stringResource(R.string.mode_anime))
    ChoiceRow(
        title = stringResource(R.string.settings_anime_download_quality),
        hint = stringResource(R.string.settings_anime_download_quality_hint),
        options = listOf("best", "1080", "720", "480", "360"),
        selected = animeQuality,
        label = { q -> if (q == "best") stringResource(R.string.settings_anime_download_quality_best) else "${q}p" },
    ) { animeQuality = it; PlayerSettings.setDownloadQuality(context, it) }
    ToggleRow(stringResource(R.string.settings_download_wifi), stringResource(R.string.settings_anime_download_wifi_hint), animeWifi) {
        animeWifi = it; PlayerSettings.setDownloadWifiOnly(context, it)
        io.github.cascodombra.sumika.anime.download.AnimeDownloadScheduler.enqueueWork(context, restartRunning = it && io.github.cascodombra.sumika.net.currentNetworkCost(context) != io.github.cascodombra.sumika.net.NetworkCost.UNMETERED)
    }
    ChoiceRow(
        title = stringResource(R.string.settings_anime_download_parallel),
        hint = stringResource(R.string.settings_anime_download_parallel_hint),
        options = listOf(1, 2, 3),
        selected = animeParallel,
        label = { it.toString() },
    ) { animeParallel = it; PlayerSettings.setDownloadParallel(context, it) }
    ToggleRow(stringResource(R.string.settings_delete_after_watched), stringResource(R.string.settings_delete_after_watched_hint), animeDelete) {
        animeDelete = it; PlayerSettings.setDeleteAfterWatched(context, it)
    }
}

private fun File.size(): Long = if (!exists()) 0 else walkTopDown().filter { it.isFile }.sumOf { it.length() }

@Composable
fun StorageSettingsPage() {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var covers by remember { mutableLongStateOf(-1) }
    var pages by remember { mutableLongStateOf(-1) }
    var downloads by remember { mutableLongStateOf(-1) }
    var video by remember { mutableLongStateOf(-1) }
    var confirmDownloads by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(tick) {
        withContext(Dispatchers.IO) {
            covers = File(context.cacheDir, "covers").size()
            pages = File(context.cacheDir, "reader").size()
            downloads = app.downloads.sizeBytes()
            video = File(context.cacheDir, "video").size()
        }
    }
    fun fmt(b: Long) = if (b < 0) "…" else Formatter.formatShortFileSize(context, b)
    ActionRow(stringResource(R.string.settings_cache_covers), fmt(covers), stringResource(R.string.settings_clear)) {
        scope.launch {
            withContext(Dispatchers.IO) {
                SingletonImageLoader.get(context).diskCache?.clear()
                SingletonImageLoader.get(context).memoryCache?.clear()
            }
            tick++
        }
    }
    ActionRow(stringResource(R.string.settings_cache_pages), fmt(pages), stringResource(R.string.settings_clear)) {
        scope.launch { withContext(Dispatchers.IO) { File(context.cacheDir, "reader").deleteRecursively() }; tick++ }
    }
    // Video cache of the anime player. Emptied through the engine if it is awake (its index lives in memory).
    ActionRow(stringResource(R.string.settings_cache_video), fmt(video), stringResource(R.string.settings_clear), enabled = video > 0) {
        scope.launch {
            withContext(Dispatchers.IO) {
                if (app.animeEngineRunning) app.animeEngine().clearCache() else File(context.cacheDir, "video").deleteRecursively()
            }
            tick++
        }
    }
    ActionRow(
        stringResource(R.string.settings_downloads_size),
        fmt(downloads),
        stringResource(if (confirmDownloads) R.string.settings_confirm_delete else R.string.settings_delete_all),
        enabled = downloads > 0,
    ) {
        if (!confirmDownloads) {
            confirmDownloads = true
        } else {
            confirmDownloads = false
            scope.launch { withContext(Dispatchers.IO) { app.downloads.deleteAll() }; tick++ }
        }
    }
    var localName by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(tick) { localName = withContext(Dispatchers.IO) { app.library.local.folderName() } }
    val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) { runCatching { app.library.local.setFolder(uri) }; tick++ } }
    ActionRow(
        stringResource(R.string.local_folder_setting),
        localName ?: stringResource(R.string.local_folder_none),
        stringResource(if (localName == null) R.string.local_choose else R.string.local_change),
    ) { pickFolder.launch(null) }
    Text(stringResource(R.string.settings_storage_hint), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
}

@Composable
fun SecuritySettingsPage() {
    val context = LocalContext.current
    var incognito by remember { mutableStateOf(AppPrefs.incognito(context)) }
    var secure by remember { mutableStateOf(AppPrefs.secureScreen(context)) }
    val lockEnabled by AppLock.enabled.collectAsStateWithLifecycle()
    val lockTimeout by AppLock.timeout.collectAsStateWithLifecycle()
    val lockAvailable by AppLock.available.collectAsStateWithLifecycle()
    val authTitle = stringResource(R.string.app_lock_prompt_settings_title)

    ToggleRow(stringResource(R.string.settings_incognito), stringResource(R.string.settings_incognito_hint), incognito) {
        incognito = it; AppPrefs.setIncognito(context, it)
    }
    ToggleRow(stringResource(R.string.settings_secure_screen), stringResource(R.string.settings_secure_screen_hint), secure) {
        secure = it
        AppPrefs.setSecureScreen(context, it)
        (context.findFragmentActivity() ?: (context as? Activity))?.window?.let { w -> applySecureScreen(w, it || AppLock.locked.value) }
    }
    ToggleRow(
        title = stringResource(R.string.settings_app_lock),
        hint = stringResource(if (lockAvailable) R.string.settings_app_lock_hint else R.string.settings_app_lock_unavailable),
        checked = lockEnabled && lockAvailable,
        enabled = lockAvailable,
    ) { desired ->
        val activity = context.findFragmentActivity() ?: return@ToggleRow
        AppLock.authenticate(
            activity = activity,
            title = authTitle,
            onSuccess = { AppLock.setEnabled(context, desired) },
        )
    }
    if (lockAvailable && lockEnabled) {
        ChoiceRow(
            title = stringResource(R.string.settings_app_lock_timeout),
            hint = stringResource(R.string.settings_app_lock_timeout_hint),
            options = LockTimeout.entries,
            selected = lockTimeout,
            label = { stringResource(it.labelRes) },
        ) { AppLock.setTimeout(context, it) }
    }
}

fun applySecureScreen(window: android.view.Window, on: Boolean) {
    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}
