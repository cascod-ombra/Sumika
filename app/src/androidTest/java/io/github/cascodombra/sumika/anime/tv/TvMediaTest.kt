package io.github.cascodombra.sumika.anime.tv

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.InetAddress
import java.net.Socket
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** HLS turned into one stream, and the little server, on a real Android. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class TvMediaTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "tvtest")
    private val home = InetAddress.getByName("127.0.0.1")

    @Before fun make() { dir.mkdirs() }
    @After fun clean() { dir.deleteRecursively() }

    private fun ts(mark: Int, packets: Int = 5) = ByteArray(188 * packets) { if (it % 188 == 0) 0x47 else mark.toByte() }
    private fun write(name: String, bytes: ByteArray) = File(dir, name).also { it.writeBytes(bytes) }
    private fun spec(name: String) = DataSpec(Uri.fromFile(File(dir, name)))
    private fun open(name: String, maxHeight: Int = 1080, sounds: List<Pair<String, String>> = emptyList(), language: String? = null, picked: String? = null) =
        TvMedia.open(FileDataSource.Factory(), spec(name), maxHeight = maxHeight, sounds = sounds.map { TvSound(spec(it.first), it.second) }, language = language, picked = picked)
    /** The pieces used by TsMixerTest too. */
    private fun piece(name: String) = InstrumentationRegistry.getInstrumentation().context.assets.open("tv/$name.ts").use { it.readBytes() }
    private fun why(name: String) = assertThrows(TvUnsupported::class.java) { open(name) }.why
    private fun media(body: String, end: String = "#EXT-X-ENDLIST\n") = "#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-TARGETDURATION:10\n$body$end".toByteArray()

    @Test fun joinsHiddenEncryptedAndSharedPieces() {
        val key = ByteArray(16) { 3 }
        val iv = ByteArray(16).also { it[15] = 1 }
        val secret = Cipher.getInstance("AES/CBC/PKCS5Padding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)); doFinal(ts(2)) }
        write("key", key); write("a.ts", ByteArray(120) { 9 } + ts(1)); write("b.ts", secret); write("c.ts", ts(3) + ts(4))
        write(
            "v.m3u8",
            media(
                "#EXTINF:10,\na.ts\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:10,\nb.ts\n#EXT-X-KEY:METHOD=NONE\n" +
                    "#EXTINF:5,\n#EXT-X-BYTERANGE:940@0\nc.ts\n#EXTINF:5,\n#EXT-X-BYTERANGE:940@940\nc.ts\n",
            ),
        )
        write("low.m3u8", media("#EXTINF:1,\na.ts\n")); write("4k.m3u8", media("#EXTINF:1,\na.ts\n"))
        write("main.m3u8", ("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=640x360\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2,RESOLUTION=1920x1080\nv.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=3,RESOLUTION=3840x2160\n4k.m3u8\n").toByteArray())
        val stream = open("main.m3u8") as TvMedia.Parts
        assertEquals(30_000L, stream.durationMs)
        assertEquals(listOf(0L, 10_000L, 20_000L, 25_000L), stream.parts.map { it.startMs })
        assertEquals(1, stream.indexAt(19_999))

        val server = TvServer(home, home)
        try {
            assertArrayEquals(ts(1) + ts(2) + ts(3) + ts(4), get(server.serve(stream, 0, null).first).second)
            // A second later, from halfway.
            assertArrayEquals(ts(3) + ts(4), get(server.serve(stream, 2, null).first).second)
        } finally { server.close() }
    }

    @Test fun putsTheSeparateSoundInTheStream() {
        val key = ByteArray(16) { 5 }
        write("key", key)
        fun secret(b: ByteArray, n: Int) = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16).also { it[15] = n.toByte() })); doFinal(b)
        }
        for (i in 0..2) write("v$i.ts", secret(piece("v$i"), i))
        for (i in 0..4) write("a$i.ts", secret(piece("a$i"), i))
        val locked = "#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n"
        write("v.m3u8", media(locked + (0..2).joinToString("") { "#EXTINF:4,\nv$it.ts\n" }))
        write("a.m3u8", media(locked + (0..3).joinToString("") { "#EXTINF:3,\na$it.ts\n" } + "#EXTINF:0.05,\na4.ts\n"))
        fun line(lang: String, uri: String, main: Boolean) = "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"g\",NAME=\"$lang\",LANGUAGE=\"$lang\",DEFAULT=${if (main) "YES" else "NO"},URI=\"$uri\"\n"
        write("main.m3u8", ("#EXTM3U\n" + line("ja", "none.m3u8", true) + line("ita", "a.m3u8", false) + "#EXT-X-STREAM-INF:BANDWIDTH=2,RESOLUTION=1280x720,CODECS=\"avc1.64001f,mp4a.40.2\",AUDIO=\"g\"\nv.m3u8\n").toByteArray())
        // Inside the main playlist, and next to the video as extensions give it.
        val both = listOf(open("main.m3u8", language = "it"), open("v.m3u8", sounds = listOf("none.m3u8" to "Japanese", "a.m3u8" to "it"), language = "it"), open("v.m3u8", sounds = listOf("a.m3u8" to "Italian")))
        val server = TvServer(home, home)
        try {
            val whole = both.map { get(server.serve(it, 0, null).first).second }
            assertTrue(TsMixer.hasSound(whole[0]))
            assertTrue(whole[0].size > (0..2).sumOf { piece("v$it").size } + (0..3).sumOf { piece("a$it").size } * 9 / 10)
            assertArrayEquals(whole[0], whole[1]); assertArrayEquals(whole[0], whole[2])
            // Twice the same: a television often asks again.
            assertArrayEquals(whole[0], get(server.serve(both[0], 0, null).first).second)
            write("whole.ts", whole[0])
            write("half.ts", get(server.serve(both[0], 1, null).first).second)
            for ((name, ms) in listOf("whole.ts" to 12_000L, "half.ts" to 8_000L)) heardAndSeen(File(dir, name), ms)
            // A sound already inside stays, unless another one was asked for.
            write("in.m3u8", media("#EXTINF:12,\nwhole.ts\n"))
            assertTrue((open("in.m3u8", sounds = listOf("a.m3u8" to "Italian")) as TvMedia.Parts).sound.isEmpty())
            assertTrue((open("in.m3u8", sounds = listOf("a.m3u8" to "Italian"), language = "Italian") as TvMedia.Parts).sound.isNotEmpty())
        } finally { server.close() }
    }

    @Test fun soundsAndSubtitlesCanBeChosen() {
        for (i in 0..2) write("v$i.ts", piece("v$i"))
        for (i in 0..4) write("a$i.ts", piece("a$i"))
        write("v.m3u8", media((0..2).joinToString("") { "#EXTINF:4,\nv$it.ts\n" }))
        val list = media((0..3).joinToString("") { "#EXTINF:3,\na$it.ts\n" } + "#EXTINF:0.05,\na4.ts\n")
        write("a.m3u8", list); write("b.m3u8", list)
        write("s0.vtt", "WEBVTT\n\n00:01.000 --> 00:02.000\nCiao\n".toByteArray()); write("s1.vtt", "WEBVTT\n\n00:01.000 --> 00:02.000\nCiao\n\n00:05.000 --> 00:06.000\nMondo\n".toByteArray())
        write("s.m3u8", media("#EXTINF:4,\ns0.vtt\n#EXTINF:8,\ns1.vtt\n"))
        fun line(type: String, name: String, lang: String, uri: String?, main: Boolean) =
            "#EXT-X-MEDIA:TYPE=$type,GROUP-ID=\"$type\",NAME=\"$name\",LANGUAGE=\"$lang\",DEFAULT=${if (main) "YES" else "NO"}${uri?.let { ",URI=\"$it\"" }.orEmpty()}\n"
        write("main.m3u8", ("#EXTM3U\n" + line("AUDIO", "Italiano", "it", "a.m3u8", true) + line("AUDIO", "English", "en", "b.m3u8", false) + line("SUBTITLES", "Forced", "it", "s.m3u8", true) +
            "#EXT-X-STREAM-INF:BANDWIDTH=2,RESOLUTION=1280x720,CODECS=\"avc1.64001f,mp4a.40.2\",AUDIO=\"AUDIO\",SUBTITLES=\"SUBTITLES\"\nv.m3u8\n").toByteArray())
        fun chosen(m: TvMedia) = (m as TvMedia.Parts).audio.map { it.label to it.selected } to m.sound.first().spec.uri.lastPathSegment
        assertEquals(listOf("Italiano" to true, "English" to false), chosen(open("main.m3u8", language = "xx")).first)
        assertEquals(listOf("Italiano" to false, "English" to true), chosen(open("main.m3u8", language = "eng")).first)
        // What was chosen now wins over the language; a name that is not there does not.
        assertEquals(listOf("Italiano" to true, "English" to false), chosen(open("main.m3u8", language = "en", picked = "Italiano")).first)
        assertEquals(listOf("Italiano" to false, "English" to true), chosen(open("main.m3u8", language = "en", picked = "Deutsch")).first)
        // Next to the video, as extensions give them, two alike.
        val twins = listOf("a.m3u8" to "Italian", "b.m3u8" to "Italian")
        assertEquals(listOf("Italian 1" to false, "Italian 2" to true), chosen(open("v.m3u8", sounds = twins, language = "Italian", picked = "Italian 2")).first)

        val texts = (open("main.m3u8") as TvMedia.Parts).texts
        assertEquals(listOf("Forced" to true), texts.map { it.label to it.main })
        val srt = TvSubtitles.toSrt(texts.single().read()!!)!!
        assertTrue(srt, srt.contains("00:00:01,000 --> 00:00:02,000\nCiao") && srt.contains("00:00:05,000 --> 00:00:06,000\nMondo") && !srt.contains("WEBVTT") && srt.split("Ciao").size == 2)
        // A sound already inside is one of the choices.
        val mixed = TvServer(home, home).run { try { get(serve(open("main.m3u8"), 0, null).first).second } finally { close() } }
        write("whole.ts", mixed); write("in.m3u8", media("#EXTINF:12,\nwhole.ts\n"))
        val inside = open("in.m3u8", sounds = listOf("a.m3u8" to "Italian")) as TvMedia.Parts
        assertEquals(listOf("Track 1" to true, "Italian" to false), inside.audio.map { it.label to it.selected })
        assertTrue((open("in.m3u8", sounds = listOf("a.m3u8" to "Italian"), picked = "Italian") as TvMedia.Parts).sound.isNotEmpty())
        assertTrue((open("in.m3u8", sounds = listOf("a.m3u8" to "Italian"), language = "Italian", picked = "Track 1") as TvMedia.Parts).sound.isEmpty())
    }

    private fun text(name: String?, language: String?, main: Boolean = false) = TvText(name, language, main) { null }
    private fun pick(all: List<TvText>, picked: String?, language: String?) = TvTracks.subtitle(all, TvTracks.labels(all.map { it.label to it.language }), picked, language)

    @Test fun subtitlesFollowWhatWasChosen() {
        val all = listOf(text("English", "English", main = true), text("Italian", "Italian"), text("Italian", "Italian"))
        assertEquals("nothing chosen yet", 0, pick(all, null, null))
        assertEquals("off wins", -1, pick(all, "Italian 2", "off"))
        assertEquals("by language", 1, pick(all, null, "italian"))
        assertEquals("by name between two alike", 2, pick(all, "Italian 2", "Italian"))
        assertEquals("a name of another server", 1, pick(all, "Italiano", "Italian"))
        assertEquals("a language it does not have", 0, pick(all, null, "French"))
        assertEquals("only those that must be shown", -1, pick(listOf(text("a", "x")), null, null))
        assertEquals(-1, pick(emptyList(), "a", "b"))
    }

    /** Android's own reader finds a picture and a sound that last as long. */
    private fun heardAndSeen(file: File, ms: Long) {
        val reader = android.media.MediaExtractor().apply { setDataSource(file.path) }
        val types = (0 until reader.trackCount).map { reader.getTrackFormat(it).getString("mime") }
        assertEquals(setOf("video/avc", "audio/mp4a-latm"), types.toSet())
        types.indices.forEach { reader.selectTrack(it) }
        val from = LongArray(2) { Long.MAX_VALUE }; val to = LongArray(2)
        while (reader.sampleTrackIndex >= 0) {
            val i = reader.sampleTrackIndex
            from[i] = minOf(from[i], reader.sampleTime); to[i] = maxOf(to[i], reader.sampleTime)
            reader.advance()
        }
        reader.release()
        for (i in 0..1) assertEquals("${types[i]}", ms.toDouble(), (to[i] - from[i]) / 1000.0, 400.0)
        assertEquals("together", from[0] / 1000.0, from[1] / 1000.0, 300.0)
    }

    @Test fun refusesWhatATelevisionCannotPlay() {
        write("a.ts", ts(1)); write("i.mp4", ByteArray(10))
        write("live.m3u8", media("#EXTINF:1,\na.ts\n", end = "")); assertEquals(TvObstacle.LIVE, why("live.m3u8"))
        write("fmp4.m3u8", media("#EXT-X-MAP:URI=\"i.mp4\"\n#EXTINF:1,\na.ts\n")); assertEquals(TvObstacle.FORMAT, why("fmp4.m3u8"))
        write("sound.m3u8", ("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",URI=\"live.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nlive.m3u8\n").toByteArray())
        assertEquals(TvObstacle.LIVE, why("sound.m3u8"))
        write("v.ts", piece("v0")); write("v.m3u8", media("#EXTINF:4,\nv.ts\n")); write("one.m4a", byteArrayOf(0, 0, 0, 24) + "ftypM4A ".toByteArray())
        for (sound in listOf("one.m4a", "fmp4.m3u8")) {
            val e = assertThrows(TvUnsupported::class.java) { open("v.m3u8", sounds = listOf(sound to "it")) }
            assertEquals(TvObstacle.SEPARATE_AUDIO, e.why)
        }
        write("page.html", "<html></html>".toByteArray()); assertEquals(TvObstacle.FORMAT, why("page.html"))
    }

    @Test fun servesPartsOfAFileOnlyToItsTelevision() {
        val bytes = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(200_000) { it.toByte() }
        write("v.mp4", bytes)
        val file = open("v.mp4")
        val server = TvServer(home, home)
        try {
            val (video, subs) = server.serve(file, 0, "1\n")
            assertArrayEquals(bytes, get(video).second)
            get(video, "bytes=100000-100009").let { (code, part) -> assertEquals(206, code); assertArrayEquals(bytes.copyOfRange(100_000, 100_010), part) }
            assertEquals(416, get(video, "bytes=900000-").first)
            assertEquals("1\n", String(get(subs!!).second))
            assertEquals(404, get(video.replace(Regex("/[0-9a-f]{32}/"), "/${"0".repeat(32)}/")).first)
            assertEquals(404, get(video.substringBeforeLast("/").substringBeforeLast("/") + "/99/video.mp4").first)
            server.serve(file, 0, null)
            assertEquals("the previous address is gone", 404, get(video).first)
        } finally { server.close() }
        // Meant for somebody else: not a byte.
        val other = TvServer(home, InetAddress.getByName("192.168.77.7"))
        try {
            val uri = java.net.URI(other.serve(file, 0, null).first)
            val answer = runCatching { Socket(home, uri.port).use { s -> s.getOutputStream().write("GET ${uri.path} HTTP/1.1\r\n\r\n".toByteArray()); s.getInputStream().read() } }
            assertTrue(answer.isFailure || answer.getOrNull() == -1)
        } finally { other.close() }
    }

    /** Straight on a socket: the app forbids clear-text HTTP. */
    private fun get(address: String, range: String? = null): Pair<Int, ByteArray> {
        val uri = java.net.URI(address)
        Socket(home, uri.port).use { s ->
            s.getOutputStream().write(("GET ${uri.path} HTTP/1.1\r\nHost: x\r\n" + (range?.let { "Range: $it\r\n" } ?: "") + "\r\n").toByteArray())
            val input = s.getInputStream().buffered()
            val status = TvHttp.readLine(input).split(' ')[1].toInt()
            TvHttp.readHeaders(input)
            return status to input.readBytes()
        }
    }
}
