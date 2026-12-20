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
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.Recommendation
import io.github.cascodombra.sumika.data.recommendations
import io.github.cascodombra.sumika.data.trending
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
    val trending = HashMap<String, Pair<Long, List<Recommendation>>>()
    val because = HashMap<String, List<Recommendation>>()
}

/**
 * "Popular on <source>" with its order chips. One of these is shown for every favourite source.
 * [load] gets the chosen order key; the list is cached per source and order.
 */
@Composable
fun <T : Any> PopularSection(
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
    val list by produceState(cached.orEmpty(), cacheKey) {
        val hit = HomeRowCache.popular[cacheKey]
        if (hit != null && System.currentTimeMillis() - hit.first < HomeRowCache.TTL) return@produceState
        value = emptyList()
        runCatching { withContext(Dispatchers.IO) { load(sortKey) } }.onSuccess {
            HomeRowCache.popular[cacheKey] = System.currentTimeMillis() to it
            value = it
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
        if (list.isEmpty()) {
            Text(stringResource(R.string.home_loading), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
        } else {
            CoverRow(list.take(20), key = key) { card(it) }
        }
    }
}

/** AniList trending for "MANGA" or "ANIME"; empty while loading or offline. */
@Composable
fun rememberTrending(type: String): List<Recommendation> {
    val app = LocalContext.current.applicationContext as SumikaApplication
    val list by produceState(HomeRowCache.trending[type]?.second.orEmpty(), type) {
        val hit = HomeRowCache.trending[type]
        if (hit != null && System.currentTimeMillis() - hit.first < HomeRowCache.TTL) return@produceState
        runCatching { app.scores.trending(type, app.http) }.onSuccess {
            HomeRowCache.trending[type] = System.currentTimeMillis() to it
            value = it
        }
    }
    return list
}

/** AniList "if you liked this" for one series only; [exclude] are normalised titles already known. */
@Composable
fun rememberBecause(anilistId: Int?, exclude: Set<String>): List<Recommendation> {
    val app = LocalContext.current.applicationContext as SumikaApplication
    val k = anilistId?.toString() ?: ""
    val list by produceState(HomeRowCache.because[k].orEmpty(), k) {
        if (anilistId == null || HomeRowCache.because[k] != null) return@produceState
        runCatching { app.scores.recommendations(listOf(anilistId), exclude, app.http) }.onSuccess {
            HomeRowCache.because[k] = it
            value = it
        }
    }
    return list
}

/** A row of AniList titles; tapping one searches it in the sources. */
@Composable
fun AniListRow(title: String, items: List<Recommendation>, onTap: (Recommendation) -> Unit) {
    Column {
        SectionHeader(title)
        CoverRow(items, key = { it.anilistId }) { r ->
            CoverCard(title = r.title, cover = r.cover, subtitle = stringResource(R.string.home_rec_tap)) { onTap(r) }
        }
    }
}

/** Series started and then left: not finished, last opened more than [days] days ago. */
fun <T> unfinished(rows: List<T>, now: Long, days: Int = 14, lastAt: (T) -> Long, left: (T) -> Int, total: (T) -> Int): List<T> {
    val limit = now - days * 24L * 3600 * 1000
    return rows.filter { lastAt(it) in 1 until limit && left(it) > 0 && left(it) < total(it) }.sortedByDescending(lastAt)
}

/** A daily pick from the library: the same 12 all day, different tomorrow. Only for libraries of 6 or more. */
fun <T> dailyPick(rows: List<T>, day: Long = System.currentTimeMillis() / 86_400_000L): List<T> =
    if (rows.size < 6) emptyList() else rows.shuffled(kotlin.random.Random(day)).take(12)
