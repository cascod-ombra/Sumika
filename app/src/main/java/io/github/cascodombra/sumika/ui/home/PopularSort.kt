package io.github.cascodombra.sumika.ui.home

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.SManga
import io.github.cascodombra.sumika.designsystem.components.PillChip

/** One way to order the "Popular on" row: the source's popular list, its latest, or one of its own sorts. */
data class SortOption(val key: String, val label: String)

/**
 * Order of the "Popular on" row on Home, saved per source. Keys: "popular", "latest",
 * or "sort:<index>" for the n-th value of the source's own Sort filter (newest/most first).
 */
object PopularSort {
    const val POPULAR = "popular"
    const val LATEST = "latest"
    private const val SORT = "sort:"

    private fun p(c: Context) = c.getSharedPreferences("sumika_prefs", Context.MODE_PRIVATE)
    fun saved(c: Context, sourceId: Long): String = p(c).getString("home_sort_$sourceId", POPULAR) ?: POPULAR
    fun save(c: Context, sourceId: Long, key: String) = p(c).edit().putString("home_sort_$sourceId", key).apply()

    /** Options in order; source sorts whose name repeats "Popular"/"Latest" are kept, they may differ. */
    fun options(popular: String, latest: String, supportsLatest: Boolean, sortValues: List<String>): List<SortOption> {
        val out = mutableListOf(SortOption(POPULAR, popular))
        if (supportsLatest) out += SortOption(LATEST, latest)
        sortValues.forEachIndexed { i, v -> if (v.isNotBlank()) out += SortOption("$SORT$i", v.trim()) }
        return out
    }

    /** Name sorts read A to Z; every other sort (dates, counts, ratings) shows the newest or most first. */
    fun ascending(label: String): Boolean =
        label.lowercase().let { l -> listOf("alpha", "title", "name", "a-z", "a–z").any { it in l } }

    fun sortIndex(key: String): Int? = key.removePrefix(SORT).takeIf { key.startsWith(SORT) }?.toIntOrNull()

    fun mangaSortValues(src: CatalogueSource): List<String> =
        runCatching { src.getFilterList().filterIsInstance<Filter.Sort>().firstOrNull()?.values?.toList() }.getOrNull().orEmpty()

    fun animeSortValues(src: AnimeCatalogueSource): List<String> =
        runCatching { src.getFilterList().filterIsInstance<AnimeFilter.Sort>().firstOrNull()?.values?.toList() }.getOrNull().orEmpty()

    suspend fun loadManga(src: CatalogueSource, key: String): List<SManga> {
        val i = sortIndex(key)
        return when {
            key == LATEST && src.supportsLatest -> src.getLatestUpdates(1).mangas
            i != null -> {
                val filters = src.getFilterList()
                val sort = filters.filterIsInstance<Filter.Sort>().firstOrNull()
                if (sort == null || i !in sort.values.indices) src.getPopularManga(1).mangas
                else {
                    sort.state = Filter.Sort.Selection(i, ascending(sort.values[i]))
                    src.getSearchManga(1, "", filters).mangas
                }
            }
            else -> src.getPopularManga(1).mangas
        }
    }

    suspend fun loadAnime(src: AnimeCatalogueSource, key: String): List<SAnime> {
        val i = sortIndex(key)
        return when {
            key == LATEST && src.supportsLatest -> src.getLatestUpdates(1).animes
            i != null -> {
                val filters = src.getFilterList()
                val sort = filters.filterIsInstance<AnimeFilter.Sort>().firstOrNull()
                if (sort == null || i !in sort.values.indices) src.getPopularAnime(1).animes
                else {
                    sort.state = AnimeFilter.Sort.Selection(i, ascending(sort.values[i]))
                    src.getSearchAnime(1, "", filters).animes
                }
            }
            else -> src.getPopularAnime(1).animes
        }
    }
}

/** Chip row under "Popular on" to pick the order. */
@Composable
fun SortChips(options: List<SortOption>, selected: String, onPick: (String) -> Unit) {
    if (options.size < 2) return
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = Modifier,
    ) {
        items(options, key = { it.key }) { o -> PillChip(o.label, selected = o.key == selected) { onPick(o.key) } }
    }
}
