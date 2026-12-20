package io.github.cascodombra.sumika.reader

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSettingsTest {
    @Test
    fun `resolveReaderOrientation uses series value when valid else global`() {
        assertEquals(ReaderOrientation.PORTRAIT, resolveReaderOrientation("PORTRAIT", ReaderOrientation.FREE))
        assertEquals(ReaderOrientation.LANDSCAPE, resolveReaderOrientation("LANDSCAPE", ReaderOrientation.PORTRAIT))
        assertEquals(ReaderOrientation.FREE, resolveReaderOrientation("FREE", ReaderOrientation.LANDSCAPE))
        assertEquals(ReaderOrientation.PORTRAIT, resolveReaderOrientation(null, ReaderOrientation.PORTRAIT))
        assertEquals(ReaderOrientation.LANDSCAPE, resolveReaderOrientation("UNKNOWN", ReaderOrientation.LANDSCAPE))
    }

    @Test
    fun `resolveReaderBackground uses series value when valid else global`() {
        assertEquals(ReaderBackground.BLACK, resolveReaderBackground("BLACK", ReaderBackground.WHITE))
        assertEquals(ReaderBackground.GREY, resolveReaderBackground("GREY", ReaderBackground.BLACK))
        assertEquals(ReaderBackground.WHITE, resolveReaderBackground("WHITE", ReaderBackground.GREY))
        assertEquals(ReaderBackground.AUTO, resolveReaderBackground("AUTO", ReaderBackground.BLACK))
        assertEquals(ReaderBackground.AUTO, resolveReaderBackground(null, ReaderBackground.AUTO))
        assertEquals(ReaderBackground.GREY, resolveReaderBackground("INVALID", ReaderBackground.GREY))
    }

    @Test
    fun `holdScrollSpeedDp is strictly increasing across slow normal fast`() {
        val slow = holdScrollSpeedDp(HoldScrollSpeed.SLOW)
        val normal = holdScrollSpeedDp(HoldScrollSpeed.NORMAL)
        val fast = holdScrollSpeedDp(HoldScrollSpeed.FAST)
        assertTrue(slow > 0)
        assertTrue(slow < normal)
        assertTrue(normal < fast)
    }

    @Test
    fun `holdScrollDirection maps upper third up lower third down middle none`() {
        assertEquals(-1, holdScrollDirection(0f, 900))
        assertEquals(-1, holdScrollDirection(299f, 900))
        assertEquals(0, holdScrollDirection(300f, 900))
        assertEquals(0, holdScrollDirection(450f, 900))
        assertEquals(0, holdScrollDirection(600f, 900))
        assertEquals(1, holdScrollDirection(601f, 900))
        assertEquals(1, holdScrollDirection(900f, 900))
        assertEquals(0, holdScrollDirection(100f, 0))
        assertEquals(0, holdScrollDirection(-1f, 900))
        assertEquals(0, holdScrollDirection(901f, 900))
    }

    @Test
    fun `ReaderSettings defaults and JSON round-trip keep new fields`() {
        val defaults = ReaderSettings()
        assertEquals(ReaderOrientation.FREE, defaults.orientation)
        assertTrue(defaults.holdToScroll)
        assertEquals(HoldScrollSpeed.NORMAL, defaults.holdScrollSpeed)

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val custom = ReaderSettings(
            background = ReaderBackground.AUTO,
            orientation = ReaderOrientation.LANDSCAPE,
            holdToScroll = false,
            holdScrollSpeed = HoldScrollSpeed.FAST,
        )
        val encoded = json.encodeToString(ReaderSettings.serializer(), custom)
        assertEquals(custom, json.decodeFromString(ReaderSettings.serializer(), encoded))
        assertEquals(defaults, json.decodeFromString(ReaderSettings.serializer(), "{}"))
    }
}
