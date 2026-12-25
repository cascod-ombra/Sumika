package io.github.cascodombra.sumika.ui.common

import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** Download state of one chapter or episode, for the icon at the end of its row. */
sealed interface ItemDownload {
    data object None : ItemDownload
    data class Queued(val done: Int, val total: Int, val error: String?, val paused: Boolean = false) : ItemDownload
    data object Done : ItemDownload
}

/** Download state next to a chapter or episode: a ring while queued (filling with progress), an error icon on failure, a tick once downloaded. */
@Composable
fun DownloadState(
    state: ItemDownload,
    accent: Color,
    doneDescription: String = stringResource(R.string.manga_downloaded),
) {
    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        when (state) {
            ItemDownload.None -> Unit
            ItemDownload.Done -> Icon(SumikaIcons.Downloaded, doneDescription, tint = accent, modifier = Modifier.size(20.dp))
            is ItemDownload.Queued -> if (state.error != null) {
                Icon(SumikaIcons.Error, state.error, tint = SumikaColors.danger, modifier = Modifier.size(22.dp))
            } else if (state.paused) {
                Icon(SumikaIcons.Pause, stringResource(R.string.download_paused), tint = SumikaColors.textSecondary, modifier = Modifier.size(20.dp))
            } else if (state.total > 0) {
                CircularProgressIndicator(
                    progress = { state.done / state.total.toFloat() },
                    color = accent, trackColor = SumikaColors.outline, strokeWidth = 2.5.dp, modifier = Modifier.size(18.dp),
                )
            } else {
                CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
internal fun DownloadControls(canPause: Boolean, canResume: Boolean, pause: () -> Unit, resume: () -> Unit) {
    Row(Modifier.padding(horizontal = 4.dp)) {
        if (canPause) TextButton(onClick = pause) {
            Text(stringResource(R.string.download_pause_all), color = SumikaColors.accent)
        }
        if (canResume) TextButton(onClick = resume) {
            Text(stringResource(R.string.download_resume_all), color = SumikaColors.accent)
        }
    }
}

@Composable
internal fun DownloadPauseButton(paused: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(
            if (paused) SumikaIcons.Play else SumikaIcons.Pause,
            stringResource(if (paused) R.string.download_resume else R.string.download_pause),
            tint = SumikaColors.textSecondary,
        )
    }
}
