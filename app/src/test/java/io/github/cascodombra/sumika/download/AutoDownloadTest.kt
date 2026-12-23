package io.github.cascodombra.sumika.download

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoDownloadTest {
    private fun fresh(id: Long, number: Float, order: Int, rank: Int = Int.MAX_VALUE) = AutoItem(id, number, order, rank, fresh = true)

    @Test fun `oldest first and no more than the limit`() {
        val items = (1..8).map { fresh(it.toLong(), it.toFloat(), order = 8 - it) }
        assertEquals(AutoPick(listOf(1L, 2, 3), emptyList()), pickAutomatic(items, 3))
        assertEquals((1L..8).toList(), pickAutomatic(items, 0).download)
    }

    @Test fun `the limit counts only what came by itself and still waits`() {
        val items = listOf(
            AutoItem(1, 1f, 9, handled = true, stored = true),                // waiting: takes a place
            AutoItem(2, 2f, 8, handled = true, stored = true, done = true),   // read
            AutoItem(3, 3f, 7, handled = true),                               // deleted by hand
            AutoItem(4, 4f, 6, stored = true),                                // downloaded by hand
            fresh(5, 5f, 5), fresh(6, 6f, 4), fresh(7, 7f, 3),
        )
        assertEquals(listOf(5L, 6), pickAutomatic(items, 3).download)
        // Over the limit already (it was lowered): nothing more, and nothing breaks.
        assertEquals(emptyList<Long>(), pickAutomatic(items, 1).download)
    }

    @Test fun `old, read, handled and stored ones are not downloaded`() {
        val items = listOf(
            AutoItem(1, 1f, 5), fresh(2, 2f, 4).copy(done = true), fresh(3, 3f, 3).copy(handled = true), fresh(4, 4f, 2).copy(stored = true),
        )
        // Read, or downloaded by hand: seen to for good, so that deleting them does not bring them back.
        assertEquals(AutoPick(emptyList(), listOf(2L, 4)), pickAutomatic(items, 0))
        assertEquals(AutoPick(emptyList(), emptyList()), pickAutomatic(items.map { it.copy(handled = true, stored = false) }, 0))
    }

    @Test fun `one chapter per number, from the preferred group`() {
        val items = listOf(fresh(1, 10f, 3, rank = 2), fresh(2, 10f, 2, rank = 0), fresh(3, 10f, 1), fresh(4, 11f, 0))
        assertEquals(listOf(2L, 4), pickAutomatic(items, 0).download)
        // At the next check the others are settled, not downloaded.
        val later = items.map { if (it.id == 2L || it.id == 4L) it.copy(handled = true, stored = true) else it }
        assertEquals(AutoPick(emptyList(), listOf(1L, 3)), pickAutomatic(later, 0))
    }

    @Test fun `chapters without a number are never taken for the same one`() {
        val items = listOf(fresh(1, -1f, 2), fresh(2, -1f, 1), AutoItem(3, -1f, 0, done = true))
        assertEquals(listOf(1L, 2), pickAutomatic(items, 0).download)
    }
}
