package io.github.cascodombra.sumika.anime.tv

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made with ffmpeg: a cinema picture with a sound, and one in 4:3 without. */
class TsShapeTest {
    private fun piece(name: String) = javaClass.getResourceAsStream("/tv/$name.ts")!!.readBytes()
    private val wide = piece("wide")
    private val tall = piece("tall")

    private fun counters(b: ByteArray, pid: Int) = (b.indices step 188).filter { TsMixer.pid(b, it) == pid && TsMixer.content(b, it) != null }.map { b[it + 3].toInt() and 0xF }
    private fun others(b: ByteArray) = (b.indices step 188).filter { TsMixer.pid(b, it) != 0x100 }.map { b.copyOfRange(it, it + 188).toList() }
    /** For a look with other tools. */
    private fun keep(name: String, b: ByteArray) = File("build/tmp/tv").also { it.mkdirs() }.resolve(name).writeBytes(b)

    @Test fun `the shape is read`() {
        assertEquals(2.39, TsShape.aspect(wide)!!, 0.001)
        assertEquals(4 / 3.0, TsShape.aspect(tall)!!, 0.001)
        assertEquals(16 / 9.0, TsShape.aspect(piece("v0"))!!, 0.03)
    }

    @Test fun `filling gives the shape of a television`() {
        for ((name, video) in listOf("wide" to wide, "tall" to tall)) {
            val out = TsShape(TvShape.FILL).apply(video).also { keep("$name-FILL.ts", it) }
            assertEquals(name, 16 / 9.0, TsShape.aspect(out)!!, 0.03)
            assertEquals(0, out.size % 188)
            counters(out, 0x100).zipWithNext { a, b -> assertEquals(a + 1 and 0xF, b) }
            assertEquals("nothing else is touched", others(video), others(out))
        }
    }

    @Test fun `pieces one after the other keep counting`() {
        val shaper = TsShape(TvShape.FILL)
        // The second starts where the counters of the first end, as in a real stream.
        val last = counters(wide, 0x100).last()
        val second = wide.copyOf()
        for (at in second.indices step 188) if (TsMixer.pid(second, at) == 0x100) second[at + 3] = (second[at + 3].toInt() and 0xF0 or (second[at + 3].toInt() + last + 1 and 0xF)).toByte()
        val from = counters(second, 0x100).first()
        assertEquals(last + 1 and 0xF, from)
        counters(shaper.apply(wide) + shaper.apply(second), 0x100).zipWithNext { a, b -> assertEquals(a + 1 and 0xF, b) }
    }

    @Test fun `what needs no change is left alone`() {
        assertArrayEquals(wide, TsShape(TvShape.FIT).apply(wide))
        val filled = TsShape(TvShape.FILL).apply(wide)
        assertArrayEquals(filled, TsShape(TvShape.FILL).apply(filled))
    }

    @Test fun `a stream without H264 or cut short goes on as it is`() {
        val sound = piece("a0")
        assertNull(TsShape.aspect(sound))
        assertArrayEquals(sound, TsShape(TvShape.FILL).apply(sound))
        val headless = wide.copyOfRange(188 * 40, 188 * 90)
        assertArrayEquals(headless, TsShape(TvShape.FILL).apply(headless))
        assertTrue(TsShape(TvShape.FILL).apply(ByteArray(0)).isEmpty())
    }

    @Test fun `a table that cannot be read stops nothing`() {
        val odd = wide.copyOf()
        // Longer than its packet, as with very many sounds.
        for (at in odd.indices step 188) if (TsMixer.pid(odd, at) == 0x1000) { odd[at + 6] = 0xB3.toByte(); odd[at + 7] = -1 }
        assertNull(runCatching { TsShape.aspect(odd) }.getOrNull())
        assertArrayEquals(odd, TsShape(TvShape.FILL).apply(odd))
    }

    @Test fun `packets with only the clock keep the count`() {
        // One at the end of every picture: it repeats the number before it.
        val list = wide.toList().chunked(188) { it.toByteArray() }
        val pictures = list.indices.filter { TsMixer.pid(list[it], 0) == 0x100 }
        val with = java.io.ByteArrayOutputStream()
        list.forEachIndexed { i, p ->
            with.write(p)
            val next = pictures.firstOrNull { it > i }
            if (i in pictures && next != null && list[next][1].toInt() and 0x40 != 0) {
                with.write(ByteArray(188) { -1 }.also { c -> p.copyInto(c, 0, 0, 4); c[1] = (c[1].toInt() and 0x1F).toByte(); c[3] = (p[3].toInt() and 0x0F or 0x20).toByte(); c[4] = 183.toByte(); c[5] = 0 })
            }
        }
        val out = TsShape(TvShape.FILL).apply(with.toByteArray()).also { keep("clock-FILL.ts", it) }
        var before = -1
        for (at in out.indices step 188) if (TsMixer.pid(out, at) == 0x100) {
            val n = out[at + 3].toInt() and 0xF
            if (before >= 0) assertEquals(if (TsMixer.content(out, at) == null) before else before + 1 and 0xF, n)
            before = n
        }
    }
}
