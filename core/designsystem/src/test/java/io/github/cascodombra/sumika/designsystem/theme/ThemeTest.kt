package io.github.cascodombra.sumika.designsystem.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ThemeTest {
    @Test
    fun `chiave sconosciuta o mancante da il tema predefinito`() {
        assertEquals(ThemeChoice.ADAPTIVE, ThemeChoice.fromKey(null))
        assertEquals(ThemeChoice.ADAPTIVE, ThemeChoice.fromKey(""))
        assertEquals(ThemeChoice.ADAPTIVE, ThemeChoice.fromKey("ghiaccio"))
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
    fun `Adattivo senza copertina usa il Cremisi`() {
        val p = paletteOf(ThemeChoice.ADAPTIVE, coverAccent = null)
        assertEquals(Color(0xFFEE2A4A), p.accent)
    }

    @Test
    fun `Adattivo con copertina segue la copertina`() {
        val cover = Color(0xFF3366FF)
        assertEquals(cover, paletteOf(ThemeChoice.ADAPTIVE, cover).accent)
    }

    @Test
    fun `un tema fisso ignora la copertina`() {
        assertEquals(ThemeChoice.INDIGO.base, paletteOf(ThemeChoice.INDIGO, Color(0xFF3366FF)).accent)
    }

    @Test
    fun `il fondo resta nero pieno con qualsiasi tema`() {
        ThemeChoice.entries.forEach { assertEquals(Color.Black, paletteOf(it, null).background) }
        assertEquals(Color.Black, paletteOf(ThemeChoice.ADAPTIVE, Color.White).background)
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
