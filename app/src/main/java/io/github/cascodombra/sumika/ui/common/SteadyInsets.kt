package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * Room for the system bars, the same while they are hidden: the reader and the player hide them with the page
 * underneath still in sight, and it must not jump.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Modifier.steadyStatusBarPadding(): Modifier = windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)

/** The navigation bar's room, hidden or not. */
val steadyNavigationBar: WindowInsets
    @OptIn(ExperimentalLayoutApi::class)
    @Composable get() = WindowInsets.navigationBarsIgnoringVisibility

/** Height of the status bar, hidden or not. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun steadyStatusBarHeight(): Dp = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
