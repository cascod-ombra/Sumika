package io.github.cascodombra.sumika

import io.github.cascodombra.sumika.data.ActivityRow
import io.github.cascodombra.sumika.data.computeStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class StatsTest {
    private val today = LocalDate.of(2026, 12, 20) // a Sunday
    private val t = today.toEpochDay().toInt()

    private fun row(day: Int, ms: Long, series: Long = 1, item: Long = day.toLong(), hour: Int = 21, kind: Int = 0, genres: String? = "Action") =
        ActivityRow(kind, item, series, day, hour, ms, "S$series", genres, null, 7L)

    @Test fun `nothing read gives null`() {
        assertNull(computeStats(emptyList(), 0, today))
        assertNull(computeStats(listOf(row(t, 60_000, kind = 1)), 0, today))
    }

    @Test fun `streaks, windows and averages`() {
        val rows = listOf(
            row(t - 1, 60_000), row(t - 2, 60_000), row(t - 3, 60_000), // current streak 3 (today still empty)
            row(t - 10, 120_000), row(t - 11, 120_000), row(t - 12, 120_000), row(t - 13, 120_000), // best 4
            row(t - 40, 900_000, series = 2, genres = "Drama, Action"),
        )
        val s = computeStats(rows, 0, today)!!
        assertEquals(3, s.currentStreak)
        assertEquals(4, s.longestStreak)
        assertEquals(180_000L, s.last7Millis)
        assertEquals(660_000L, s.last30Millis)
        assertEquals(8, s.activeDays)
        assertEquals(1_560_000L / 8, s.perActiveDayMillis)
        assertEquals(30, s.days.size)
        assertEquals(60_000L, s.days[28])
        assertEquals(0L, s.days[29])
        assertEquals(12, s.months.size)
        assertEquals(YearMonth.of(2026, 12), s.months.last().first)
        assertEquals(2L, s.top.first().id) // 15 minutes beats 11
        assertEquals("Action", s.genres.first().first)
        assertEquals(LocalDate.ofEpochDay((t - 40).toLong()), s.firstDay)
    }

    @Test fun `a streak through today counts today`() {
        val s = computeStats(listOf(row(t, 1), row(t - 1, 1)), 0, today)!!
        assertEquals(2, s.currentStreak)
        assertEquals(1L, s.weekdays[6]) // Sunday
    }

    @Test fun `old activity breaks the current streak`() {
        assertEquals(0, computeStats(listOf(row(t - 2, 1)), 0, today)!!.currentStreak)
    }
}
