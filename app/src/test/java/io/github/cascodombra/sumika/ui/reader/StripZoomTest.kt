package io.github.cascodombra.sumika.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class StripZoomTest {
    private val size = IntSize(1000, 2000)

    @Test fun `the point under the fingers stays still`() {
        val focus = Offset(300f, 900f)
        val pan = Offset(-100f, -50f)
        val point = (focus - pan) / 1.5f
        val next = zoomedPan(pan, 1.5f, 3f, focus)
        assertEquals(focus.x, point.x * 3f + next.x, 0.01f)
        assertEquals(focus.y, point.y * 3f + next.y, 0.01f)
    }

    @Test fun `no empty band beside or above the page`() {
        assertEquals(Offset.Zero, clampPan(Offset(50f, 80f), 2f, size))
        assertEquals(Offset(-1000f, -2000f), clampPan(Offset(-5000f, -5000f), 2f, size))
    }

    @Test fun `back to normal the page is exactly in its place`() = assertEquals(Offset.Zero, clampPan(Offset(-400f, -300f), 1f, size))
}
