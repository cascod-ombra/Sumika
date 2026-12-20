package io.github.cascodombra.sumika.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class WrappedTest {
    private fun day(m: Int, d: Int) = LocalDate.of(2026, m, d).toEpochDay().toInt()
    private fun row(item: Long, series: Long, day: Int, hour: Int, min: Long, title: String = "S$series", genres: String? = null, kind: Int = 0, source: Long = 1) =
        ActivityRow(kind, item, series, day, hour, min * 60_000, title, genres, null, source)

    @Test
    fun totalsRankingAndStreak() {
        val rows = listOf(
            row(1, 10, day(3, 1), 23, 30, "Alpha", "Action\nDrama"),
            row(2, 10, day(3, 2), 23, 20, "Alpha", "Action\nDrama"),
            row(3, 20, day(3, 3), 1, 15, "Beta", "Drama", source = 2),
            row(4, 20, day(3, 10), 14, 5, "Beta", "Drama", source = 2),
            row(9, 30, day(3, 1), 10, 99, "Other kind", kind = 1),
            row(8, 40, LocalDate.of(2025, 12, 31).toEpochDay().toInt(), 10, 99, "Last year"),
        )
        val w = computeWrapped(rows, 2026, 0)!!
        assertEquals(70 * 60_000L, w.totalMillis)
        assertEquals(4, w.items)
        assertEquals(2, w.series)
        assertEquals(2, w.sources)
        assertEquals(listOf("Alpha", "Beta"), w.top.map { it.title })
        assertEquals("Drama" to 70 * 60_000L, w.genres.first())
        assertEquals(23, w.peakHour)
        assertEquals(Rhythm.NIGHT_OWL, w.rhythm)
        assertEquals(3, w.longestStreak)
        assertEquals(4, w.activeDays)
        assertEquals(LocalDate.of(2026, 3, 1), w.busiestDay)
        assertEquals(70 * 60_000L, w.months[2])
    }

    @Test
    fun tooLittleIsNull() {
        assertNull(computeWrapped(emptyList(), 2026, 0))
        assertNull(computeWrapped(listOf(ActivityRow(0, 1, 1, day(1, 1), 9, 30_000, "x", null, null, 1)), 2026, 0))
    }

    @Test
    fun missingSeriesAndGenresDoNotBreak() {
        val w = computeWrapped(listOf(ActivityRow(0, 1, 1, day(6, 6), 8, 120_000, null, null, null, null)), 2026, 0)!!
        assertEquals("?", w.top.single().title)
        assertEquals(0, w.sources)
        assertEquals(emptyList<Pair<String, Long>>(), w.genres)
        assertEquals(Rhythm.EARLY_BIRD, w.rhythm)
    }
}
