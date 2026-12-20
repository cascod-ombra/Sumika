package io.github.cascodombra.sumika.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationTest {
    @Test
    fun readUpToHighestNumberEvenWithGaps() {
        val old = listOf(Progress(1f, true), Progress(3f, true), Progress(4f, false, position = 7, millis = 60_000, lastAt = 5))
        val r = transferProgress(old, listOf(1f, 2f, 3f, 4f, 5f))
        assertTrue(r[0]!!.done)
        assertTrue("chapter 2 missing on the old site still counts as read", r[1]!!.done)
        assertTrue(r[2]!!.done)
        assertEquals(false, r[3]!!.done)
        assertEquals(7L, r[3]!!.position)
        assertEquals(60_000L, r[3]!!.millis)
        assertNull(r[4])
    }

    @Test
    fun decimalsAndDuplicatesAndUnknownNumbers() {
        val old = listOf(Progress(10.5f, true, millis = 1_000), Progress(10.5f, false, millis = 2_000), Progress(-1f, true))
        val r = transferProgress(old, listOf(10f, 10.5f, -1f, 11f))
        assertTrue(r[0]!!.done)
        assertEquals(3_000L, r[1]!!.millis)
        assertNull("no number, no guess", r[2])
        assertNull(r[3])
    }

    @Test
    fun nothingReadNothingChanges() {
        assertTrue(transferProgress(emptyList(), listOf(1f, 2f)).all { it == null })
        assertTrue(transferProgress(listOf(Progress(-1f, true)), listOf(1f)).all { it == null })
    }
}
