package io.github.cascodombra.sumika.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibrarySearchTest {
    @Test fun nothingReadHasNoLine() = assertNull(seriesProgress(12, 12))
    @Test fun noChaptersHasNoLine() = assertNull(seriesProgress(0, 0))
    @Test fun moreLeftThanThereAreHasNoLine() = assertNull(seriesProgress(3, 5))
    @Test fun partlyRead() = assertEquals(0.25f, seriesProgress(12, 9)!!, 0.001f)
    @Test fun allReadIsFull() = assertEquals(1f, seriesProgress(12, 0)!!, 0f)

    @Test
    fun countsFollowOnlyTheSeriesGiven() {
        // Series 9 is hidden: its links are there, the series is not.
        val counts = categoryCounts(listOf(1L, 2L, 3L), mapOf(1L to setOf(5L), 2L to setOf(5L, 6L), 9L to setOf(5L)))
        assertEquals(mapOf<Long?, Int>(null to 3, 5L to 2, 6L to 1), counts)
    }

    @Test fun emptyLibrary() = assertEquals(mapOf<Long?, Int>(null to 0), categoryCounts(emptyList(), emptyMap()))
}
