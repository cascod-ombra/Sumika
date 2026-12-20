package io.github.cascodombra.sumika.anime.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QualitySelectorTest {
    private val labels = listOf("1080p", "720p - Vidstream", "HD", "480")

    @Test
    fun parsesHeightFromCommonLabels() {
        assertEquals(1080, QualitySelector.parseHeight("1080p"))
        assertEquals(720, QualitySelector.parseHeight("720p - Vidstream"))
        assertNull(QualitySelector.parseHeight("HD"))
        assertEquals(480, QualitySelector.parseHeight("480"))
        assertEquals(1080, QualitySelector.parseHeight("1920x1080"))
        assertEquals(720, QualitySelector.parseHeight("Vidstream 720p60"))
        assertNull(QualitySelector.parseHeight("Server 2 (x264 10bit)"))
        assertEquals(1440, QualitySelector.parseHeight("Unknown", explicitResolution = 1440))
    }

    @Test
    fun picksExactOrClosestBelowAndLowestAbove() {
        assertEquals("1080p", QualitySelector.selectLabel(labels, "best"))
        assertEquals("1080p", QualitySelector.selectLabel(labels, "1080"))
        assertEquals("720p - Vidstream", QualitySelector.selectLabel(labels, "720"))
        assertEquals("480", QualitySelector.selectLabel(labels, "480"))
        // Nothing at or below 360: falls back to lowest available above (480).
        assertEquals("480", QualitySelector.selectLabel(labels, "360"))
    }

    @Test
    fun picksFirstWhenAllHeightsAreUnknown() {
        val unknownOnly = listOf("HD - Primary", "SD - Backup")
        assertEquals("HD - Primary", QualitySelector.selectLabel(unknownOnly, "720"))
        assertEquals("HD - Primary", QualitySelector.selectLabel(unknownOnly, "best"))
    }

    @Test
    fun breaksHeightTiesByBitrateThenOrder() {
        val variants = listOf(
            QualityCandidate("720-low", height = 720, bitrate = 1_500_000),
            QualityCandidate("720-high", height = 720, bitrate = 3_000_000),
            QualityCandidate("1080-high", height = 1080, bitrate = 6_000_000),
        )
        assertEquals("720-high", QualitySelector.select(variants, "720"))
        assertEquals("1080-high", QualitySelector.select(variants, "best"))

        val sameHeightNoBitrate = listOf(
            QualityCandidate("720-first", height = 720),
            QualityCandidate("720-second", height = 720),
        )
        assertEquals("720-first", QualitySelector.select(sameHeightNoBitrate, "720"))
    }
}
