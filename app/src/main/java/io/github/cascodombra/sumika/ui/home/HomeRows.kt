package io.github.cascodombra.sumika.ui.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.data.Recommendation
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.common.CoverCard
import io.github.cascodombra.sumika.ui.common.CoverRow
import io.github.cascodombra.sumika.ui.common.SectionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lists fetched for Home, kept while the app runs so switching tabs does not reload them. */
internal object HomeRowCache {
    const val TTL = 30 * 60 * 1000L
    val popular = HashMap<String, Pair<Long, List<Any>>>()
}

/**
 * "Popular on <source>" with its order chips. One of these is shown for every favourite source.
 * [load] gets the chosen order key; the list is cached per source and order.
 */
@Composable
internal fun <T : Any> PopularSection(
    refresh: HomeRefresh,
    sourceId: Long,
    sourceName: String,
    options: List<SortOption>,
    load: suspend (String) -> List<T>,
    key: (T) -> Any,
    onSeeAll: (() -> Unit)?,
    card: @Composable (T) -> Unit,
) {
    val context = LocalContext.current
    var sortKey by remember(sourceId) { mutableStateOf(PopularSort.saved(context, sourceId)) }
    val cacheKey = "$sourceId|$sortKey"
    @Suppress("UNCHECKED_CAST")
    val cached = HomeRowCache.popular[cacheKey]?.second as? List<T>
    var retry by remember(cacheKey) { mutableStateOf(0) }
    var problem by remember(cacheKey) { mutableStateOf<String?>(null) }
    val list by produceState(cached.orEmpty(), cacheKey, retry, refresh.tick) {
        val hit = HomeRowCache.popular[cacheKey]
        value = cached.orEmpty()
        if (hit != null && refresh.fresh(hit.first)) return@produceState
        problem = null
        try {
            val fresh = refresh.track { withContext(Dispatchers.IO) { load(sortKey).distinctBy(key) } }
            if (fresh.isNotEmpty()) {
                HomeRowCache.popular[cacheKey] = System.currentTimeMillis() to fresh
                value = fresh
            } else if (value.isEmpty()) problem = "No titles found."
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            if (value.isEmpty()) problem = "Could not load titles."
        }
    }
    Column {
        if (onSeeAll != null) {
            SectionHeader(stringResource(R.string.home_popular_on, sourceName), stringResource(R.string.home_see_all), onSeeAll)
        } else {
            SectionHeader(stringResource(R.string.home_popular_on, sourceName))
        }
        SortChips(options, sortKey) { sortKey = it; PopularSort.save(context, sourceId, it) }
        Spacer(Modifier.padding(top = 10.dp))
        if (problem != null) {
            androidx.compose.material3.TextButton(onClick = { retry++ }) {
                Text("$problem  " + stringResource(R.string.update_retry), color = SumikaColors.textPrimary)
            }
        }
        if (list.isEmpty() && problem == null) {
            Text(stringResource(R.string.home_loading), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
        } else if (list.isNotEmpty()) {
            CoverRow(list.take(20), key = key) { card(it) }
        }
    }
}

/** A row of AniList titles; tapping one searches it in the sources. */
@Composable
fun AniListRow(title: String, items: List<Recommendation>, onTap: (Recommendation) -> Unit) {
    Column {
        SectionHeader(title)
        CoverRow(items, key = { it.anilistId }) { r ->
            CoverCard(title = r.title, cover = r.cover) { onTap(r) }
        }
    }
}

/** One series in the row of what is new: its newest item, and how many are waiting. */
data class NewInSeries<T>(val newest: T, val count: Int)

/** [rows] (newest first) with one entry per series, in the same order. What is [done] already is not news. */
fun <T> newBySeries(rows: List<T>, series: (T) -> Long, done: (T) -> Boolean): List<NewInSeries<T>> =
    rows.filterNot(done).groupBy(series).values.map { NewInSeries(it.first(), it.size) }

/** How far along the bar of "Continue" is, or null when there is nothing to show: finished, not started, or length unknown. */
fun continueProgress(done: Boolean?, at: Long, total: Long): Float? =
    if (done != false || at <= 0 || total <= 0) null else (at.toFloat() / total).coerceIn(0f, 1f)

/** Series started and then left: not finished, last opened more than [days] days ago. */
fun <T> unfinished(rows: List<T>, now: Long, days: Int = 14, lastAt: (T) -> Long, left: (T) -> Int, total: (T) -> Int): List<T> {
    val limit = now - days * 24L * 3600 * 1000
    return rows.filter { lastAt(it) in 1 until limit && left(it) > 0 && left(it) < total(it) }.sortedByDescending(lastAt)
}

/** A daily pick from the library: the same 12 all day, different tomorrow. Only for libraries of 6 or more. */
fun <T> dailyPick(rows: List<T>, day: Long = System.currentTimeMillis() / 86_400_000L): List<T> =
    if (rows.size < 6) emptyList() else rows.shuffled(kotlin.random.Random(day)).take(12)
