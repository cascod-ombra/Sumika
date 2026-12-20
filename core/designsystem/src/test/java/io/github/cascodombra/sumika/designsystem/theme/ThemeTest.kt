package io.github.cascodombra.sumika.designsystem.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ThemeTest {
    @Test
    fun `chiave sconosciuta o mancante da il tema predefinito`() {
        assertEquals(ThemeChoice.WHITE, ThemeChoice.fromKey(null))
        assertEquals(ThemeChoice.WHITE, ThemeChoice.fromKey(""))
        assertEquals(ThemeChoice.WHITE, ThemeChoice.fromKey("ghiaccio"))
        // Old choices that no longer exist ("adaptive", "emerald") fall back to the default.
        assertEquals(ThemeChoice.WHITE, ThemeChoice.fromKey("adaptive"))
        assertEquals(ThemeChoice.WHITE, ThemeChoice.fromKey("emerald"))
    }

    @Test
    fun `white accent turns to ink on the white theme`() {
        assertEquals(Color.White, paletteOf(ThemeChoice.WHITE, light = false).accent)
        assertEquals(Color(0xFF111114), paletteOf(ThemeChoice.WHITE, light = true).accent)
        assertEquals(Color.White, paletteOf(ThemeChoice.WHITE, light = true).onAccent)
    }

    @Test
    fun `ogni tema si ritrova dalla sua chiave`() {
        ThemeChoice.entries.forEach { assertEquals(it, ThemeChoice.fromKey(it.key)) }
    }

    @Test
    fun `le chiavi sono tutte diverse`() {
        assertEquals(ThemeChoice.entries.size, ThemeChoice.entries.map { it.key }.toSet().size)
    }

    @Test
    fun `copertina grigia o quasi non da nessun colore`() {
        assertEquals(null, tuneCoverColor(0x808080))
        assertEquals(null, tuneCoverColor(0xFFFFFF))
        assertEquals(null, tuneCoverColor(0x000000))
        assertEquals(null, tuneCoverColor(0x8A8580))
    }

    @Test
    fun `colore di copertina leggibile sul nero`() {
        // Un blu molto scuro diventa un blu chiaro abbastanza da leggersi.
        val c = tuneCoverColor(0x0A1A40)!!
        val lum = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
        assert(lum > 0.15f) { "troppo scuro: $lum" }
        assert(c.blue > c.red && c.blue > c.green) { "la tinta deve restare blu: $c" }
    }

    @Test
    fun `colore di copertina gia buono resta della stessa tinta`() {
        val c = tuneCoverColor(0xE53935)!!
        assert(c.red > c.green && c.red > c.blue)
    }

    @Test
    fun `il fondo resta nero pieno con qualsiasi tema`() {
        ThemeChoice.entries.forEach { assertEquals(Color.Black, paletteOf(it).background) }
    }

    @Test
    fun `le superfici prendono solo un filo del colore`() {
        val p = paletteFrom(Color.Red, Color.Black)
        // Con il 2,5 % di rosso la superficie scura resta quasi grigia: il rosso cresce di poco.
        assertNotEquals(Color(0xFF0D0D0D), p.darkSurface)
        assert(p.darkSurface.red - p.darkSurface.green < 0.05f)
    }

    @Test
    fun `testo nero sui colori chiari e bianco sugli scuri`() {
        assertEquals(Color.Black, onColorFor(Color.White))
        assertEquals(Color.Black, onColorFor(Color(0xFFF59E0B)))
        assertEquals(Color.White, onColorFor(Color.Black))
        assertEquals(Color.White, onColorFor(Color(0xFF3B1F8F)))
    }
}
