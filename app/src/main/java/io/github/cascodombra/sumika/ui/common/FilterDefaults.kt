package io.github.cascodombra.sumika.ui.common

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import java.util.concurrent.ConcurrentHashMap

/*
 * Some extensions hand out the same filter objects on every getFilterList() call, so a box ticked
 * once stays ticked in every "fresh" list: Reset did nothing and the counter read 0. The starting
 * state of each source's filters is kept here the first time they are read in this process, and
 * counting and resetting compare against it, in list order.
 */

private val mangaDefaults = ConcurrentHashMap<Long, List<Any?>>()
private val animeDefaults = ConcurrentHashMap<Long, List<Any?>>()

/** Every filter of [list] in order, groups opened. */
private fun flatManga(list: List<Filter<*>>): List<Filter<*>> = list.flatMap { f ->
    if (f is Filter.Group<*>) listOf(f) + flatManga(f.state.filterIsInstance<Filter<*>>()) else listOf(f)
}

private fun flatAnime(list: List<AnimeFilter<*>>): List<AnimeFilter<*>> = list.flatMap { f ->
    if (f is AnimeFilter.Group<*>) listOf(f) + flatAnime(f.state.filterIsInstance<AnimeFilter<*>>()) else listOf(f)
}

private fun Filter<*>.counts() = this !is Filter.Header && this !is Filter.Separator && this !is Filter.Group<*>
private fun AnimeFilter<*>.counts() = this !is AnimeFilter.Header && this !is AnimeFilter.Separator && this !is AnimeFilter.Group<*>

/** Remembers the starting state of [sourceId]'s filters; only the first call counts. */
fun rememberDefaults(sourceId: Long, filters: FilterList) {
    mangaDefaults.computeIfAbsent(sourceId) { flatManga(filters.list).map { it.state } }
}

fun rememberAnimeDefaults(sourceId: Long, filters: AnimeFilterList) {
    animeDefaults.computeIfAbsent(sourceId) { flatAnime(filters.list).map { it.state } }
}

/** How many filters differ from the start. */
fun changedFilters(sourceId: Long, filters: FilterList): Int {
    val start = mangaDefaults[sourceId] ?: return 0
    return flatManga(filters.list).withIndex().count { (i, f) -> f.counts() && i < start.size && f.state != start[i] }
}

fun changedAnimeFilters(sourceId: Long, filters: AnimeFilterList): Int {
    val start = animeDefaults[sourceId] ?: return 0
    return flatAnime(filters.list).withIndex().count { (i, f) -> f.counts() && i < start.size && f.state != start[i] }
}

/** Puts every filter back to its starting state. */
@Suppress("UNCHECKED_CAST")
fun resetFilters(sourceId: Long, filters: FilterList) {
    val start = mangaDefaults[sourceId] ?: return
    flatManga(filters.list).forEachIndexed { i, f -> if (f.counts() && i < start.size) (f as Filter<Any?>).state = start[i] }
}

@Suppress("UNCHECKED_CAST")
fun resetAnimeFilters(sourceId: Long, filters: AnimeFilterList) {
    val start = animeDefaults[sourceId] ?: return
    flatAnime(filters.list).forEachIndexed { i, f -> if (f.counts() && i < start.size) (f as AnimeFilter<Any?>).state = start[i] }
}
