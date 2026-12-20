package io.github.cascodombra.sumika

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import io.github.cascodombra.sumika.ui.common.FilterPreset
import io.github.cascodombra.sumika.ui.common.FilterPresets
import io.github.cascodombra.sumika.ui.common.SavedFilterEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterPresetsTest {
    // Manga test filter subclasses (abstract constructors in extension API)
    private class MHeader(name: String) : Filter.Header(name)
    private class MSep : Filter.Separator()
    private class MText(name: String, state: String = "") : Filter.Text(name, state)
    private class MCheck(name: String, state: Boolean = false) : Filter.CheckBox(name, state)
    private class MTri(name: String, state: Int = STATE_IGNORE) : Filter.TriState(name, state)
    private class MSelect(name: String, values: Array<String>, state: Int = 0) : Filter.Select<String>(name, values, state)
    private class MSort(name: String, values: Array<String>, state: Selection? = null) : Filter.Sort(name, values, state)
    private class MGroup(name: String, state: List<Filter<*>>) : Filter.Group<Filter<*>>(name, state)

    // Anime test filter subclasses
    private class AHeader(name: String) : AnimeFilter.Header(name)
    private class ASep : AnimeFilter.Separator()
    private class AText(name: String, state: String = "") : AnimeFilter.Text(name, state)
    private class ACheck(name: String, state: Boolean = false) : AnimeFilter.CheckBox(name, state)
    private class ATri(name: String, state: Int = STATE_IGNORE) : AnimeFilter.TriState(name, state)
    private class ASelect(name: String, values: Array<String>, state: Int = 0) : AnimeFilter.Select<String>(name, values, state)
    private class ASort(name: String, values: Array<String>, state: Selection? = null) : AnimeFilter.Sort(name, values, state)
    private class AGroup(name: String, state: List<AnimeFilter<*>>) : AnimeFilter.Group<AnimeFilter<*>>(name, state)

    @Test fun `manga filter round trip via json skips headers and separators`() {
        val original = FilterList(
            MHeader("Top header"),
            MText("Author", "Miura"),
            MText("Empty", ""),
            MSep(),
            MCheck("Completed", true),
            MCheck("Adult", false),
            MTri("NSFW", Filter.TriState.STATE_EXCLUDE),
            MSelect("Status", arrayOf("All", "Ongoing", "Done"), 2),
            MSelect("Type", arrayOf("Any", "Manga"), 0),
            MSort("Sort", arrayOf("Latest", "Popular", "Rating"), Filter.Sort.Selection(2, true)),
            MGroup(
                "Genres",
                listOf(
                    MHeader("Inside header"),
                    MTri("Action", Filter.TriState.STATE_INCLUDE),
                    MTri("Horror", Filter.TriState.STATE_EXCLUDE),
                    MTri("Comedy", Filter.TriState.STATE_IGNORE),
                    MSep(),
                    MGroup(
                        "Sub",
                        listOf(
                            MCheck("Colored", true),
                            MText("Tag", "seinen"),
                        ),
                    ),
                ),
            ),
        )

        val entries = FilterPresets.capture(original)
        // Header and separator skipped: 9 top-level serialisable filters.
        assertEquals(9, entries.size)
        val encoded = FilterPresets.encodeList(listOf(FilterPreset("Favs", isDefault = true, filters = entries)))
        val decoded = FilterPresets.decodeList(encoded).single()
        assertEquals("Favs", decoded.name)
        assertTrue(decoded.isDefault)

        // Fresh list with opposite/default values
        val target = FilterList(
            MHeader("Top header"),
            MText("Author", "Old"),
            MText("Empty", "ShouldClear"),
            MSep(),
            MCheck("Completed", false),
            MCheck("Adult", true),
            MTri("NSFW", Filter.TriState.STATE_INCLUDE),
            MSelect("Status", arrayOf("All", "Ongoing", "Done"), 0),
            MSelect("Type", arrayOf("Any", "Manga"), 1),
            MSort("Sort", arrayOf("Latest", "Popular", "Rating"), Filter.Sort.Selection(0, false)),
            MGroup(
                "Genres",
                listOf(
                    MHeader("Inside header"),
                    MTri("Action", Filter.TriState.STATE_IGNORE),
                    MTri("Horror", Filter.TriState.STATE_INCLUDE),
                    MTri("Comedy", Filter.TriState.STATE_INCLUDE),
                    MSep(),
                    MGroup(
                        "Sub",
                        listOf(
                            MCheck("Colored", false),
                            MText("Tag", "wrong"),
                        ),
                    ),
                ),
            ),
        )

        FilterPresets.apply(target, decoded.filters)

        assertEquals("Miura", (target[1] as MText).state)
        assertEquals("", (target[2] as MText).state)
        assertTrue((target[4] as MCheck).state)
        assertFalse((target[5] as MCheck).state)
        assertEquals(Filter.TriState.STATE_EXCLUDE, (target[6] as MTri).state)
        assertEquals(2, (target[7] as MSelect).state)
        assertEquals(0, (target[8] as MSelect).state)
        assertEquals(Filter.Sort.Selection(2, true), (target[9] as MSort).state)
        val group = (target[10] as MGroup).state
        assertEquals(Filter.TriState.STATE_INCLUDE, (group[1] as MTri).state)
        assertEquals(Filter.TriState.STATE_EXCLUDE, (group[2] as MTri).state)
        assertEquals(Filter.TriState.STATE_IGNORE, (group[3] as MTri).state)
        val sub = (group[5] as MGroup).state
        assertTrue((sub[0] as MCheck).state)
        assertEquals("seinen", (sub[1] as MText).state)
    }

    @Test fun `sort with false ascending and null state behave safely`() {
        val withFalse = FilterList(MSort("Order", arrayOf("New", "Old"), Filter.Sort.Selection(0, false)))
        val withNull = FilterList(MSort("Order", arrayOf("New", "Old"), null))

        val encoded = FilterPresets.encodeList(listOf(FilterPreset("S", filters = FilterPresets.capture(withFalse))))
        val decoded = FilterPresets.decodeList(encoded).single()
        val target = FilterList(MSort("Order", arrayOf("New", "Old"), Filter.Sort.Selection(1, true)))
        FilterPresets.apply(target, decoded.filters)
        assertEquals(Filter.Sort.Selection(0, false), (target[0] as MSort).state)

        val nullEntries = FilterPresets.capture(withNull)
        val target2 = FilterList(MSort("Order", arrayOf("New", "Old"), Filter.Sort.Selection(1, true)))
        FilterPresets.apply(target2, nullEntries)
        // Missing sort selection does not wipe live sort state.
        assertEquals(Filter.Sort.Selection(1, true), (target2[0] as MSort).state)
    }

    @Test fun `anime filter round trip works identically`() {
        val original = AnimeFilterList(
            AHeader("Info"),
            AText("Studio", "Bones"),
            ASep(),
            ACheck("Subbed", true),
            ATri("Dub", AnimeFilter.TriState.STATE_EXCLUDE),
            ASelect("Season", arrayOf("All", "Winter", "Spring"), 1),
            ASort("Sort", arrayOf("Popular", "Recent"), AnimeFilter.Sort.Selection(1, false)),
            AGroup("Genres", listOf(ATri("Shounen", AnimeFilter.TriState.STATE_INCLUDE))),
        )
        val encoded = FilterPresets.encodeList(listOf(FilterPreset("AnimeFav", filters = FilterPresets.captureAnime(original))))
        val decoded = FilterPresets.decodeList(encoded).single()

        val target = AnimeFilterList(
            AHeader("Info"),
            AText("Studio", ""),
            ASep(),
            ACheck("Subbed", false),
            ATri("Dub", AnimeFilter.TriState.STATE_IGNORE),
            ASelect("Season", arrayOf("All", "Winter", "Spring"), 0),
            ASort("Sort", arrayOf("Popular", "Recent"), AnimeFilter.Sort.Selection(0, true)),
            AGroup("Genres", listOf(ATri("Shounen", AnimeFilter.TriState.STATE_IGNORE))),
        )
        FilterPresets.applyAnime(target, decoded.filters)

        assertEquals("Bones", (target[1] as AText).state)
        assertTrue((target[3] as ACheck).state)
        assertEquals(AnimeFilter.TriState.STATE_EXCLUDE, (target[4] as ATri).state)
        assertEquals(1, (target[5] as ASelect).state)
        assertEquals(AnimeFilter.Sort.Selection(1, false), (target[6] as ASort).state)
        assertEquals(AnimeFilter.TriState.STATE_INCLUDE, ((target[7] as AGroup).state[0] as ATri).state)
    }

    @Test fun `shifted positions still match by name and type`() {
        val saved = FilterPresets.capture(
            FilterList(
                MCheck("Completed", true),
                MSelect("Status", arrayOf("All", "Ongoing", "Hiatus"), 2),
                MGroup("Genres", listOf(MTri("Action", Filter.TriState.STATE_INCLUDE), MTri("Drama", Filter.TriState.STATE_EXCLUDE))),
            ),
        )
        // Extension update added headers and a brand new filter at the top and inside Genres.
        val updated = FilterList(
            MHeader("New header"),
            MText("Publisher", "Default"),
            MSep(),
            MCheck("Completed", false),
            MSelect("Status", arrayOf("All", "Ongoing", "Hiatus"), 0),
            MGroup(
                "Genres",
                listOf(
                    MTri("Isekai", Filter.TriState.STATE_IGNORE),
                    MTri("Action", Filter.TriState.STATE_IGNORE),
                    MTri("Drama", Filter.TriState.STATE_IGNORE),
                ),
            ),
        )
        FilterPresets.apply(updated, saved)

        assertEquals("Default", (updated[1] as MText).state)
        assertTrue((updated[3] as MCheck).state)
        assertEquals(2, (updated[4] as MSelect).state)
        val genres = (updated[5] as MGroup).state
        assertEquals(Filter.TriState.STATE_IGNORE, (genres[0] as MTri).state)
        assertEquals(Filter.TriState.STATE_INCLUDE, (genres[1] as MTri).state)
        assertEquals(Filter.TriState.STATE_EXCLUDE, (genres[2] as MTri).state)
    }

    @Test fun `mismatched unknown and out of range entries are skipped safely`() {
        val entries = listOf(
            SavedFilterEntry("future_widget", "Weird", 0, text = "x"),
            SavedFilterEntry("checkbox", "Renamed", 0, bool = true),
            SavedFilterEntry("text", "Completed", 1, text = "wrong type"),
            SavedFilterEntry("select", "Status", 2, num = 99),
            SavedFilterEntry("select", "Status", 2, num = -1),
            SavedFilterEntry("tristate", "NSFW", 3, num = 5),
            SavedFilterEntry("sort", "Sort", 4, num = 10, asc = true),
            SavedFilterEntry("sort", "Sort", 4, num = 1, asc = null),
            SavedFilterEntry("checkbox", "Valid", 5, bool = true),
        )
        val target = FilterList(
            MCheck("Completed", false),
            MSelect("Status", arrayOf("All", "Done"), 1),
            MTri("NSFW", Filter.TriState.STATE_IGNORE),
            MSort("Sort", arrayOf("Latest", "Popular"), Filter.Sort.Selection(0, false)),
            MCheck("Valid", false),
        )
        FilterPresets.apply(target, entries)

        assertFalse((target[0] as MCheck).state)
        assertEquals(1, (target[1] as MSelect).state)
        assertEquals(Filter.TriState.STATE_IGNORE, (target[2] as MTri).state)
        assertEquals(Filter.Sort.Selection(0, false), (target[3] as MSort).state)
        assertTrue((target[4] as MCheck).state)
    }

    @Test fun `corrupt json returns empty list without crashing`() {
        assertTrue(FilterPresets.decodeList(null).isEmpty())
        assertTrue(FilterPresets.decodeList("").isEmpty())
        assertTrue(FilterPresets.decodeList("{not valid json").isEmpty())
        assertTrue(FilterPresets.decodeList("{\"wrong\": 1}").isEmpty())
    }

    @Test fun `upsert rename delete setDefault and merge rules`() {
        val a = FilterPreset("Action", isDefault = true, filters = listOf(SavedFilterEntry("checkbox", "Action", 0, bool = true)))
        val b = FilterPreset("Sci-Fi", isDefault = false, filters = listOf(SavedFilterEntry("checkbox", "Sci-Fi", 0, bool = true)))

        var list = FilterPresets.upsert(emptyList(), a)
        list = FilterPresets.upsert(list, b)
        assertEquals(2, list.size)

        // Updating same name preserves default flag
        val aUpdated = FilterPreset("action", isDefault = false, filters = listOf(SavedFilterEntry("checkbox", "Action", 0, bool = false)))
        list = FilterPresets.upsert(list, aUpdated)
        assertEquals(2, list.size)
        assertTrue(list.first { it.name.equals("Action", ignoreCase = true) }.isDefault)

        // Setting another default clears the previous one
        list = FilterPresets.setDefault(list, "Sci-Fi", true)
        assertEquals(1, list.count { it.isDefault })
        assertTrue(list.first { it.name == "Sci-Fi" }.isDefault)

        // Renaming preserves default status
        list = FilterPresets.rename(list, "Sci-Fi", "Cyberpunk")
        assertTrue(list.first { it.name == "Cyberpunk" }.isDefault)
        assertNull(list.firstOrNull { it.name == "Sci-Fi" })

        // Merge keeps existing entries and avoids duplicate defaults
        val incoming = listOf(
            FilterPreset("Cyberpunk", isDefault = false, filters = emptyList()),
            FilterPreset("Comedy", isDefault = true, filters = listOf(SavedFilterEntry("checkbox", "Comedy", 0, bool = true))),
        )
        val merged = FilterPresets.merge(list, incoming)
        assertEquals(3, merged.size)
        // Existing Cyberpunk untouched
        assertEquals(1, merged.first { it.name == "Cyberpunk" }.filters.size)
        assertTrue(merged.first { it.name == "Cyberpunk" }.isDefault)
        // Incoming default suppressed because existing already had a default
        assertFalse(merged.first { it.name == "Comedy" }.isDefault)
        // Merging again is idempotent
        assertEquals(merged, FilterPresets.merge(merged, incoming))

        // Delete removes matching item
        val afterDelete = FilterPresets.delete(merged, "comedy")
        assertEquals(2, afterDelete.size)
        assertNull(afterDelete.firstOrNull { it.name.equals("Comedy", ignoreCase = true) })
    }
}
