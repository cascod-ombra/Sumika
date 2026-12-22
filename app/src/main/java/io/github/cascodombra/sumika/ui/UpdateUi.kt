package io.github.cascodombra.sumika.ui

import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.BuildConfig
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.designsystem.components.NavigationRow
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.update.AppUpdater

@Composable
private fun rememberUpdater(): AppUpdater {
    val context = LocalContext.current
    return remember { (context.applicationContext as SumikaApplication).updater }
}

/** In cima alle Impostazioni, solo quando c'è una versione più nuova (come in Hybris). */
@Composable
fun UpdateRow() {
    val updater = rememberUpdater()
    val state by updater.state.collectAsStateWithLifecycle()
    val release = state.available ?: return
    NavigationRow(
        Icons.Outlined.SystemUpdate,
        stringResource(R.string.update_row_title),
        stringResource(R.string.update_row_sub, release.label),
    ) { updater.openDialog() }
}

/** Tasto "Verifica aggiornamenti" nella pagina Informazioni. */
@Composable
fun CheckUpdatesButton() {
    val updater = rememberUpdater()
    val state by updater.state.collectAsStateWithLifecycle()
    var result by remember { mutableStateOf<Int?>(null) }
    OutlinedButton(onClick = {
        result = null
        updater.checkNow { found ->
            result = when (found) {
                null -> R.string.update_check_failed
                false -> R.string.update_up_to_date
                true -> null
            }
        }
    }) {
        Text(
            stringResource(if (state.checking) R.string.update_checking else R.string.update_check),
            color = SumikaColors.textPrimary,
        )
    }
    result?.let { Text(stringResource(it), color = SumikaColors.textSecondary, fontSize = 13.sp) }
}

/** Finestra della nuova versione: note, download con avanzamento, installazione. */
@Composable
fun UpdateDialog() {
    val updater = rememberUpdater()
    val state by updater.state.collectAsStateWithLifecycle()
    val release = state.available
    if (!state.dialog || release == null) return
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    // Si ricontrolla al ritorno dalle impostazioni di sistema, dove l'utente concede il permesso.
    var canInstall by remember { mutableStateOf(updater.canInstall()) }
    LifecycleResumeEffect(Unit) {
        canInstall = updater.canInstall()
        onPauseOrDispose {}
    }
    val busy = state.progress != null || state.installing

    GlassDialog(
        onDismissRequest = { if (!state.installing) updater.closeDialog() },
        containerColor = SumikaColors.elevatedSurface,
        titleContentColor = SumikaColors.textPrimary,
        title = { Text(stringResource(R.string.update_dialog_title, release.label)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                val now = stringResource(R.string.update_dialog_current, BuildConfig.VERSION_NAME)
                val important = if (release.important) " " + stringResource(R.string.update_dialog_important) else ""
                Text(now + important, color = SumikaColors.textPrimary, fontSize = 14.sp)
                if (release.notes.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(release.notes, color = SumikaColors.textSecondary, fontSize = 13.sp)
                }
                Spacer(Modifier.height(10.dp))
                when {
                    release.apk == null ->
                        Text(stringResource(R.string.update_no_apk), color = SumikaColors.textSecondary, fontSize = 13.sp)
                    state.progress != null -> {
                        Text(stringResource(R.string.update_downloading, state.progress ?: 0), color = SumikaColors.textPrimary, fontSize = 13.sp)
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { (state.progress ?: 0) / 100f },
                            color = SumikaColors.accent,
                            trackColor = SumikaColors.outline,
                        )
                    }
                    state.installing ->
                        Text(stringResource(R.string.update_confirm_android), color = SumikaColors.textPrimary, fontSize = 13.sp)
                    !canInstall ->
                        Text(stringResource(R.string.update_need_permission), color = SumikaColors.textSecondary, fontSize = 13.sp)
                }
                state.error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = SumikaColors.danger, fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            if (!busy) {
                Button(
                    onClick = {
                        when {
                            release.apk == null -> runCatching { uri.openUri(release.page) }
                            !canInstall -> context.startActivity(
                                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
                            )
                            else -> updater.install()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent),
                ) {
                    Text(
                        stringResource(
                            when {
                                release.apk == null -> R.string.update_open_page
                                !canInstall -> R.string.update_allow
                                state.error != null -> R.string.update_retry
                                else -> R.string.update_install
                            },
                        ),
                    )
                }
            }
        },
        dismissButton = {
            if (!state.installing) {
                TextButton(onClick = { updater.closeDialog() }) {
                    Text(
                        stringResource(if (state.progress != null) R.string.update_cancel else R.string.update_later),
                        color = SumikaColors.textSecondary,
                    )
                }
            }
        },
    )
}
