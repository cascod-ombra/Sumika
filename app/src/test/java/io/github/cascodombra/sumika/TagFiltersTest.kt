package io.github.cascodombra.sumika

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import io.github.cascodombra.sumika.ui.common.selectTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagFiltersTest {
    private class Box(name: String) : Filter.CheckBox(name)
    private class Tri(name: String) : Filter.TriState(name)
    private class Genres(list: List<Filter<*>>) : Filter.Group<Filter<*>>("Genres", list)
    private class Choice(values: Array<String>) : Filter.Select<String>("Genre", values)

    @Test fun checksBoxInGroupIgnoringCase() {
        val action = Box("Action")
        assertTrue(selectTag(FilterList(Genres(listOf(Box("Comedy"), action))), " action "))
        assertTrue(action.state)
    }

    @Test fun includesTriState() {
        val t = Tri("Fantasy")
        assertTrue(selectTag(FilterList(Genres(listOf(t))), "Fantasy"))
        assertEquals(Filter.TriState.STATE_INCLUDE, t.state)
    }

    @Test fun picksSelectValueButNotTheDefault() {
        val c = Choice(arrayOf("All", "Drama"))
        assertTrue(selectTag(FilterList(c), "drama"))
        assertEquals(1, c.state)
        assertFalse(selectTag(FilterList(Choice(arrayOf("All", "Drama"))), "All"))
    }

    @Test fun noMatchLeavesFiltersAlone() {
        val b = Box("Action")
        assertFalse(selectTag(FilterList(Genres(listOf(b))), "Romance"))
        assertFalse(b.state)
    }
}
