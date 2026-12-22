package io.github.cascodombra.sumika.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.github.cascodombra.sumika.designsystem.components.GlassLook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    @After
    fun reset() {
        ThemeState.picked = ThemeChoice.DARK
        ThemeState.darkPick = ThemeChoice.DARK
        ThemeState.lightPick = ThemeChoice.WHITE
        ThemeState.followSystem = false
        ThemeState.systemDark = true
        ThemeState.coverColors = true
    }

    private fun check(what: String, a: Color, b: Color, min: Float) {
        val c = contrast(a, b)
        assertTrue("$what: contrast $c, at least $min needed", c >= min)
    }

    @Test
    fun `keys are unique and unknown ones give no theme`() {
        assertEquals(ThemeChoice.entries.size, ThemeChoice.entries.map { it.key }.toSet().size)
        ThemeChoice.entries.forEach { assertEquals(it, ThemeChoice.fromKey(it.key)) }
        assertNull(ThemeChoice.fromKey(null))
        assertNull(ThemeChoice.fromKey("cyan"))
    }

    @Test
    fun `old accents over black or white become the new themes`() {
        assertEquals(ThemeChoice.DARK, ThemeChoice.fromOld(null, light = false))
        assertEquals(ThemeChoice.INDIGO, ThemeChoice.fromOld("indigo", light = false))
        // "white" and "green" were accents over black: they must not turn into the light themes of the same name.
        assertEquals(ThemeChoice.DARK, ThemeChoice.fromOld("white", light = false))
        assertEquals(ThemeChoice.DARK, ThemeChoice.fromOld("green", light = false))
        assertEquals(ThemeChoice.DARK, ThemeChoice.fromOld("crimson", light = false))
        assertEquals(ThemeChoice.WHITE, ThemeChoice.fromOld("indigo", light = true))
        assertEquals(ThemeChoice.WHITE, ThemeChoice.fromOld(null, light = true))
    }

    @Test
    fun `text, accents and errors read on every theme`() {
        for (t in ThemeChoice.entries) {
            val p = t.palette
            assertEquals(t.name, t.light, p.background.red > 0.5f)
            for ((name, bg) in listOf("page" to p.background, "card" to p.cardSurface)) {
                check("${t.name} text on $name", p.textPrimary, bg, 7f)
                check("${t.name} muted on $name", p.textSecondary, bg, 4.5f)
                check("${t.name} accent on $name", p.accent, bg, 4.5f)
                check("${t.name} danger on $name", p.danger, bg, 4.5f)
            }
            check("${t.name} on accent", p.onAccent, p.accent, 4.5f)
            check("${t.name} on danger", p.onDanger, p.danger, 4.5f)
        }
    }

    @Test
    fun `glass stays readable over white and black pictures`() {
        for (t in ThemeChoice.entries) {
            val look = GlassLook(t.palette, t.light)
            for (under in listOf(Color.White, Color.Black)) {
                val pane = look.veil.compositeOver(under)
                check("${t.name} text on glass", t.palette.textPrimary, pane, 4.5f)
                // The open tab: its pill over the glass.
                check("${t.name} open tab", look.onPill, look.pill.compositeOver(pane), 3f)
                val solid = look.paneSolid.compositeOver(under)
                check("${t.name} muted on solid pane", t.palette.textSecondary, solid, 4.5f)
            }
        }
    }

    @Test
    fun `following the system switches between the two picks`() {
        ThemeState.pick(ThemeChoice.PLUM)
        ThemeState.pick(ThemeChoice.PINK)
        assertEquals(ThemeChoice.PINK, ThemeState.choice)
        // The reader keeps the last dark theme.
        assertEquals(ThemeChoice.PLUM.palette, ThemeState.darkPalette)
        ThemeState.followSystem = true
        ThemeState.systemDark = true
        assertEquals(ThemeChoice.PLUM, ThemeState.choice)
        ThemeState.systemDark = false
        assertEquals(ThemeChoice.PINK, ThemeState.choice)
    }

    @Test
    fun `cover colours read on every page and can be turned off`() {
        for (t in ThemeChoice.entries) {
            ThemeState.pick(t)
            for (rgb in listOf(0x0A1A40, 0xE53935, 0xF7E14A, 0x3DDC84, 0x9C6BFF)) {
                val saved = tuneCoverColor(rgb)!!
                val argb = (0xFF shl 24) or ((saved.red * 255).toInt() shl 16) or ((saved.green * 255).toInt() shl 8) or (saved.blue * 255).toInt()
                check("${t.name} cover ${Integer.toHexString(rgb)}", ThemeState.coverAccent(argb), t.palette.background, 4.5f)
            }
            assertEquals(t.palette.accent, ThemeState.coverAccent(null))
        }
        ThemeState.coverColors = false
        assertEquals(ThemeState.palette.accent, ThemeState.coverAccent(0xFFE53935.toInt()))
    }

    @Test
    fun `grey covers give no colour and dark blue stays blue`() {
        for (grey in listOf(0x808080, 0xFFFFFF, 0x000000, 0x8A8580)) assertNull(tuneCoverColor(grey))
        val c = tuneCoverColor(0x0A1A40)!!
        assertTrue("$c", c.blue > c.red && c.blue > c.green)
    }

    @Test
    fun `text over a colour takes the side that reads better`() {
        assertEquals(Color.Black, onColorFor(Color.White))
        assertEquals(Color.Black, onColorFor(Color(0xFFF59E0B)))
        assertEquals(Color.White, onColorFor(Color.Black))
        assertEquals(Color.White, onColorFor(Color(0xFF3B1F8F)))
    }
}
