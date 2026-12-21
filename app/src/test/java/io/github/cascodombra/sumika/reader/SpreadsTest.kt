package io.github.cascodombra.sumika.reader

import io.github.cascodombra.sumika.data.ReaderMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpreadsTest {
    @Test
    fun `zero pages returns empty list`() {
        assertEquals(emptyList<Spread>(), buildSpreads(0, emptyList(), firstPageAlone = true))
        assertEquals(emptyList<Spread>(), buildSpreads(0, emptyList(), firstPageAlone = false))
        assertEquals(emptyList<Spread>(), buildSpreads(-3, emptyList(), firstPageAlone = true))
        assertEquals(emptyList<Spread>(), singleSpreads(0))
    }

    @Test
    fun `single page chapter always produces one single spread`() {
        val expected = listOf(Spread(listOf(0)))
        assertEquals(expected, buildSpreads(1, listOf(false), firstPageAlone = true))
        assertEquals(expected, buildSpreads(1, listOf(false), firstPageAlone = false))
        assertEquals(expected, buildSpreads(1, listOf(true), firstPageAlone = true))
        assertEquals(expected, buildSpreads(1, listOf(true), firstPageAlone = false))
        assertEquals(expected, buildSpreads(1, listOf(null), firstPageAlone = true))
    }

    @Test
    fun `even page count with first page alone on and off`() {
        val wide = List(6) { false }
        assertEquals(
            listOf(listOf(0), listOf(1, 2), listOf(3, 4), listOf(5)),
            buildSpreads(6, wide, firstPageAlone = true).map { it.pages },
        )
        assertEquals(
            listOf(listOf(0, 1), listOf(2, 3), listOf(4, 5)),
            buildSpreads(6, wide, firstPageAlone = false).map { it.pages },
        )
    }

    @Test
    fun `odd page count with first page alone on and off`() {
        val wide = List(5) { false }
        assertEquals(
            listOf(listOf(0), listOf(1, 2), listOf(3, 4)),
            buildSpreads(5, wide, firstPageAlone = true).map { it.pages },
        )
        assertEquals(
            listOf(listOf(0, 1), listOf(2, 3), listOf(4)),
            buildSpreads(5, wide, firstPageAlone = false).map { it.pages },
        )
    }

    @Test
    fun `wide page in the middle stands alone and following pages re-pair`() {
        val wide = listOf(false, false, true, false, false, false)
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2), listOf(3, 4), listOf(5)),
            buildSpreads(6, wide, firstPageAlone = true).map { it.pages },
        )
        assertEquals(
            listOf(listOf(0, 1), listOf(2), listOf(3, 4), listOf(5)),
            buildSpreads(6, wide, firstPageAlone = false).map { it.pages },
        )
    }

    @Test
    fun `multiple and consecutive wide pages all stand alone`() {
        val wide = listOf(false, true, true, false, false, true, false)
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2), listOf(3, 4), listOf(5), listOf(6)),
            buildSpreads(7, wide, firstPageAlone = false).map { it.pages },
        )
    }

    @Test
    fun `wide first page stands alone even when firstPageAlone is off`() {
        val wide = listOf(true, false, false, false, false)
        val expected = listOf(listOf(0), listOf(1, 2), listOf(3, 4))
        assertEquals(expected, buildSpreads(5, wide, firstPageAlone = true).map { it.pages })
        assertEquals(expected, buildSpreads(5, wide, firstPageAlone = false).map { it.pages })
    }

    @Test
    fun `unknown sizes count as portrait and shorter lists default to unknown`() {
        assertEquals(
            listOf(listOf(0), listOf(1, 2), listOf(3, 4)),
            buildSpreads(5, List(5) { null }, firstPageAlone = true).map { it.pages },
        )
        assertEquals(
            listOf(listOf(0, 1), listOf(2, 3), listOf(4)),
            buildSpreads(5, emptyList(), firstPageAlone = false).map { it.pages },
        )
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2, 3)),
            buildSpreads(4, listOf(null, true, null, null), firstPageAlone = false).map { it.pages },
        )
    }

    @Test
    fun `findSpreadIndex locates every page and clamps out-of-range values`() {
        val spreads = buildSpreads(6, listOf(false, false, true, false, false, false), firstPageAlone = true)
        // [0], [1], [2], [3, 4], [5]
        assertEquals(0, findSpreadIndex(spreads, -5))
        assertEquals(0, findSpreadIndex(spreads, 0))
        assertEquals(1, findSpreadIndex(spreads, 1))
        assertEquals(2, findSpreadIndex(spreads, 2))
        assertEquals(3, findSpreadIndex(spreads, 3))
        assertEquals(3, findSpreadIndex(spreads, 4))
        assertEquals(4, findSpreadIndex(spreads, 5))
        assertEquals(4, findSpreadIndex(spreads, 99))
        assertEquals(0, findSpreadIndex(emptyList(), 3))
    }

    @Test
    fun `findSpreadIndex keeps visible page after wide page triggers re-pairing`() {
        val before = buildSpreads(8, List(8) { null }, firstPageAlone = true)
        // [0], [1, 2], [3, 4], [5, 6], [7]
        assertEquals(2, findSpreadIndex(before, 3))
        val afterEarlierWide = buildSpreads(8, listOf(false, false, true, false, false, false, false, false), firstPageAlone = true)
        // [0], [1], [2], [3, 4], [5, 6], [7]
        assertEquals(listOf(3, 4), afterEarlierWide[findSpreadIndex(afterEarlierWide, 3)].pages)
        val afterSelfWide = buildSpreads(8, listOf(false, false, false, true, false, false, false, false), firstPageAlone = true)
        // [0], [1, 2], [3], [4, 5], [6, 7]
        assertEquals(listOf(3), afterSelfWide[findSpreadIndex(afterSelfWide, 3)].pages)
    }

    @Test
    fun `visualSpreadOrder respects RTL and swap`() {
        val pair = Spread(listOf(2, 3))
        assertEquals(listOf(2, 3), visualSpreadOrder(pair, rtl = false, swap = false))
        assertEquals(listOf(3, 2), visualSpreadOrder(pair, rtl = false, swap = true))
        assertEquals(listOf(3, 2), visualSpreadOrder(pair, rtl = true, swap = false))
        assertEquals(listOf(2, 3), visualSpreadOrder(pair, rtl = true, swap = true))

        val single = Spread(listOf(2))
        assertEquals(listOf(2), visualSpreadOrder(single, rtl = true, swap = false))
        assertEquals(listOf(2), visualSpreadOrder(single, rtl = true, swap = true))
    }

    @Test
    fun `isDoublePageActive only enables for LTR and RTL paged modes`() {
        assertFalse(isDoublePageActive(ReaderMode.LEFT_TO_RIGHT, PageLayout.SINGLE, 2000, 1000))
        assertTrue(isDoublePageActive(ReaderMode.LEFT_TO_RIGHT, PageLayout.DOUBLE, 1000, 2000))
        assertTrue(isDoublePageActive(ReaderMode.RIGHT_TO_LEFT, PageLayout.DOUBLE, 1000, 2000))
        assertFalse(isDoublePageActive(ReaderMode.VERTICAL, PageLayout.DOUBLE, 2000, 1000))
        assertFalse(isDoublePageActive(ReaderMode.LONG_STRIP, PageLayout.DOUBLE, 2000, 1000))

        assertTrue(isDoublePageActive(ReaderMode.LEFT_TO_RIGHT, PageLayout.AUTO, 2000, 1000))
        assertFalse(isDoublePageActive(ReaderMode.LEFT_TO_RIGHT, PageLayout.AUTO, 1000, 2000))
        assertFalse(isDoublePageActive(ReaderMode.LEFT_TO_RIGHT, PageLayout.AUTO, 1000, 1000))
        assertFalse(isDoublePageActive(ReaderMode.LEFT_TO_RIGHT, PageLayout.AUTO, 0, 0))
    }

    @Test
    fun `formatSpreadIndicator and formatSpreadShort display 1-based page ranges`() {
        val single = Spread(listOf(0))
        val pair = Spread(listOf(2, 3))
        assertEquals("1 / 20", formatSpreadIndicator(single, 20))
        assertEquals("3-4 / 20", formatSpreadIndicator(pair, 20))
        assertEquals("1", formatSpreadShort(single))
        assertEquals("3-4", formatSpreadShort(pair))
    }
}
