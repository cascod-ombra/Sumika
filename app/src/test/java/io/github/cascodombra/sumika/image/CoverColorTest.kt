package io.github.cascodombra.sumika.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverColorTest {
    /** A cover of 1000 pixels: each colour with how many it fills. */
    private fun cover(vararg parts: Pair<Int, Int>) = parts.flatMap { (c, n) -> List(n) { c } }.toIntArray().also { assertEquals(1000, it.size) }
    private fun r(c: Int?) = c!! shr 16 and 0xFF
    private fun g(c: Int?) = c!! shr 8 and 0xFF
    private fun b(c: Int?) = c!! and 0xFF

    @Test fun `a small bright logo does not beat the cover`() {
        val c = pickCoverColor(cover(0x2A4A7A to 700, 0xFF2010 to 50, 0xF0F0F0 to 250))
        assertTrue("blue expected", b(c) > r(c))
    }

    @Test fun `black and white covers have no colour, not even with a small stamp`() {
        assertNull(pickCoverColor(cover(0x000000 to 500, 0xFFFFFF to 500)))
        assertNull(pickCoverColor(cover(0x101010 to 450, 0xEEEEEE to 520, 0xE02020 to 30)))
        assertNull(pickCoverColor(IntArray(0)))
    }

    @Test fun `skin does not decide when there is a real colour`() {
        val c = pickCoverColor(cover(0xF5CDB0 to 500, 0x2E8B57 to 200, 0xFFFFFF to 300))
        assertTrue("green expected", g(c) > r(c))
    }

    @Test fun `red is one colour across the end of the hue circle`() {
        // Half of the reds just below 360 degrees, half just above 0: together more than the blue.
        val c = pickCoverColor(cover(0xD02034 to 260, 0xD03020 to 260, 0x2040D0 to 400, 0x000000 to 80))
        assertTrue("red expected", r(c) > b(c))
    }

    @Test fun `the colour is one of the cover's, not a mix of far ones`() {
        val c = pickCoverColor(cover(0x20A040 to 550, 0xC03090 to 450))
        assertNotNull(c)
        assertTrue(kotlin.math.abs(r(c) - 0x20) < 4 && kotlin.math.abs(g(c) - 0xA0) < 4 && kotlin.math.abs(b(c) - 0x40) < 4)
    }
}
