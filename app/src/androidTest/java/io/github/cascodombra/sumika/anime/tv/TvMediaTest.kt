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
    private fun open(name: String, maxHeight: Int = 1080) = TvMedia.open(FileDataSource.Factory(), DataSpec(Uri.fromFile(File(dir, name))), maxHeight = maxHeight)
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

    @Test fun refusesWhatATelevisionCannotPlay() {
        write("a.ts", ts(1)); write("i.mp4", ByteArray(10))
        write("live.m3u8", media("#EXTINF:1,\na.ts\n", end = "")); assertEquals(TvObstacle.LIVE, why("live.m3u8"))
        write("fmp4.m3u8", media("#EXT-X-MAP:URI=\"i.mp4\"\n#EXTINF:1,\na.ts\n")); assertEquals(TvObstacle.FORMAT, why("fmp4.m3u8"))
        write("sound.m3u8", ("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",URI=\"live.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nlive.m3u8\n").toByteArray())
        assertEquals(TvObstacle.SEPARATE_AUDIO, why("sound.m3u8"))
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
