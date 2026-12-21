package io.github.cascodombra.sumika.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MeteredQualityTest {
    private fun c(height: Int?, preferred: Boolean = false, adaptive: Boolean = false, bitrate: Int? = null) =
        StreamChoice(preferred = preferred, height = height, bitrate = bitrate, adaptive = adaptive)

    @Test
    fun noLimitKeepsPreferred() {
        val list = listOf(c(720), c(1080, preferred = true), c(480))
        assertEquals(1, selectInitialVideoIndex(list, null))
    }

    @Test
    fun preferredAboveLimitIsSwappedForBestWithin() {
        val list = listOf(c(1080, preferred = true), c(360), c(720), c(480))
        assertEquals(2, selectInitialVideoIndex(list, 720))
    }

    @Test
    fun preferredWithinLimitStays() {
        val list = listOf(c(1080), c(480, preferred = true), c(720))
        assertEquals(1, selectInitialVideoIndex(list, 720))
    }

    @Test
    fun adaptiveOrUnknownPreferredStays() {
        assertEquals(0, selectInitialVideoIndex(listOf(c(1080, preferred = true, adaptive = true), c(480)), 720))
        assertEquals(0, selectInitialVideoIndex(listOf(c(null, preferred = true), c(480)), 720))
    }

    @Test
    fun allAboveLimitFallsBackToAdaptiveThenLowest() {
        assertEquals(1, selectInitialVideoIndex(listOf(c(1080, preferred = true), c(null, adaptive = true), c(900)), 720))
        assertEquals(2, selectInitialVideoIndex(listOf(c(2160, preferred = true), c(1440), c(1080)), 720))
    }

    @Test
    fun tieWithinLimitPrefersHigherBitrateThenFirst() {
        val list = listOf(c(1080, preferred = true), c(720, bitrate = 1_000), c(720, bitrate = 3_000), c(720, bitrate = 3_000))
        assertEquals(2, selectInitialVideoIndex(list, 720))
    }

    @Test
    fun emptyListIsSafe() {
        assertEquals(0, selectInitialVideoIndex(emptyList<StreamChoice>(), 720))
    }

    @Test
    fun capParsing() {
        assertEquals(720, meteredHeightCap("720"))
        assertEquals(480, meteredHeightCap("480p"))
        assertNull(meteredHeightCap("best"))
        assertNull(meteredHeightCap(""))
        assertNull(meteredHeightCap("0"))
        assertNull(meteredHeightCap("-5"))
    }

    @Test
    fun widthForHeight() {
        assertEquals(1280, maxWidthForHeight(720))
        assertEquals(1920, maxWidthForHeight(1080))
        assertEquals(854, maxWidthForHeight(480))
        assertEquals(640, maxWidthForHeight(360))
    }
}
