package io.github.cascodombra.sumika.ui.settings

import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.designsystem.components.SwitchRow
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.designsystem.components.ChoiceValueRow
import io.github.cascodombra.sumika.designsystem.components.CardGroup
import io.github.cascodombra.sumika.designsystem.components.ActionValueRow
import android.app.Activity
import android.text.format.Formatter
import android.view.WindowManager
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.security.LockTimeout
import io.github.cascodombra.sumika.security.findFragmentActivity
import io.github.cascodombra.sumika.work.UpdateScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun LibrarySettingsPage() {
    val context = LocalContext.current
    var hours by remember { mutableIntStateOf(AppPrefs.updateHours(context)) }
    var wifi by remember { mutableStateOf(AppPrefs.updateWifiOnly(context)) }
    var both by remember { mutableStateOf(AppPrefs.checkBothModes(context)) }
    var skip by remember { mutableStateOf(AppPrefs.skipCompleted(context)) }
    var quiet by remember { mutableStateOf(AppPrefs.quietLessOften(context)) }
    CardGroup(stringResource(R.string.settings_updates_group)) {
        ChoiceValueRow(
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
        SwitchRow(stringResource(R.string.settings_update_wifi), stringResource(R.string.settings_update_wifi_hint), wifi) {
            wifi = it; AppPrefs.setUpdateWifiOnly(context, it); UpdateScheduler.apply(context)
        }
        SwitchRow(stringResource(R.string.settings_update_both), stringResource(R.string.settings_update_both_hint), both) {
            both = it; AppPrefs.setCheckBothModes(context, it)
        }
        SwitchRow(stringResource(R.string.settings_update_skip_completed), stringResource(R.string.settings_update_skip_completed_hint), skip) {
            skip = it; AppPrefs.setSkipCompleted(context, it)
        }
        SwitchRow(stringResource(R.string.settings_update_quiet), stringResource(R.string.settings_update_quiet_hint), quiet) {
            quiet = it; AppPrefs.setQuietLessOften(context, it)
        }
        if (io.github.cascodombra.sumika.BuildConfig.DEBUG) {
            ActionValueRow("Debug: background check", null, "Run now") { UpdateScheduler.runOnceNow(context) }
        }
    }
}

@Composable
fun DownloadSettingsPage() {
    val context = LocalContext.current
    var wifi by remember(AppPrefs.downloadChanges) { mutableStateOf(AppPrefs.downloadWifiOnly(context)) }
    var parallel by remember { mutableIntStateOf(AppPrefs.downloadParallel(context)) }
    var delete by remember { mutableStateOf(AppPrefs.deleteAfterRead(context)) }
    var ahead by remember { mutableIntStateOf(AppPrefs.downloadAhead(context)) }
    var animeAhead by remember { mutableIntStateOf(PlayerSettings.downloadAhead(context)) }
    var animeQuality by remember { mutableStateOf(PlayerSettings.downloadQuality(context)) }
    var animeWifi by remember(AppPrefs.downloadChanges) { mutableStateOf(PlayerSettings.downloadWifiOnly(context)) }
    var animeParallel by remember { mutableIntStateOf(PlayerSettings.downloadParallel(context)) }
    var animeDelete by remember { mutableStateOf(PlayerSettings.deleteAfterWatched(context)) }

    io.github.cascodombra.sumika.ui.common.AutoDownloadSettings()
    CardGroup(stringResource(R.string.mode_manga)) {
        SwitchRow(stringResource(R.string.settings_download_wifi), stringResource(R.string.settings_download_wifi_hint), wifi) {
            wifi = it; AppPrefs.setDownloadWifiOnly(context, it)
            // Queued chapters switch to the new rule at once (turning it on stops a download on mobile data).
            (context.applicationContext as SumikaApplication).downloads.start(restartRunning = it && io.github.cascodombra.sumika.net.currentNetworkCost(context) != io.github.cascodombra.sumika.net.NetworkCost.UNMETERED)
        }
        ChoiceValueRow(
            title = stringResource(R.string.settings_download_parallel),
            hint = stringResource(R.string.settings_download_parallel_hint),
            options = listOf(1, 2, 3, 4, 5),
            selected = parallel,
            label = { it.toString() },
        ) { parallel = it; AppPrefs.setDownloadParallel(context, it) }
        ChoiceValueRow(
            title = stringResource(R.string.settings_download_ahead),
            hint = stringResource(R.string.settings_download_ahead_hint),
            options = listOf(0, 1, 3, 5, 10),
            selected = ahead,
            label = { if (it == 0) stringResource(R.string.settings_download_ahead_off) else it.toString() },
        ) { ahead = it; AppPrefs.setDownloadAhead(context, it) }
        SwitchRow(stringResource(R.string.settings_delete_after_read), stringResource(R.string.settings_delete_after_read_hint), delete) {
            delete = it; AppPrefs.setDeleteAfterRead(context, it)
        }
    }
    CardGroup(stringResource(R.string.mode_anime)) {
        ChoiceValueRow(
            title = stringResource(R.string.settings_anime_download_quality),
            hint = stringResource(R.string.settings_anime_download_quality_hint),
            options = listOf("best", "1080", "720", "480", "360"),
            selected = animeQuality,
            label = { q -> if (q == "best") stringResource(R.string.settings_anime_download_quality_best) else "${q}p" },
        ) { animeQuality = it; PlayerSettings.setDownloadQuality(context, it) }
        SwitchRow(stringResource(R.string.settings_download_wifi), stringResource(R.string.settings_anime_download_wifi_hint), animeWifi) {
            animeWifi = it; PlayerSettings.setDownloadWifiOnly(context, it)
            io.github.cascodombra.sumika.anime.download.AnimeDownloadScheduler.enqueueWork(context, restartRunning = it && io.github.cascodombra.sumika.net.currentNetworkCost(context) != io.github.cascodombra.sumika.net.NetworkCost.UNMETERED)
        }
        ChoiceValueRow(
            title = stringResource(R.string.settings_anime_download_parallel),
            hint = stringResource(R.string.settings_anime_download_parallel_hint),
            options = listOf(1, 2, 3),
            selected = animeParallel,
            label = { it.toString() },
        ) { animeParallel = it; PlayerSettings.setDownloadParallel(context, it) }
        ChoiceValueRow(
            title = stringResource(R.string.settings_download_ahead),
            hint = stringResource(R.string.settings_anime_download_ahead_hint),
            options = listOf(0, 1, 2, 3),
            selected = animeAhead,
            label = { if (it == 0) stringResource(R.string.settings_download_ahead_off) else it.toString() },
        ) { animeAhead = it; PlayerSettings.setDownloadAhead(context, it) }
        SwitchRow(stringResource(R.string.settings_delete_after_watched), stringResource(R.string.settings_delete_after_watched_hint), animeDelete) {
            animeDelete = it; PlayerSettings.setDeleteAfterWatched(context, it)
        }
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
    CardGroup(stringResource(R.string.settings_cache_group), note = stringResource(R.string.settings_storage_hint)) {
        ActionValueRow(stringResource(R.string.settings_cache_covers), fmt(covers), stringResource(R.string.settings_clear), enabled = covers > 0) {
            scope.launch {
                withContext(Dispatchers.IO) {
                    SingletonImageLoader.get(context).diskCache?.clear()
                    SingletonImageLoader.get(context).memoryCache?.clear()
                }
                tick++
            }
        }
        ActionValueRow(stringResource(R.string.settings_cache_pages), fmt(pages), stringResource(R.string.settings_clear), enabled = pages > 0) {
            scope.launch { withContext(Dispatchers.IO) { File(context.cacheDir, "reader").deleteRecursively() }; tick++ }
        }
        // Video cache of the anime player. Emptied through the engine if it is awake (its index lives in memory).
        ActionValueRow(stringResource(R.string.settings_cache_video), fmt(video), stringResource(R.string.settings_clear), enabled = video > 0) {
            scope.launch {
                withContext(Dispatchers.IO) {
                    if (app.animeEngineRunning) app.animeEngine().clearCache() else File(context.cacheDir, "video").deleteRecursively()
                }
                tick++
            }
        }
    }

    var localName by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(tick) { localName = withContext(Dispatchers.IO) { app.library.local.folderName() } }
    val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) { runCatching { app.library.local.setFolder(uri) }; tick++ } }
    CardGroup(stringResource(R.string.local_title)) {
        ActionValueRow(
            stringResource(R.string.local_folder_setting),
            localName ?: stringResource(R.string.local_folder_none),
            stringResource(if (localName == null) R.string.local_choose else R.string.local_change),
        ) { pickFolder.launch(null) }
    }

    // Apart from the caches: these files do not come back by themselves.
    CardGroup(stringResource(R.string.settings_downloads_group), note = stringResource(R.string.settings_downloads_delete_hint)) {
        ActionValueRow(
            stringResource(R.string.settings_downloads_size), fmt(downloads), stringResource(R.string.settings_delete_all),
            enabled = downloads > 0, danger = true,
        ) { confirmDownloads = true }
    }
    if (confirmDownloads) GlassDialog(
        onDismissRequest = { confirmDownloads = false },
        title = { Text(stringResource(R.string.settings_downloads_delete_title)) },
        text = { Text(stringResource(R.string.settings_downloads_delete_body, fmt(downloads))) },
        confirmButton = {
            TextButton(onClick = {
                confirmDownloads = false
                scope.launch { withContext(Dispatchers.IO) { app.downloads.deleteAll() }; tick++ }
            }) { Text(stringResource(R.string.settings_delete_all), color = SumikaColors.danger, fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = { confirmDownloads = false }) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) } },
    )
}

