package io.github.cascodombra.sumika.anime.tv

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made with ffmpeg: a test picture in pieces of 4 seconds, a beep in pieces of 3, each with its own times. */
class TsMixerTest {
    private fun piece(name: String) = javaClass.getResourceAsStream("/tv/$name.ts")!!.readBytes()
    private val video = List(3) { piece("v$it") }
    private val sound = List(5) { piece("a$it") }
    private val pictures = List(3) { TsSpan(it * 4_000L, (it + 1) * 4_000L, 0) }
    private val beeps = List(5) { TsSpan(it * 3_000L, minOf((it + 1) * 3_000L, 12_050L), 0) }

    private fun join(first: Int = 0, spans: List<TsSpan> = beeps, read: (Int) -> ByteArray = { sound[it] }): ByteArray {
        val mixer = TsMixer(spans, pictures[first].startMs, read)
        return (first..2).map { mixer.mix(video[it], pictures[it], it == 2) }.reduce { a, b -> a + b }
    }

    private class Packet(val pid: Int, val first: Boolean, val counter: Int, val full: Boolean, val bytes: ByteArray)
    private fun packets(b: ByteArray): List<Packet> {
        assertEquals(0, b.size % 188)
        return b.toList().chunked(188) { p ->
            val x = p.toByteArray()
            assertEquals(0x47, x[0].toInt())
            Packet(x[1].toInt() and 0x1F shl 8 or (x[2].toInt() and 0xFF), x[1].toInt() and 0x40 != 0, x[3].toInt() and 0xF, x[3].toInt() and 0x10 != 0, x)
        }
    }
    private fun List<Packet>.sound() = filter { it.pid == 0x1F0 }
    private fun payload(p: List<Packet>) = p.filter { it.full }.fold(ByteArray(0)) { all, x ->
        all + x.bytes.copyOfRange(4 + if (x.bytes[3].toInt() and 0x20 != 0) 1 + (x.bytes[4].toInt() and 0xFF) else 0, 188)
    }
    private fun List<Packet>.assertCounted() = filter { it.full }.zipWithNext { a, b -> assertEquals(a.counter + 1 and 0xF, b.counter) }
    /** For a look with other tools. */
    private fun keep(name: String, b: ByteArray) = File("build/tmp/tv").also { it.mkdirs() }.resolve(name).writeBytes(b)

    @Test fun `every packet of picture and sound is there, once and in order`() {
        val out = join().also { keep("whole.ts", it) }
        val all = packets(out)
        assertArrayEquals(payload(packets(video.reduce { a, b -> a + b }).filter { it.pid == 0x100 }), payload(all.filter { it.pid == 0x100 }))
        val before = payload(packets(sound.reduce { a, b -> a + b }).filter { it.pid == 0x100 })
        val after = payload(all.sound())
        // What comes before the first picture may be left out, no more.
        assertTrue(after.size > before.size * 0.95)
        assertArrayEquals(before.copyOfRange(before.size - after.size, before.size), after)
        all.sound().assertCounted()
        assertEquals("the clock is the picture's alone", 0, all.sound().count { it.bytes[3].toInt() and 0x20 != 0 && it.bytes[4] > 0 && it.bytes[5].toInt() != 0 })
    }

    @Test fun `the sound is spread along the picture`() {
        val all = packets(join())
        var gap = 0
        var longest = 0
        all.filter { it.pid == 0x1F0 && it.first || it.pid == 0x100 && it.first }.forEach { if (it.pid == 0x100) gap++ else { longest = maxOf(longest, gap); gap = 0 } }
        assertTrue("$longest pictures without a sound", longest in 1..8)
    }

    @Test fun `from halfway only the pieces needed are read`() {
        val asked = ArrayList<Int>()
        val out = join(first = 1) { asked += it; sound[it] }.also { keep("half.ts", it) }
        assertEquals(listOf(1, 2, 3, 4), asked)
        packets(out).sound().assertCounted()
    }

