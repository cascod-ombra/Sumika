package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.rounded.DownloadDone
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
    data class Queued(val done: Int, val total: Int, val error: String?) : ItemDownload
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
            ItemDownload.Done -> Icon(Icons.Rounded.DownloadDone, doneDescription, tint = accent, modifier = Modifier.size(20.dp))
            is ItemDownload.Queued -> if (state.error != null) {
                Icon(Icons.Outlined.ErrorOutline, state.error, tint = SumikaColors.danger, modifier = Modifier.size(22.dp))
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