@Composable
fun SecuritySettingsPage() {
    val context = LocalContext.current
    val incognito by Incognito.session.collectAsStateWithLifecycle()
    var secure by remember { mutableStateOf(AppPrefs.secureScreen(context)) }
    val lockEnabled by AppLock.enabled.collectAsStateWithLifecycle()
    val lockTimeout by AppLock.timeout.collectAsStateWithLifecycle()
    val lockAvailable by AppLock.available.collectAsStateWithLifecycle()
    val authTitle = stringResource(R.string.app_lock_prompt_settings_title)

    CardGroup {
        SwitchRow(stringResource(R.string.settings_incognito), stringResource(R.string.settings_incognito_hint), incognito != null) { Incognito.set(it) }
        SwitchRow(stringResource(R.string.settings_secure_screen), stringResource(R.string.settings_secure_screen_hint), secure) {
            secure = it
            AppPrefs.setSecureScreen(context, it)
            (context.findFragmentActivity() ?: (context as? Activity))?.window?.let { w -> applySecureScreen(w, it || AppLock.locked.value) }
        }
        SwitchRow(
            title = stringResource(R.string.settings_app_lock),
            hint = stringResource(if (lockAvailable) R.string.settings_app_lock_hint else R.string.settings_app_lock_unavailable),
            checked = lockEnabled && lockAvailable,
            enabled = lockAvailable,
        ) { desired ->
            val activity = context.findFragmentActivity() ?: return@SwitchRow
            AppLock.authenticate(
                activity = activity,
                title = authTitle,
                onSuccess = { AppLock.setEnabled(context, desired) },
            )
        }
        if (lockAvailable && lockEnabled) {
            ChoiceValueRow(
                title = stringResource(R.string.settings_app_lock_timeout),
                hint = stringResource(R.string.settings_app_lock_timeout_hint),
                options = LockTimeout.entries,
                selected = lockTimeout,
                label = { stringResource(it.labelRes) },
            ) { AppLock.setTimeout(context, it) }
        }
    }
}

fun applySecureScreen(window: android.view.Window, on: Boolean) {
    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}
