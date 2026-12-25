package io.github.cascodombra.sumika.download

import io.github.cascodombra.sumika.data.ChapterEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadAheadTest {
    private fun ch(id: Long, number: Float, group: String? = null, read: Boolean = false) =
        ChapterEntity(id = id, mangaId = 1, url = "/$id", name = "Chapter $number", number = number, scanlator = group, read = read)

    private fun ahead(list: List<ChapterEntity>, current: Long, count: Int, skip: Boolean = false, ranks: Map<String, Int> = emptyMap()) =
        chaptersAhead(list, current, ranks, skip, count).map { it.id }

    // Newest first, as sources list them.
    private val ten = (10 downTo 1).map { ch(it.toLong(), it.toFloat()) }

    @Test fun `the next ones in reading order, not the current one or those before`() {
        assertEquals(listOf(5L, 6, 7), ahead(ten, 4, 3))
        assertEquals(listOf(2L), ahead(ten, 1, 1))
    }

    @Test fun `near and at the end there are fewer or none`() {
        assertEquals(listOf(9L, 10), ahead(ten, 8, 5))
        assertEquals(emptyList<Long>(), ahead(ten, 10, 5))
    }

    @Test fun `off, unknown or empty gives nothing`() {
        assertEquals(emptyList<Long>(), ahead(ten, 4, 0))
        assertEquals(emptyList<Long>(), ahead(ten, 99, 3))
        assertEquals(emptyList<Long>(), ahead(emptyList(), 1, 3))
    }

    @Test fun `read ones are left out and do not take a place`() {
        val list = ten.map { if (it.id in setOf(5L, 7L)) it.copy(read = true) else it }
        assertEquals(listOf(6L, 8, 9), ahead(list, 4, 3))
        assertEquals(emptyList<Long>(), ahead(ten.map { it.copy(read = true) }, 4, 3))
    }

    @Test fun `duplicates follow what the reader opens`() {
        val list = listOf(ch(31, 3f, "B"), ch(30, 3f, "A"), ch(21, 2f, "B"), ch(20, 2f, "A"), ch(11, 1f, "B"), ch(10, 1f, "A"))
        val ranks = mapOf("A" to 0, "B" to 1)
        assertEquals(listOf(20L, 30), ahead(list, 10, 3, skip = true, ranks = ranks))
        // Reading the copy that is hidden in the list: still the next numbers, once each.
        assertEquals(listOf(20L, 30), ahead(list, 11, 3, skip = true, ranks = ranks))
        assertEquals(listOf(11L, 20, 21), ahead(list, 10, 3))
    }

    @Test fun `episodes work the same way`() {
        val list = listOf(5, 4, 3, 2, 1)
        assertEquals(listOf(3, 5), upNext(list, list.indexOf(2) - 1, 2) { it == 4 })
        // The last one, and one that is no longer listed.
        assertEquals(emptyList<Int>(), upNext(list, list.indexOf(5) - 1, 2) { false })
        assertEquals(emptyList<Int>(), upNext(list, list.indexOf(9) - 1, 2) { false })
    }
}
