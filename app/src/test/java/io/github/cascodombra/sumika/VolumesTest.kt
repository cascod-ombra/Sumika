package io.github.cascodombra.sumika

import io.github.cascodombra.sumika.data.Volumes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumesTest {
    @Test fun `reads volume numbers from common chapter names`() {
        assertEquals("3", Volumes.of("Vol. 3 Ch. 25 - The fight"))
        assertEquals("12", Volumes.of("Volume 12 Chapter 100"))
        assertEquals("1", Volumes.of("Vol.01 Ch.001"))
        assertEquals("2", Volumes.of("Tomo 2 Capitolo 9"))
        assertEquals("4.5", Volumes.of("Vol. 4,5 Extra"))
        assertNull(Volumes.of("Capitolo 1200"))
        assertNull(Volumes.of("Revolution chapter 3"))
        assertNull(Volumes.of("Chapter 5: Volcano"))
    }

    @Test fun `groups in order and gives up when volumes are rare`() {
        val names = listOf("Ch. 30", "Vol. 2 Ch. 20", "Vol. 2 Ch. 19", "Vol. 1 Ch. 2", "Vol. 1 Ch. 1")
        val g = Volumes.group(names) { it }!!
        assertEquals(listOf(null, "2", "1"), g.map { it.first })
        assertEquals(listOf("Vol. 1 Ch. 2", "Vol. 1 Ch. 1"), g[2].second)
        assertNull(Volumes.group(listOf("Ch. 3", "Ch. 2", "Vol. 1 Ch. 1")) { it })
        assertNull(Volumes.group(listOf("Vol. 1 Ch. 2", "Vol. 1 Ch. 1")) { it })
        assertNull(Volumes.group(emptyList<String>()) { it })
    }
}
