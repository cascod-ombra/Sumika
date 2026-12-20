package io.github.cascodombra.sumika.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import io.github.cascodombra.sumika.backup.Backups
import io.github.cascodombra.sumika.backup.SumikaBackup
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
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

    Text(stringResource(R.string.backup_intro), color = SumikaColors.textSecondary, fontSize = 14.sp)
    Spacer(Modifier.height(12.dp))
    ActionRow(stringResource(R.string.backup_create), stringResource(R.string.backup_create_sub), stringResource(R.string.backup_create_action), enabled = !busy) {
        create.launch("sumika_${LocalDate.now()}.sumika")
    }
    ActionRow(stringResource(R.string.backup_restore), stringResource(R.string.backup_restore_sub), stringResource(R.string.backup_restore_action), enabled = !busy) {
        open.launch(arrayOf("*/*"))
    }
    status?.let {
        Spacer(Modifier.height(12.dp))
        Text(it, color = SumikaColors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 4.dp))
    }

    pending?.let { (backup, other) ->
        AlertDialog(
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
