package io.github.cascodombra.sumika.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import io.github.cascodombra.sumika.designsystem.components.GlassButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.SearchField
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.common.focusWhenReady

/** The Library's search: an icon in the header until it is asked for, so the covers start higher. */
@Stable
class LibrarySearch(open: MutableState<Boolean>, query: MutableState<String>) {
    var open by open
        private set
    var query by query
    internal val field = FocusRequester()
    internal var typing by mutableStateOf(false)

    fun toggle() {
        if (open) close() else { open = true; typing = true }
    }

    /** Closing it also forgets the words: a list filtered by something not on screen looks like missing series. */
    fun close() {
        open = false
        typing = false
        query = ""
    }
}

@Composable
fun rememberLibrarySearch(): LibrarySearch {
    val open = rememberSaveable { mutableStateOf(false) }
    val query = rememberSaveable { mutableStateOf("") }
    val search = remember { LibrarySearch(open, query) }
    val keyboard = LocalSoftwareKeyboardController.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Only when the icon opened it: a field that comes back with the page does not bring the keyboard along.
    LaunchedEffect(search.typing) {
        if (!search.typing) return@LaunchedEffect
        try {
            focusWhenReady(search.field, keyboard, lifecycle)
        } finally {
            search.typing = false
        }
    }
    BackHandler(enabled = search.open) { search.close() }
    return search
}

/** The icon of the header, on a soft disc while the field is open. */
@Composable
internal fun LibrarySearchButton(search: LibrarySearch) {
    GlassButton(onClick = search::toggle) {
        Box(
            Modifier.size(42.dp).background(if (search.open) SumikaColors.elevatedSurface else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                SumikaIcons.Search,
                stringResource(if (search.open) R.string.library_search_close else R.string.library_search_hint),
                tint = SumikaColors.textPrimary,
            )
        }
    }
}

@Composable
fun LibrarySearchField(search: LibrarySearch, modifier: Modifier = Modifier) {
    SearchField(
        value = search.query,
        onValueChange = { search.query = it },
        hint = stringResource(R.string.library_search_hint),
        onSearch = {},
        focus = search.field,
        modifier = modifier,
    )
}

/** How much of a series is done, 0 to 1; null when nothing is, so its cover stays clean. */
fun seriesProgress(total: Int, left: Int): Float? =
    if (total <= 0 || left >= total) null else ((total - left).toFloat() / total).coerceIn(0f, 1f)

/** How many of [series] each category has; under null, all of them. */
fun categoryCounts(series: List<Long>, links: Map<Long, Set<Long>>): Map<Long?, Int> {
    val counts = HashMap<Long?, Int>()
    counts[null] = series.size
    series.forEach { id -> links[id].orEmpty().forEach { c -> counts[c] = (counts[c] ?: 0) + 1 } }
    return counts
}
