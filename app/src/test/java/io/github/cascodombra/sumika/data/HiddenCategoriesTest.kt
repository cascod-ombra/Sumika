package io.github.cascodombra.sumika.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenCategoriesTest {
    private data class Cat(val id: Long, val name: String, val hidden: Boolean)
    private data class Series(val id: Long, val title: String)
    private data class Link(val seriesId: Long, val categoryId: Long)

    private val categories = listOf(
        Cat(1L, "Reading", hidden = false),
        Cat(2L, "Secret", hidden = true),
        Cat(3L, "Archive", hidden = true),
    )

    private val series = listOf(
        Series(10L, "Uncategorized"),
        Series(20L, "VisibleOnly"),
        Series(30L, "HiddenOnly"),
        Series(40L, "TwoHidden"),
        Series(50L, "Mixed"),
    )

    private val links = categoryLinkMap(
        listOf(
            Link(20L, 1L),
            Link(30L, 2L),
            Link(40L, 2L),
            Link(40L, 3L),
            Link(50L, 1L),
            Link(50L, 2L),
        ),
        seriesId = { it.seriesId },
        categoryId = { it.categoryId },
    )

    private val hiddenIds = setOf(2L, 3L)

    @Test
    fun isSeriesHiddenRules() {
        assertFalse(isSeriesHidden(emptySet(), hiddenIds))
        assertFalse(isSeriesHidden(setOf(1L), hiddenIds))
        assertTrue(isSeriesHidden(setOf(2L), hiddenIds))
        assertTrue(isSeriesHidden(setOf(2L, 3L), hiddenIds))
        assertFalse(isSeriesHidden(setOf(1L, 2L), hiddenIds))
        assertFalse(isSeriesHidden(setOf(2L), emptySet()))
    }

    @Test
    fun visibleCategoriesRespectsRevealFlag() {
        assertEquals(listOf(1L), visibleCategories(categories, revealed = false) { it.hidden }.map { it.id })
        assertEquals(listOf(1L, 2L, 3L), visibleCategories(categories, revealed = true) { it.hidden }.map { it.id })
        assertEquals(emptyList<Cat>(), visibleCategories(emptyList<Cat>(), revealed = false) { it.hidden })
    }

    @Test
    fun filterHiddenSeriesExcludesOnlyAllHiddenWhenNotRevealed() {
        val visible = filterHiddenSeries(series, links, hiddenIds, revealed = false) { it.id }
        assertEquals(listOf(10L, 20L, 50L), visible.map { it.id })
    }

    @Test
    fun filterHiddenSeriesShowsEverythingWhenRevealedOrNoHiddenCategories() {
        val revealed = filterHiddenSeries(series, links, hiddenIds, revealed = true) { it.id }
        assertEquals(listOf(10L, 20L, 30L, 40L, 50L), revealed.map { it.id })

        val noHidden = filterHiddenSeries(series, links, emptySet(), revealed = false) { it.id }
        assertEquals(listOf(10L, 20L, 30L, 40L, 50L), noHidden.map { it.id })
    }

    @Test
    fun categoryLinkMapGroupsCategoriesPerSeries() {
        assertEquals(setOf(2L, 3L), links[40L])
        assertEquals(setOf(1L, 2L), links[50L])
        assertEquals(emptyMap<Long, Set<Long>>(), categoryLinkMap(emptyList<Link>(), { it.seriesId }, { it.categoryId }))
    }

    @Test
    fun hiddenSeriesKeysAndFilterHiddenInterests() {
        data class Entry(val id: Long, val anilistId: Int?, val malId: Int?, val title: String)
        val entries = listOf(
            Entry(10L, 100, 1000, "Uncategorized"),
            Entry(20L, 200, 2000, "Visible Only"),
            Entry(30L, 300, null, "Hidden: Only!"),
            Entry(40L, null, 4000, "Two Hidden"),
            Entry(50L, 500, 5000, "Mixed"),
        )

        val keys = hiddenSeriesKeys(
            items = entries,
            links = links,
            hiddenCategoryIds = hiddenIds,
            revealed = false,
            seriesId = { it.id },
            anilistId = { it.anilistId },
            malId = { it.malId },
            titles = { listOf(it.title) },
        )
        assertEquals(setOf(300), keys.anilistIds)
        assertEquals(setOf(4000), keys.malIds)

        val revealedKeys = hiddenSeriesKeys(
            items = entries,
            links = links,
            hiddenCategoryIds = hiddenIds,
            revealed = true,
            seriesId = { it.id },
            anilistId = { it.anilistId },
            malId = { it.malId },
            titles = { listOf(it.title) },
        )
        assertTrue(revealedKeys.isEmpty)

        val interests = listOf(
            Interest(100, 1000, "Uncategorized", null, false, 1L, 0),
            Interest(200, 2000, "Visible Only", null, false, 2L, 0),
            Interest(300, null, "Other Name", null, false, 3L, 0),
            Interest(null, 4000, "Other Alias", null, false, 4L, 0),
            Interest(null, null, "hidden only", null, false, 5L, 0),
            Interest(500, 5000, "Mixed", null, false, 6L, 0),
        )
        val filtered = filterHiddenInterests(interests, keys)
        assertEquals(listOf("Uncategorized", "Visible Only", "Mixed"), filtered.map { it.title })
        assertEquals(interests, filterHiddenInterests(interests, revealedKeys))
    }
}
