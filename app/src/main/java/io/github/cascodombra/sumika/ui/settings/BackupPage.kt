package io.github.cascodombra.sumika.ui.settings

import io.github.cascodombra.sumika.designsystem.components.ChoiceValueRow
import io.github.cascodombra.sumika.designsystem.components.CardGroup
import io.github.cascodombra.sumika.designsystem.components.ActionValueRow
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.backup.AutoBackup
import io.github.cascodombra.sumika.backup.AutoBackupFrequency
import io.github.cascodombra.sumika.backup.Backups
import io.github.cascodombra.sumika.backup.SumikaBackup
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.format.TimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Backup and restore: one file with library, progress, read time and settings, saved where the user picks. */
@Composable
fun BackupSettingsPage() {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val res = context.resources
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Pair<SumikaBackup, Boolean>?>(null) }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            status = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { Backups.write(context, app.library.db, it) }
                }
            }.fold(
                { res.getString(R.string.backup_done, it.manga.size, it.anime.size) },
                { res.getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName) },
            )
            busy = false
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)!!.use { Backups.read(it) } } }
                .onSuccess { pending = it }
                .onFailure { status = res.getString(R.string.backup_read_failed) }
            busy = false
        }
    }
    val exportOther = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            status = runCatching {
                withContext(Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(uri, "wt")
                        ?: error("Could not open file")
                    out.use {
                        Backups.writeOtherApp(app.library.db, it) { id ->
                            app.library.source(id)?.let { s -> s.name to s.lang }
                        }
                    }
                }
            }.fold(
                { res.getString(R.string.backup_export_other_done, it) },
                { res.getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName) },
            )
            busy = false
        }
    }

    CardGroup(stringResource(R.string.backup_file_group),note = stringResource(R.string.backup_intro)) {
        ActionValueRow(stringResource(R.string.backup_create), stringResource(R.string.backup_create_sub), stringResource(R.string.backup_create_action), enabled = !busy) {
            create.launch("sumika_${LocalDate.now()}.sumika")
        }
        ActionValueRow(stringResource(R.string.backup_restore), stringResource(R.string.backup_restore_sub), stringResource(R.string.backup_restore_action), enabled = !busy) {
            open.launch(arrayOf("*/*"))
        }
        ActionValueRow(
            stringResource(R.string.backup_export_other),
            stringResource(R.string.backup_export_other_sub),
            stringResource(R.string.backup_export_other_action),
            enabled = !busy,
        ) {
            exportOther.launch("sumika_${LocalDate.now()}.tachibk")
        }
    }
    status?.let { StatusLine(it) }
    AutoBackupSection()
    FolderSyncSection()

    pending?.let { (backup, other) ->
        GlassDialog(
            onDismissRequest = { pending = null },
            containerColor = SumikaColors.elevatedSurface,
            title = { Text(stringResource(R.string.backup_restore_title), color = SumikaColors.textPrimary) },
            text = {
                Text(
                    res.getString(if (other) R.string.backup_restore_other else R.string.backup_restore_body, backup.manga.size, backup.anime.size),
                    color = SumikaColors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    busy = true
                    scope.launch {
                        status = runCatching { withContext(Dispatchers.IO) { Backups.restore(context, app.library.db, backup, other) } }.fold(
                            { res.getString(R.string.backup_restored, it.manga, it.anime, it.chapters) },
                            { res.getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName) },
                        )
                        busy = false
                    }
                }) { Text(stringResource(R.string.backup_restore_action), color = SumikaColors.accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel), color = SumikaColors.textSecondary) }
            },
        )
    }
}

