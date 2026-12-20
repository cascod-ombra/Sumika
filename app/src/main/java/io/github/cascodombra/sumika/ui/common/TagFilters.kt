package io.github.cascodombra.sumika.ui.common

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

/*
 * A tag tapped on a series page becomes a search on its source. The best match is the source's
 * own genre filter (a box or a choice with the same name), so the results really have that tag;
 * when the source has none, the caller searches the tag as text.
 */

private fun same(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

/** Turns on the filter named [tag] in [filters]; true if one was found. */
fun selectTag(filters: FilterList, tag: String): Boolean {
    fun pick(f: Filter<*>): Boolean = when (f) {
        is Filter.CheckBox -> same(f.name, tag).also { if (it) f.state = true }
        is Filter.TriState -> same(f.name, tag).also { if (it) f.state = Filter.TriState.STATE_INCLUDE }
        is Filter.Group<*> -> f.state.filterIsInstance<Filter<*>>().any { pick(it) }
        is Filter.Select<*> -> f.values.indexOfFirst { same(it.toString(), tag) }.let { i -> (i > 0).also { if (it) f.state = i } }
        else -> false
    }
    return filters.any { pick(it) }
}

/** The same for anime sources. */
fun selectAnimeTag(filters: AnimeFilterList, tag: String): Boolean {
    fun pick(f: AnimeFilter<*>): Boolean = when (f) {
        is AnimeFilter.CheckBox -> same(f.name, tag).also { if (it) f.state = true }
        is AnimeFilter.TriState -> same(f.name, tag).also { if (it) f.state = AnimeFilter.TriState.STATE_INCLUDE }
        is AnimeFilter.Group<*> -> f.state.filterIsInstance<AnimeFilter<*>>().any { pick(it) }
        is AnimeFilter.Select<*> -> f.values.indexOfFirst { same(it.toString(), tag) }.let { i -> (i > 0).also { if (it) f.state = i } }
        else -> false
    }
    return filters.any { pick(it) }
}
