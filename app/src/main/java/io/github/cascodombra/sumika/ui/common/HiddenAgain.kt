package io.github.cascodombra.sumika.ui.common

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.GlassIconButton
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.security.findFragmentActivity
import kotlinx.coroutines.flow.Flow

/** What an open series page may draw. */
enum class SeriesCover { NONE, UNKNOWN, COVERED }

/**
 * Hidden categories close when the app goes to the background; a page left open on one of their series must not
 * show it on the way back. [away]: the app has left the screen since the page was opened. [hidden]: null until known.
 */
fun seriesCover(away: Boolean, revealed: Boolean, hidden: Boolean?): SeriesCover = when {
    !away || revealed || hidden == false -> SeriesCover.NONE
    hidden == null -> SeriesCover.UNKNOWN
    else -> SeriesCover.COVERED
}

@Composable
fun rememberSeriesCover(seriesId: Long, hiddenSeries: () -> Flow<Set<Long>>): SeriesCover {
    val activity = LocalActivity.current
    var away by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (activity?.isChangingConfigurations != true) away = true }
    // Both followed from the start and in the background too: the first frame on the way back must already be the
    // right one. An unknown even for a moment would empty the page of any series and lose its place and selection.
    val revealed by AppLock.hiddenRevealed.collectAsState()
    val hidden by remember { hiddenSeries() }.collectAsState(null)
    return seriesCover(away, revealed, hidden?.contains(seriesId))
}

/** In place of the page of a series in a hidden category, until the hidden ones are shown again. */
@Composable
fun CoveredSeries(cover: SeriesCover, onBack: () -> Unit) {
    val context = LocalContext.current
    val prompt = stringResource(R.string.app_lock_prompt_hidden_title)
    val title = stringResource(R.string.auto_download_hidden)
    // A pane that takes every touch: the page behind must not be reached, by a finger or by a screen reader.
    Box(
        Modifier.fillMaxSize().background(SumikaColors.background).semantics { paneTitle = title }
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        if (cover != SeriesCover.COVERED) return@Box
        Column(Modifier.fillMaxWidth().align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            EmptyState(title, stringResource(R.string.series_covered_body), icon = SumikaIcons.Hide)
            Button(
                onClick = {
                    if (!AppLock.canAuthenticate(context)) AppLock.setHiddenRevealed(true)
                    else context.findFragmentActivity()?.let { activity ->
                        AppLock.authenticate(activity = activity, title = prompt, onSuccess = { AppLock.setHiddenRevealed(true) })
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent),
            ) { Text(stringResource(R.string.library_show_hidden), fontWeight = FontWeight.Bold) }
        }
        Box(Modifier.steadyStatusBarPadding().padding(8.dp)) { GlassIconButton(SumikaIcons.Back, stringResource(R.string.back), onClick = onBack) }
    }
}
