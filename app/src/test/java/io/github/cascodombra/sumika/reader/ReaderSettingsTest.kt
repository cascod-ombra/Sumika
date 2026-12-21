package io.github.cascodombra.sumika.reader

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        assertFalse(defaults.tapZones)
        assertEquals(PageLayout.SINGLE, defaults.pageLayout)
        assertTrue(defaults.firstPageAlone)
        assertFalse(defaults.swapDoublePages)

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val custom = ReaderSettings(
            background = ReaderBackground.AUTO,
            orientation = ReaderOrientation.LANDSCAPE,
            holdToScroll = false,
            holdScrollSpeed = HoldScrollSpeed.FAST,
            tapZones = true,
            pageLayout = PageLayout.AUTO,
            firstPageAlone = false,
            swapDoublePages = true,
        )
        val encoded = json.encodeToString(ReaderSettings.serializer(), custom)
        assertEquals(custom, json.decodeFromString(ReaderSettings.serializer(), encoded))
        assertEquals(defaults, json.decodeFromString(ReaderSettings.serializer(), "{}"))
        val legacy = json.decodeFromString(ReaderSettings.serializer(), """{"defaultMode":"RIGHT_TO_LEFT","dim":20}""")
        assertEquals(PageLayout.SINGLE, legacy.pageLayout)
        assertTrue(legacy.firstPageAlone)
        assertFalse(legacy.swapDoublePages)
        assertEquals(20, legacy.dim)
    }

    @Test
    fun `migrateTapZonesOffV3 handles fresh install`() {
        val result = migrateTapZonesOffV3(rawJson = null, alreadyMigrated = false)
        assertTrue(result.migrated)
        assertNull(result.updatedJson)
    }

    @Test
    fun `migrateTapZonesOffV3 disables tapZones for existing user and keeps other fields`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val raw = """{"dim":25,"tapZones":true,"defaultMode":"RIGHT_TO_LEFT","futureKey":"keep"}"""
        val result = migrateTapZonesOffV3(rawJson = raw, alreadyMigrated = false, json = json)
        assertTrue(result.migrated)
        val updated = result.updatedJson!!
        val decoded = json.decodeFromString(ReaderSettings.serializer(), updated)
        assertFalse(decoded.tapZones)
        assertEquals(25, decoded.dim)
        assertTrue(updated.contains("futureKey"))
    }

    @Test
    fun `migrateTapZonesOffV3 sets tapZones false when legacy JSON omitted it`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val raw = """{"dim":15}"""
        val result = migrateTapZonesOffV3(rawJson = raw, alreadyMigrated = false, json = json)
        assertTrue(result.migrated)
        val updated = result.updatedJson!!
        assertTrue(updated.contains("\"tapZones\":false"))
        val decoded = json.decodeFromString(ReaderSettings.serializer(), updated)
        assertFalse(decoded.tapZones)
        assertEquals(15, decoded.dim)
    }

    @Test
    fun `migrateTapZonesOffV3 skips when already migrated so re-enabling is preserved`() {
        val raw = """{"tapZones":true,"dim":10}"""
        val result = migrateTapZonesOffV3(rawJson = raw, alreadyMigrated = true)
        assertFalse(result.migrated)
        assertNull(result.updatedJson)
    }

    @Test
    fun `migrateTapZonesOffV3 avoids rewriting when already false`() {
        val raw = """{"tapZones":false,"dim":10}"""
        val result = migrateTapZonesOffV3(rawJson = raw, alreadyMigrated = false)
        assertTrue(result.migrated)
        assertNull(result.updatedJson)
    }

    @Test
    fun `migrateTapZonesOffV3 handles corrupt and non-object JSON safely`() {
        for (bad in listOf("", "   ", "{corrupt", "123", "[1,2,3]")) {
            val result = migrateTapZonesOffV3(rawJson = bad, alreadyMigrated = false)
            assertTrue(result.migrated)
            assertNull(result.updatedJson)
        }
    }
}
