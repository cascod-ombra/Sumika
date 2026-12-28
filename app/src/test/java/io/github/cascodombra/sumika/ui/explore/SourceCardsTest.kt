package io.github.cascodombra.sumika.ui.explore

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceCardsTest {
    private fun s(id: Long, name: String, lang: String, ext: String = "x") = SourceEntry(id, name, lang, ext)
    private fun names(groups: List<SourceGroup>) = groups.map { g -> g.name + g.entries.map { it.lang } }

    @Test
    fun languagesOfOneSourceShareACard() {
        val groups = groupSources(listOf(s(1, "Movie", "it"), s(2, "Movie", "en"), s(3, "Tv", "it")), emptySet())
        assertEquals(listOf("Movie[en, it]", "Tv[it]"), names(groups))
    }

    @Test
    fun sameNameFromTwoExtensionsStaysApart() =
        assertEquals(2, groupSources(listOf(s(1, "Manga", "it", "a"), s(2, "Manga", "en", "b")), emptySet()).size)

    @Test
    fun sameNameAndLanguageStaysApart() =
        assertEquals(listOf(1, 1), groupSources(listOf(s(1, "Manga", "it"), s(2, "Manga", "it")), emptySet()).map { it.entries.size })

    @Test
    fun starredFirstThenByNameWhateverTheCase() {
        val groups = groupSources(listOf(s(1, "alpha", "it"), s(2, "Beta", "it"), s(3, "Zeta", "it"), s(4, "Zeta", "en")), setOf(4L))
        assertEquals(listOf("Zeta", "alpha", "Beta"), groups.map { it.name })
    }

    @Test
    fun aCardKeepsItsKeyWhenStarred() {
        val list = listOf(s(3, "Zeta", "it"), s(4, "Zeta", "en"))
        assertEquals(groupSources(list, emptySet()).map { it.key }, groupSources(list, setOf(3L)).map { it.key })
    }

    @Test
    fun theSameSourceTwiceIsOneCard() = assertEquals(1, groupSources(listOf(s(1, "Manga", "it"), s(1, "Manga", "it")), emptySet()).size)

    @Test fun none() = assertEquals(emptyList<SourceGroup>(), groupSources(emptyList(), setOf(1L)))
}