/** Scheduled backups into a folder chosen by the user (OpenDocumentTree). */
@Composable
private fun AutoBackupSection() {
    val context = LocalContext.current
    val res = context.resources
    var frequency by remember { mutableStateOf(AutoBackup.frequency(context)) }
    var keepLast by remember { mutableIntStateOf(AutoBackup.keepLast(context)) }
    var folderUri by remember { mutableStateOf(AutoBackup.folder(context)) }
    var folderName by remember { mutableStateOf(AutoBackup.folderName(context)) }
    var hasPermission by remember { mutableStateOf(AutoBackup.hasValidFolder(context)) }
    var last by remember { mutableLongStateOf(AutoBackup.lastBackup(context)) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    DisposableEffect(context) {
        val prefs = context.getSharedPreferences("sumika_prefs", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "auto_backup_last") last = AutoBackup.lastBackup(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        last = AutoBackup.lastBackup(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { AutoBackup.setFolder(context, uri) }
            .onSuccess {
                folderUri = AutoBackup.folder(context)
                folderName = AutoBackup.folderName(context)
                hasPermission = AutoBackup.hasValidFolder(context)
                last = AutoBackup.lastBackup(context)
                errorMsg = null
            }
            .onFailure { errorMsg = res.getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName) }
    }

    CardGroup(stringResource(R.string.auto_backup_title),note = stringResource(R.string.auto_backup_last, if (last > 0L) TimeFormat.date(last) else stringResource(R.string.auto_backup_last_never))) {
        ChoiceValueRow(
            title = stringResource(R.string.auto_backup_frequency),
            hint = stringResource(R.string.auto_backup_frequency_hint),
            options = AutoBackupFrequency.entries,
            selected = frequency,
            label = { f ->
                when (f) {
                    AutoBackupFrequency.OFF -> stringResource(R.string.auto_backup_off)
                    AutoBackupFrequency.EVERY_6_HOURS -> stringResource(R.string.auto_backup_6h)
                    AutoBackupFrequency.DAILY -> stringResource(R.string.auto_backup_daily)
                    AutoBackupFrequency.EVERY_2_DAYS -> stringResource(R.string.auto_backup_2days)
                    AutoBackupFrequency.WEEKLY -> stringResource(R.string.auto_backup_weekly)
                }
            },
        ) {
            frequency = it
            AutoBackup.setFrequency(context, it)
            hasPermission = AutoBackup.hasValidFolder(context)
        }
        ChoiceValueRow(
            title = stringResource(R.string.auto_backup_keep),
            hint = stringResource(R.string.auto_backup_keep_hint),
            options = (AutoBackup.MIN_KEEP..AutoBackup.MAX_KEEP).toList(),
            selected = keepLast,
            label = { it.toString() },
        ) {
            keepLast = it
            AutoBackup.setKeepLast(context, it)
        }
        ActionValueRow(
            title = stringResource(R.string.auto_backup_folder),
            value = folderName ?: folderUri?.let { stringResource(R.string.auto_backup_folder_none) } ?: stringResource(R.string.auto_backup_folder_none),
            action = stringResource(if (folderUri == null) R.string.sync_choose else R.string.sync_change),
        ) { pick.launch(null) }
        if (folderUri != null) {
            ActionValueRow(
                title = stringResource(R.string.auto_backup_folder_remove),
                value = null,
                action = stringResource(R.string.auto_backup_folder_remove_action),
            ) {
                AutoBackup.setFolder(context, null)
                folderUri = null
                folderName = null
                hasPermission = false
                errorMsg = null
            }
        }
    }
    if (frequency != AutoBackupFrequency.OFF && folderUri == null) {
        StatusLine(stringResource(R.string.auto_backup_folder_missing), SumikaColors.danger)
    } else if (folderUri != null && !hasPermission) {
        StatusLine(stringResource(R.string.auto_backup_permission_lost), SumikaColors.danger)
    }
    errorMsg?.let { StatusLine(it) }
}

/** Result of an action, or something to fix, right under its card. */
@Composable
private fun StatusLine(text: String, color: androidx.compose.ui.graphics.Color = SumikaColors.textPrimary) {
    Text(
        text, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp),
    )
}

/** Sync through a folder the user picks: no server, every device pointing at the folder shares progress. */
@Composable
private fun FolderSyncSection() {
    val context = LocalContext.current
    val res = context.resources
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(io.github.cascodombra.sumika.backup.FolderSync.folderName(context)) }
    var last by remember { mutableStateOf(io.github.cascodombra.sumika.backup.FolderSync.lastSync(context)) }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun syncNow() {
        busy = true
        scope.launch {
            msg = runCatching { io.github.cascodombra.sumika.backup.FolderSync.run(context) }.fold(
                { r -> r?.let { res.getString(R.string.sync_done, it.merged, it.written) } },
                { res.getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName) },
            )
            last = io.github.cascodombra.sumika.backup.FolderSync.lastSync(context)
            busy = false
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { io.github.cascodombra.sumika.backup.FolderSync.setFolder(context, uri) }
            .onSuccess { name = io.github.cascodombra.sumika.backup.FolderSync.folderName(context); syncNow() }
            .onFailure { msg = res.getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName) }
    }
    CardGroup(stringResource(R.string.sync_title),note = stringResource(R.string.sync_intro)) {
        ActionValueRow(
            stringResource(R.string.sync_folder),
            name ?: stringResource(R.string.sync_folder_none),
            stringResource(if (name == null) R.string.sync_choose else R.string.sync_change),
            enabled = !busy,
        ) { pick.launch(null) }
        if (name != null) {
            ActionValueRow(
                stringResource(R.string.sync_now),
                if (last > 0) res.getString(R.string.sync_last, io.github.cascodombra.sumika.ui.format.TimeFormat.ago(res, last)) else null,
                stringResource(R.string.sync_now_action),
                enabled = !busy,
            ) { syncNow() }
            ActionValueRow(stringResource(R.string.sync_stop), null, stringResource(R.string.sync_stop_action), enabled = !busy) {
                io.github.cascodombra.sumika.backup.FolderSync.setFolder(context, null)
                name = null; last = 0; msg = null
            }
        }
    }
    msg?.let { StatusLine(it) }
}
