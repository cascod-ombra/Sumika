package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlinx.coroutines.delay

/** Shortest time the wheel stays: a refresh that ends at once must still be seen. */
private const val SHOWN_MS = 600L

/**
 * Pulling the list down from its top asks for fresh content. Only for screens whose content comes from outside:
 * what is read from the phone is always up to date already.
 *
 * The wheel shows only what the finger asked for, never a refresh the screen started by itself. [long] is for work
 * of minutes with its own progress on the page: the wheel only says that it has started.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Refreshable(
    running: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier.fillMaxSize(),
    enabled: Boolean = true,
    long: Boolean = false,
    top: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    var pulled by remember { mutableStateOf(false) }
    val state = rememberPullToRefreshState()
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(pulled, running) {
        if (!pulled) return@LaunchedEffect
        delay(SHOWN_MS)
        if (long || !running) pulled = false
    }
    Box(
        modifier.pullToRefresh(isRefreshing = pulled, state = state, enabled = enabled, onRefresh = {
            haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
            pulled = true
            if (!running) onRefresh()
        }),
    ) {
        content()
        PullToRefreshDefaults.Indicator(
            state = state, isRefreshing = pulled,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = top),
            containerColor = SumikaColors.cardSurface, color = SumikaColors.accent,
        )
    }
}
