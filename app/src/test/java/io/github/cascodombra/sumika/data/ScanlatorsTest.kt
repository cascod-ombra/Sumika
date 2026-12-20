package io.github.cascodombra.sumika.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScanlatorsTest {
    private fun ch(
        id: Long,
        number: Float,
        scanlator: String? = "Group A",
        sourceOrder: Int = 0,
    ) = ChapterEntity(
        id = id,
        mangaId = 1L,
        url = "/ch/$id",
        name = "Chapter $id",
        number = number,
        scanlator = scanlator,
        sourceOrder = sourceOrder,
    )

    @Test
    fun `flag off returns unchanged list`() {
        val chapters = listOf(
            ch(1, 10f, "Group B", sourceOrder = 0),
            ch(2, 10f, "Group A", sourceOrder = 1),
            ch(3, 10f, "Group C", sourceOrder = 2),
        )
        val result = dedupeChapters(chapters, mapOf("Group A" to 0), skipDuplicates = false)
        assertEquals(listOf(1L, 2L, 3L), result.map { it.id })
    }

    @Test
    fun `ranked group beats unranked regardless of source order`() {
        val chapters = listOf(
            ch(1, 10f, "Unranked", sourceOrder = 0),
            ch(2, 10f, "Preferred", sourceOrder = 1),
            ch(3, 10f, "Second", sourceOrder = 2),
        )
        val ranks = mapOf("Preferred" to 0, "Second" to 1)
        val result = dedupeChapters(chapters, ranks, skipDuplicates = true)
        assertEquals(listOf(2L), result.map { it.id })
    }

    @Test
    fun `ranked group with max int rank still beats unranked`() {
        val chapters = listOf(
            ch(1, 5f, "Unranked", sourceOrder = 0),
            ch(2, 5f, "Ranked", sourceOrder = 1),
        )
        val result = dedupeChapters(chapters, mapOf("Ranked" to Int.MAX_VALUE), skipDuplicates = true)
        assertEquals(listOf(2L), result.map { it.id })
    }

    @Test
    fun `blank and null scanlators match unknown group rank`() {
        val chapters = listOf(
            ch(1, 10f, "Named", sourceOrder = 0),
            ch(2, 10f, null, sourceOrder = 1),
            ch(3, 10f, "   ", sourceOrder = 2),
        )
        val result = dedupeChapters(chapters, mapOf("" to 0, "Named" to 1), skipDuplicates = true)
        assertEquals(listOf(2L), result.map { it.id })
    }

    @Test
    fun `ties between ranked groups keep earliest source order`() {
        val chapters = listOf(
            ch(1, 10f, "Group B", sourceOrder = 2),
            ch(2, 10f, "Group A", sourceOrder = 1),
        )
        val result = dedupeChapters(chapters, mapOf("Group A" to 0, "Group B" to 0), skipDuplicates = true)
        assertEquals(listOf(2L), result.map { it.id })
    }

    @Test
    fun `ties between unranked groups keep earliest source order`() {
        val chapters = listOf(
            ch(1, 10f, "Group X", sourceOrder = 0),
            ch(2, 10f, "Group Y", sourceOrder = 1),
        )
        val result = dedupeChapters(chapters, mapOf("Other" to 0), skipDuplicates = true)
        assertEquals(listOf(1L), result.map { it.id })
    }

    @Test
    fun `ties with equal source order keep first in list`() {
        val chapters = listOf(
            ch(1, 10f, "Group X", sourceOrder = 0),
            ch(2, 10f, "Group Y", sourceOrder = 0),
        )
        val result = dedupeChapters(chapters, emptyMap(), skipDuplicates = true)
        assertEquals(listOf(1L), result.map { it.id })
    }

    @Test
    fun `unknown chapter number minus one is never deduplicated`() {
        val chapters = listOf(
            ch(1, -1f, "Group A", sourceOrder = 0),
            ch(2, -1f, "Group B", sourceOrder = 1),
            ch(3, -1f, "Group A", sourceOrder = 2),
            ch(4, 1f, "Group B", sourceOrder = 3),
            ch(5, 1f, "Group A", sourceOrder = 4),
        )
        val result = dedupeChapters(chapters, mapOf("Group A" to 0, "Group B" to 1), skipDuplicates = true)
        assertEquals(listOf(1L, 2L, 3L, 5L), result.map { it.id })
    }

    @Test
    fun `decimal chapter numbers are distinct from integers and deduped independently`() {
        val chapters = listOf(
            ch(1, 11f, "Group A", sourceOrder = 0),
            ch(2, 10.5f, "Group B", sourceOrder = 1),
            ch(3, 10.5f, "Group A", sourceOrder = 2),
            ch(4, 10f, "Group B", sourceOrder = 3),
            ch(5, 10f, "Group A", sourceOrder = 4),
        )
        val result = dedupeChapters(chapters, mapOf("Group A" to 0, "Group B" to 1), skipDuplicates = true)
        assertEquals(listOf(1L, 3L, 5L), result.map { it.id })
    }

    @Test
    fun `all same group keeps earliest source order per number`() {
        val chapters = listOf(
            ch(1, 2f, "Same", sourceOrder = 0),
            ch(2, 2f, "Same", sourceOrder = 1),
            ch(3, 1f, "Same", sourceOrder = 2),
            ch(4, 1f, "Same", sourceOrder = 3),
        )
        val result = dedupeChapters(chapters, mapOf("Same" to 0), skipDuplicates = true)
        assertEquals(listOf(1L, 3L), result.map { it.id })
    }

    @Test
    fun `negative zero and positive zero are treated as the same chapter`() {
        val chapters = listOf(
            ch(1, -0.0f, "Group B", sourceOrder = 0),
            ch(2, 0.0f, "Group A", sourceOrder = 1),
        )
        val result = dedupeChapters(chapters, mapOf("Group A" to 0, "Group B" to 1), skipDuplicates = true)
        assertEquals(listOf(2L), result.map { it.id })
    }

    @Test
    fun `trimmed scanlator keys match padded names and keep lowest rank`() {
        val chapters = listOf(
            ch(1, 10f, "Group B", sourceOrder = 0),
            ch(2, 10f, " Group A ", sourceOrder = 1),
        )
        val ranks = mapOf("Group A" to 5, "Group A " to 0, "Group B" to 1)
        val result = dedupeChapters(chapters, ranks, skipDuplicates = true)
        assertEquals(listOf(2L), result.map { it.id })
    }

    @Test
    fun `availableScanlators orders ranked first then unranked alphabetically with blank last`() {
        val chapters = listOf(
            ch(1, 1f, null),
            ch(2, 2f, "Zeta"),
            ch(3, 3f, "Beta"),
            ch(4, 4f, "alpha"),
            ch(5, 5f, "RankedTwo"),
            ch(6, 6f, "RankedOne"),
            ch(7, 7f, "   "),
        )
        val priorities = listOf(
            ScanlatorPriority(1L, "Missing", 0),
            ScanlatorPriority(1L, "RankedOne", 1),
            ScanlatorPriority(1L, "RankedTwo", 2),
        )
        assertEquals(
            listOf("RankedOne", "RankedTwo", "alpha", "Beta", "Zeta", ""),
            availableScanlators(chapters, priorities),
        )
    }

    @Test
    fun `chapterNeighbours follows filtered list and skips hidden duplicates`() {
        val raw = listOf(
            ch(1, 12f, "Group A", sourceOrder = 0),
            ch(2, 11f, "Group B", sourceOrder = 1),
            ch(3, 11f, "Group A", sourceOrder = 2),
            ch(4, 10f, "Group A", sourceOrder = 3),
        )
        val ranks = mapOf("Group A" to 0, "Group B" to 1)

        // Flag off: chapter 4's next is chapter 3; chapter 3's next is chapter 2.
        val (offNext, offPrev) = chapterNeighbours(raw, 3L, ranks, skipDuplicates = false)
        assertEquals(2L, offNext?.id)
        assertEquals(4L, offPrev?.id)

        // Flag on: visible list is [1 (12 A), 3 (11 A), 4 (10 A)].
        val (onNext, onPrev) = chapterNeighbours(raw, 3L, ranks, skipDuplicates = true)
        assertEquals(1L, onNext?.id)
        assertEquals(4L, onPrev?.id)

        // Opening hidden duplicate 2 (11 B) skips 3 (11 A) for previous and goes to 1 (12 A) for next.
        val (hiddenNext, hiddenPrev) = chapterNeighbours(raw, 2L, ranks, skipDuplicates = true)
        assertEquals(1L, hiddenNext?.id)
        assertEquals(4L, hiddenPrev?.id)

        assertNull(chapterNeighbours(raw, 999L, ranks, skipDuplicates = true).first)
    }
}
