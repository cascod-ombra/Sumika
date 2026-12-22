package io.github.cascodombra.sumika.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class TagsTest {
    private fun fit(widths: List<Int>, more: Int = 30, max: Int = 100) = tagsThatFit(widths, more, max, spacing = 5, lines = 2)

    @Test fun `few tags are all shown`() {
        assertEquals(0, fit(emptyList()))
        assertEquals(3, fit(listOf(40, 40, 40)))
        // Exactly two full lines: no room is kept for a "+N" nobody needs.
        assertEquals(4, fit(listOf(45, 50, 45, 50)))
    }

    @Test fun `many tags leave room for the chip`() {
        assertEquals(3, fit(List(40) { 45 }))
        assertEquals(4, fit(List(40) { 30 }.let { listOf(45, 50) + it }))
    }

    @Test fun `a tag wider than the screen still shows`() {
        assertEquals(1, fit(listOf(500, 500, 500)))
        assertEquals(1, fit(listOf(500)))
    }

    @Test fun `blanks and repeats are dropped`() {
        assertEquals(listOf("Action", "Drama"), cleanTags(listOf("Action", " ", "action ", "Drama", "ACTION")))
    }
}
