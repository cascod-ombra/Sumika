package io.github.cascodombra.sumika.anime

import io.github.cascodombra.sumika.anime.tv.TvSubtitles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlesTest {
    private val srt = "1\n00:00:01,000 --> 00:00:03,000\nPerché no\n\n2\n00:00:02,500 --> 00:00:04,000\nsign\n\n3\n00:00:10,000 --> 00:00:11,000\nend\n"

    @Test fun whatIsSaidAtAMoment() {
        val file = SubtitleFile("a.srt", srt)
        assertEquals("", file.at(999))
        assertEquals("Perché no", file.at(1_000))
        assertEquals("Perché no\nsign", file.at(2_700))
        assertEquals("sign", file.at(3_000))
        assertEquals("", file.at(4_000))
        assertEquals("", file.at(-5_000))
    }

    @Test fun theSameLineTwiceIsShownOnce() =
        assertEquals("a", SubtitleFile("a.srt", "00:01.000 --> 00:03.000\na\n\n00:02.000 --> 00:04.000\na\n").at(2_500))

    /** A file made to fill the screen, or broken: the player must go on. */
    @Test fun tooMuchAtOnce() {
        val file = SubtitleFile("a.srt", (1..20_000).joinToString("") { "00:00.000 --> 00:59.000\n$it${"x".repeat(600)}\n\n" })
        val said = file.at(1_000).lines()
        assertEquals(12, said.size)
        assertTrue(said.all { it.length == 500 })
        val tall = SubtitleFile("a.srt", "00:00.000 --> 00:59.000\n${(1..50).joinToString("\n")}\n\n")
        assertEquals((1..12).joinToString("\n"), tall.at(1_000))
        assertEquals("No\nNo", SubtitleFile("a.srt", "00:00.000 --> 00:59.000\nNo\nNo\n\n").at(1_000))
    }

    @Test fun turnedOffKeepsTheText() {
        val file = SubtitleFile("a.srt", srt).used(false)
        assertFalse(file.on)
        assertEquals("end", file.used(true).at(10_500))
    }

    @Test fun notSubtitles() {
        assertFalse(SubtitleFile("a.srt", "").readable)
        assertFalse(SubtitleFile("a.jpg", "\u0000\u0001 --> nothing").readable)
        assertTrue(SubtitleFile("a.srt", srt).readable)
    }

    @Test fun encodings() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertEquals(srt, Subtitles.decode(srt.toByteArray(), "it"))
        assertEquals(srt, Subtitles.decode(bom + srt.toByteArray(), "it"))
        assertEquals(srt, Subtitles.decode(srt.toByteArray(Charsets.UTF_16), "it"))
        assertEquals(srt, Subtitles.decode(byteArrayOf(-1, -2) + srt.toByteArray(Charsets.UTF_16LE), "it"))
        assertEquals(srt, Subtitles.decode(srt.toByteArray(Charsets.UTF_16LE), "it"))
        assertEquals(srt, Subtitles.decode(srt.toByteArray(charset("windows-1252")), "it"))
        assertEquals("Привет", Subtitles.decode("Привет".toByteArray(charset("windows-1251")), "ru"))
        assertEquals("", Subtitles.decode(ByteArray(0), "it"))
        assertEquals("a", Subtitles.decode("a".toByteArray(), "it"))
    }

    /** What a television gets when the subtitles are shown later or earlier. */
    @Test fun delayedForATelevision() {
        assertTrue(TvSubtitles.toSrt(srt, -1_500)!!.startsWith("1\n00:00:02,500 --> 00:00:04,500\nPerché no\n"))
        assertTrue(TvSubtitles.toSrt(srt, 1_500)!!.startsWith("1\n00:00:00,000 --> 00:00:01,500\nPerché no\n"))
    }
}
