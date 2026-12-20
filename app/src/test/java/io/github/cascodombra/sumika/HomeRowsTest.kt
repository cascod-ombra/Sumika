package io.github.cascodombra.sumika

import io.github.cascodombra.sumika.ui.home.dailyPick
import io.github.cascodombra.sumika.ui.home.unfinished
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRowsTest {
    private data class R(val name: String, val lastAt: Long, val left: Int, val total: Int)
    private val day = 86_400_000L
    private val now = 100 * day

    @Test fun `unfinished keeps started series left for two weeks or more`() {
        val rows = listOf(
            R("old-started", now - 20 * day, 5, 10),
            R("recent", now - 2 * day, 5, 10),
            R("never-read", 0, 10, 10),
            R("finished", now - 30 * day, 0, 10),
            R("not-started-but-opened", now - 30 * day, 10, 10),
            R("older", now - 40 * day, 1, 3),
        )
        val out = unfinished(rows, now, lastAt = { it.lastAt }, left = { it.left }, total = { it.total }).map { it.name }
        assertEquals(listOf("old-started", "older"), out)
    }

    @Test fun `daily pick is stable within a day and empty for small libraries`() {
        val rows = (1..30).toList()
        assertEquals(dailyPick(rows, 5), dailyPick(rows, 5))
        assertEquals(12, dailyPick(rows, 5).size)
        assertTrue(dailyPick((1..5).toList(), 5).isEmpty())
        assertEquals(12, dailyPick(rows, 5).toSet().size)
    }
}