    @Test fun `the table names the new sound and drops the old one`() {
        // What was mixed once has a sound inside.
        val once = join()
        assertTrue(TsMixer.hasSound(once))
        assertFalse(TsMixer.hasSound(video[0]))
        val again = TsMixer(beeps, 0) { sound[it] }.mix(once, TsSpan(0, 12_000, 0), true).also { keep("again.ts", it) }
        val table = packets(again).first { it.pid == 0x1000 }.bytes
        val length = table[6].toInt() and 0xF shl 8 or (table[7].toInt() and 0xFF)
        assertEquals("a table checks to zero", 0, TsMixer.crc(table.copyOfRange(5, 8 + length)))
        assertFalse("not both", packets(again).any { it.pid == 0x1F0 })
        assertTrue(packets(again).any { it.pid == 0x1F1 })
    }

    @Test fun `a clock that has nothing to do with the picture does not read everything at once`() {
        val asked = ArrayList<Int>()
        // Ten hours ahead, then ten hours behind: a wrong stream, but it goes on.
        for (hours in listOf(10L, -10L)) {
            asked.clear()
            val mixer = TsMixer(List(50) { TsSpan(it * 3_000L, it * 3_000L + 3_000, 0) }, 0) { asked += it; aac(hours * 3600 * 90_000 + it * 270_000L and (1L shl 33) - 1) }
            mixer.mix(video[0], pictures[0])
            assertTrue("$asked", asked.size <= 3)
        }
    }

    @Test fun `sections with their own clock stay apart`() {
        val asked = ArrayList<Int>()
        val mixer = TsMixer(listOf(TsSpan(0, 4_000, 0), TsSpan(4_000, 8_000, 1)), 0) { asked += it; aac(126_000) }
        mixer.mix(video[0], pictures[0])
        assertEquals(listOf(0), asked)
        mixer.mix(video[0], TsSpan(4_000, 8_000, 1), true)
        assertEquals(listOf(0, 1), asked)
    }

    @Test fun `bare AAC is put in packets`() {
        val out = TsMixer(listOf(TsSpan(0, 4_000, 0)), 0) { aac(144_000) }.mix(video[0], pictures[0], true).also { keep("bare.ts", it) }
        val heard = packets(out).sound()
        heard.assertCounted()
        // 40 frames, 8 at a time.
        assertEquals(5, heard.count { it.first })
        assertEquals(40 * 100 + 5 * 14, payload(heard).size)
    }

    @Test fun `what cannot be mixed is said, not sent`() {
        fun fails(video: ByteArray, sound: ByteArray) = assertThrows(NotMixable::class.java) { TsMixer(listOf(TsSpan(0, 4_000, 0)), 0) { sound }.mix(video, pictures[0]) }
        fails(video[0], ByteArray(0))
        fails(video[0], ByteArray(5_000) { 7 })
        fails(video[0], video[0])
        fails(sound[0], sound[0])
        fails(ByteArray(188 * 4) { 9 }, sound[0])
        assertThrows(NotMixable::class.java) { TsMixer(emptyList(), 0) { sound[0] }.mix(video[0], pictures[0]) }
        // Cut short, at any point: never another kind of error.
        for (n in 0..sound[0].size step 97) runCatching { TsMixer(listOf(TsSpan(0, 4_000, 0)), 0) { sound[0].copyOf(n) }.mix(video[0], pictures[0]) }
            .onFailure { assertTrue("$n: $it", it is NotMixable) }
    }

    @Test fun `the clock starts over after 26 hours`() {
        assertEquals(10L, TsMixer.distance(5, (1L shl 33) - 5))
        assertEquals(-10L, TsMixer.distance((1L shl 33) - 5, 5))
    }

    /** Forty silent frames of 100 bytes at 44.1 kHz, with [time] in the tag in front. */
    private fun aac(time: Long): ByteArray {
        val owner = "com.apple.streaming.transportStreamTimestamp\u0000".toByteArray() + ByteArray(8) { (time shr 56 - 8 * it).toByte() }
        val frame = "PRIV".toByteArray() + byteArrayOf(0, 0, 0, owner.size.toByte(), 0, 0) + owner
        val tag = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 0, frame.size.toByte()) + frame
        val aac = ByteArray(100).also { byteArrayOf(-1, 0xF1.toByte(), 0x50, 0x40, (100 shr 3).toByte(), (100 and 7 shl 5 or 0x1F).toByte(), 0xFC.toByte()).copyInto(it) }
        return tag + (1..40).fold(ByteArray(0)) { all, _ -> all + aac }
    }
}
