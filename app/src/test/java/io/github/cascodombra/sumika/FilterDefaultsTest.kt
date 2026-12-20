package io.github.cascodombra.sumika

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import io.github.cascodombra.sumika.ui.common.changedFilters
import io.github.cascodombra.sumika.ui.common.rememberDefaults
import io.github.cascodombra.sumika.ui.common.resetFilters
import io.github.cascodombra.sumika.ui.common.selectTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FilterDefaultsTest {
    private class Box(name: String) : Filter.CheckBox(name)
    private class Genres(list: List<Filter<*>>) : Filter.Group<Filter<*>>("Genres", list)

    /** Like extensions that keep one list of genre objects and return it every time. */
    private val shared = listOf<Filter<*>>(Box("Action"), Box("Fantasy"))
    private fun sameObjects() = FilterList(Genres(shared))

    @Test fun sharedObjectsCountAndReset() {
        val id = 4242L
        rememberDefaults(id, sameObjects())
        val f = sameObjects()
        selectTag(f, "Fantasy")
        assertEquals(1, changedFilters(id, f))
        // A "fresh" list is the same objects: still ticked until reset.
        val again = sameObjects()
        assertEquals(1, changedFilters(id, again))
        resetFilters(id, again)
        assertEquals(0, changedFilters(id, f))
        assertFalse((shared[1] as Box).state)
    }

    @Test fun newObjectsEachTime() {
        val id = 4343L
        fun fresh() = FilterList(Genres(listOf(Box("Action"), Box("Fantasy"))))
        rememberDefaults(id, fresh())
        val f = fresh()
        selectTag(f, "action")
        assertEquals(1, changedFilters(id, f))
        resetFilters(id, f)
        assertEquals(0, changedFilters(id, f))
    }
}
