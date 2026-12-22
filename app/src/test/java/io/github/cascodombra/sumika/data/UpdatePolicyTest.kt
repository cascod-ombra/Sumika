package io.github.cascodombra.sumika.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 20_000 * day + 5 * hour

    @Test fun activeSeriesAreAlwaysChecked() {
        assertTrue(dueForCheck(now - hour, now - 10 * day, now))
        assertTrue("no dates at all", dueForCheck(now - hour, 0, now))
    }

    @Test fun quietSeriesWaitLonger() {
        assertFalse(dueForCheck(now - 2 * day, now - 60 * day, now))
        assertTrue("a daily check comes a little early", dueForCheck(now - 3 * day + hour, now - 60 * day, now))
        assertFalse(dueForCheck(now - 5 * day, now - 400 * day, now))
        assertTrue(dueForCheck(now - 7 * day, now - 400 * day, now))
        assertTrue("clock moved back", dueForCheck(now + day, now - 400 * day, now))
    }

    @Test fun newestPrefersRealReleasesOverTheFirstFetch() {
        assertEquals(5L, NewestRelease(1, released = 5, found = 0, fetched = 100).at)
        assertEquals("a site without dates", 100L, NewestRelease(1, 0, 0, 100).at)
        assertEquals("found later, without a date", 90L, NewestRelease(1, 5, 90, 90).at)
    }

    @Test fun detailsAreAskedForOnceAWeekWhateverTheInterval() {
        for (every in listOf(6 * hour, 12 * hour, day, 2 * day, 3 * day)) for (id in 0L..6L) {
            var last = now
            var asked = 0
            var t = now
            while (t < now + 70 * day) {
                t += every
                if (detailsDue(id, last, t)) asked++
                last = t
            }
            assertTrue("every ${every / hour}h, series $id: $asked", asked in 9..11)
        }
        assertTrue(detailsDue(3, 0, now))
        assertTrue(detailsDue(3, now - 7 * day, now))
    }

    @Test fun aDeadSiteIsLeftAloneAfterThreeFailuresInARow() {
        val trouble = SourceTrouble(enabled = true)
        repeat(2) { trouble.failed(1) }
        trouble.worked(1)
        repeat(2) { trouble.failed(1) }
        assertFalse(trouble.givenUp(1))
        trouble.failed(1)
        assertTrue(trouble.givenUp(1))
        assertFalse("other sites go on", trouble.givenUp(2))
        val byHand = SourceTrouble(enabled = false)
        repeat(9) { byHand.failed(1) }
        assertFalse("asked by hand: everything is tried", byHand.givenUp(1))
    }

    private data class S(val id: Long, val last: Long)
    private fun plan(series: List<S>, quiet: Boolean = true, interrupted: Long? = null, newest: Map<Long, NewestRelease> = emptyMap()) =
        backgroundPlan(series, { it.id }, { it.last }, newest, quiet, interrupted, now)

    @Test fun anInterruptedCheckGoesOnWithTheRest() {
        val started = now - hour
        val plan = plan(listOf(S(1, started + 5), S(2, started - 2 * day), S(3, started - 3 * day)), interrupted = started)
        assertEquals(listOf(3L, 2L), plan.series.map { it.id })
        assertEquals("still the same check", started, plan.startedAt)
    }

    @Test fun quietSeriesAreSkippedOnlyIfWanted() {
        val newest = mapOf(1L to NewestRelease(1, now - 400 * day, 0, now - 400 * day), 2L to NewestRelease(2, now - day, 0, now))
        val series = listOf(S(1, now - day), S(2, now - day))
        assertEquals(listOf(2L), plan(series, newest = newest).series.map { it.id })
        assertEquals(2, plan(series, quiet = false, newest = newest).series.size)
    }
}
