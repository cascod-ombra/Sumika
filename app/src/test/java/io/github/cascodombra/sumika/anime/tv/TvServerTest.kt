package io.github.cascodombra.sumika.anime.tv

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class TvServerTest {
    private val home = InetAddress.getByName("127.0.0.1")
    private val bytes = ByteArray(150_000) { it.toByte() }

    private val spec = DataSpec(android.net.TestUri.make())

    private fun source(data: ByteArray, before: (Int) -> Unit = {}) = DataSource.Factory {
        object : DataSource {
            var at = 0
            override fun addTransferListener(transferListener: TransferListener) {}
            override fun open(dataSpec: DataSpec): Long {
                at = dataSpec.position.toInt()
                return (data.size - at).toLong()
            }
            override fun getUri(): Uri? = null
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                before(at)
                if (at == data.size) return -1
                val n = minOf(data.size - at, length)
                data.copyInto(buffer, offset, at, at + n)
                at += n
                return n
            }
            override fun close() {}
        }
    }

    private fun file(data: ByteArray = bytes, length: Long = data.size.toLong(), mime: String = "video/mp4", before: (Int) -> Unit = {}) =
        TvMedia.File(source(data, before), spec, length, mime)

    private fun part(from: Long = 0, to: Long = 5_000) = TvPart(spec, TsSpan(from, to, 0), null, null)
    private fun parts(data: ByteArray = bytes, pieces: List<TvPart> = listOf(part()), sound: List<TvPart> = emptyList(), before: (Int) -> Unit = {}) =
        TvMedia.Parts(source(data, before), pieces, 5_000, sound)

    private fun expired(code: Int = 403) = HttpDataSource.InvalidResponseCodeException(code, "HTTP $code", null, emptyMap(), spec, ByteArray(0))
    private fun server() = TvServer(home, home, pause = { 2 })

    private fun get(address: String, status: Int = 200, method: String = "GET", range: String = ""): ByteArray {
        val uri = URI(address)
        Socket(home, uri.port).use { s ->
            s.soTimeout = 2_000
            s.getOutputStream().write(("$method ${uri.path} HTTP/1.1\r\nHost: x\r\n$range\r\n").toByteArray())
            val input = s.getInputStream().buffered()
            assertEquals(status, TvHttp.readLine(input).split(' ')[1].toInt())
            val headers = TvHttp.readHeaders(input)
            if (status == 503) assertEquals("1", headers["retry-after"])
            return input.readBytes()
        }
    }

    private fun until(ready: () -> Boolean) {
        repeat(90) { if (ready()) return; Thread.sleep(10) }
        assertTrue(ready())
    }

    private fun socket(s: TvServer) = TvServer::class.java.getDeclaredField("socket").apply { isAccessible = true }.get(s) as ServerSocket

    @Test fun aListenerClosedBehindItsBackComesBack() = server().use { s ->
        val url = s.serve(file(), 0, null).first
        val old = socket(s)
        old.close()
        until { socket(s) !== old }
        assertArrayEquals(bytes, get(url))
    }

    @Test fun reopenKeepsTheAddressAndCloseIsFinal() {
        val s = server()
        s.use {
            val url = s.serve(file(), 0, null).first
            repeat(3) { assertTrue(s.reopen(home)); assertArrayEquals(bytes, get(url)) }
        }
        s.close()
        assertFalse(s.reopen(home))
        assertTrue(socket(s).isClosed)
    }

    @Test fun sixFailuresHalfwayThroughAFile() = server().use { s ->
        val tries = AtomicInteger()
        val media = file { if (it > 0 && tries.incrementAndGet() <= 6) throw IOException() }
        assertArrayEquals(bytes, get(s.serve(media, 0, null).first))
        assertTrue(tries.get() > 6)
        assertTrue(s.finished)
    }

    @Test fun onlyVideoAndOnlyItsLastByteCount() = server().use { s ->
        val (url, text) = s.serve(file(), 0, "test")
        get(url, method = "HEAD")
        get(text!!)
        assertFalse(s.sending)
        assertFalse(s.finished)
        assertArrayEquals(bytes.copyOfRange(123, 130), get(url, 206, range = "Range: bytes=123-129\r\n"))
        assertFalse(s.finished)
        assertArrayEquals(bytes.takeLast(1).toByteArray(), get(url, 206, range = "Range: bytes=-1\r\n"))
        assertTrue(s.finished)
        val next = s.serve(file(length = -1), 0, null).first
        assertFalse(s.finished)
        assertArrayEquals(bytes, get(next))
        assertTrue(s.finished)
    }

    @Test fun noNewListUntilTheInternetWorks() {
        val tries = AtomicInteger()
        val renewed = AtomicInteger()
        TvServer(home, home, internet = { tries.get() >= 6 }, pause = { 1 }).use { s ->
            val old = file { tries.incrementAndGet(); throw IOException() }
            val url = s.serve(old, 0, null, renew = { renewed.set(tries.get()); file() }).first
            assertArrayEquals(bytes, get(url))
            assertEquals(6, renewed.get())
        }
    }

    @Test fun theTelevisionLeavesWhileTheSourceIsSilent() {
        val time = AtomicLong(100)
        TvServer(home, home, now = time::get).use { s ->
            val uri = URI(s.serve(file { throw IOException() }, 0, null).first)
            Socket(home, uri.port).use { client ->
                client.getOutputStream().write("GET ${uri.path} HTTP/1.1\r\n\r\n".toByteArray())
                until { s.hungry != 0L }
            }
            time.addAndGet(4_000)
            // Wake accept without waiting for its timeout.
            get(uri.toString(), method = "HEAD")
            until { !s.sending }
            assertEquals(time.get(), s.cutAt)
            assertEquals(0L, s.cutBytes)
            assertEquals(time.get(), s.fedAt)
            assertEquals(0L, s.brokenAt)
            assertFalse(s.finished)
        }
    }

    @Test fun aLongPauseOfATelevisionThatAnswersCutsNothing() {
        val time = AtomicLong(100)
        val ready = CountDownLatch(1)
        TvServer(home, home, now = time::get).use { s ->
            val data = ByteArray(12 * 1024 * 1024) { (it / 1_000).toByte() }
            val media = file(data) { if (it >= 6 * 1024 * 1024) ready.countDown() }
            val uri = URI(s.serve(media, 0, null).first)
            Socket().use { client ->
                client.receiveBufferSize = 1_024
                client.connect(InetSocketAddress(home, uri.port))
                client.getOutputStream().write("GET ${uri.path} HTTP/1.1\r\n\r\n".toByteArray())
                assertTrue(ready.await(1, TimeUnit.SECONDS))
                repeat(5) {
                    time.addAndGet(50_000)
                    s.heard()
                    get(uri.toString(), method = "HEAD")
                }
                assertTrue(s.sending)
                assertEquals(0L, s.cutAt)
                client.receiveBufferSize = 1024 * 1024
                val input = client.getInputStream().buffered()
                TvHttp.readLine(input)
                TvHttp.readHeaders(input)
                assertArrayEquals(data, input.readBytes())
            }
            until { s.finished }
        }
    }

    @Test fun aStuckWriteDoesNotKeepAWorker() {
        val time = AtomicLong(100)
        val ready = CountDownLatch(1)
        TvServer(home, home, now = time::get).use { s ->
            val media = file(ByteArray(12 * 1024 * 1024)) { if (it >= 6 * 1024 * 1024) ready.countDown() }
            val uri = URI(s.serve(media, 0, null).first)
            Socket().use { client ->
                client.receiveBufferSize = 1_024
                client.connect(InetSocketAddress(home, uri.port))
                client.getOutputStream().write("GET ${uri.path} HTTP/1.1\r\n\r\n".toByteArray())
                assertTrue(ready.await(1, TimeUnit.SECONDS))
                until {
                    time.addAndGet(50_000)
                    get(uri.toString(), method = "HEAD")
                    !s.sending
                }
                assertTrue(s.cutAt > 0)
                assertFalse(s.finished)
            }
        }
    }

    @Test fun reopenWhileWaitingCutsOnlyTheOldAnswer() = server().use { s ->
        val calls = AtomicInteger()
        val media = file { if (calls.incrementAndGet() == 1) CountDownLatch(1).await() }
        val uri = URI(s.serve(media, 0, null).first)
        Socket(home, uri.port).use { client ->
            client.getOutputStream().write("GET ${uri.path} HTTP/1.1\r\n\r\n".toByteArray())
            until { s.hungry != 0L && calls.get() > 0 }
            assertTrue(s.reopen(home))
            assertTrue(s.brokenAt != 0L)
            assertFalse(s.finished)
            assertArrayEquals(bytes, get(uri.toString()))
        }
        assertTrue(s.finished)
    }

    @Test fun aShortAnswerIsNotTheEndOfAKnownFile() = server().use { s ->
        val old = file(bytes.take(1_000).toByteArray(), length = bytes.size.toLong())
        val url = s.serve(old, 0, null, renew = { file() }).first
        assertArrayEquals(bytes, get(url))
        assertTrue(s.finished)
    }

    @Test fun anExpiredLinkChangesInTheMiddleOfAnAnswer() = server().use { s ->
        val calls = AtomicInteger()
        val old = file { if (it > 0) throw IOException(expired(416)) }
        val url = s.serve(old, 0, null, renew = { calls.incrementAndGet(); file() }).first
        assertArrayEquals(bytes, get(url))
        assertEquals(1, calls.get())
    }

    @Test fun aDifferentVideoIsReportedOnceAndTheAnswerStaysOpen() = server().use { s ->
        val trouble = AtomicInteger()
        val calls = AtomicInteger()
        val old = file { if (calls.incrementAndGet() <= 6) throw expired() }
        val url = s.serve(old, 0, null, renew = { file(length = 12) }, onTrouble = { trouble.incrementAndGet() }).first
        assertArrayEquals(bytes, get(url))
        assertEquals(1, trouble.get())
    }

    @Test fun threeFailedRenewalsAtLeastTwentySecondsApart() {
        val time = AtomicLong(100)
        val calls = AtomicInteger()
        val trouble = AtomicInteger()
        TvServer(home, home, now = time::get, pause = { time.addAndGet(5_000); 1 }).use { s ->
            val old = file { if (time.get() < 60_000) throw expired() }
            val url = s.serve(old, 0, null, renew = { calls.incrementAndGet(); throw IOException() }, onTrouble = { trouble.incrementAndGet() }).first
            assertArrayEquals(bytes, get(url))
            assertEquals(3, calls.get())
            assertEquals(1, trouble.get())
        }
    }

    private fun ts(packets: Int = 10) = ByteArray(188 * packets) { if (it % 188 == 0) 0x47 else 1 }

    @Test fun severalPiecesWaitForOneRenewal() = server().use { s ->
        val calls = AtomicInteger()
        val pieces = List(3) { part() }
        val old = parts(ts(), pieces) { throw expired() }
        val url = s.serve(old, 0, null, renew = { calls.incrementAndGet(); parts(ts(), pieces) }).first
        assertArrayEquals(ts() + ts() + ts(), get(url))
        assertEquals(1, calls.get())
    }

    @Test fun probesWorkButALateRequestMustStartAtTheRightPoint() = server().use { s ->
        val again = CountDownLatch(1)
        val early = s.serve(parts(ts()), 0, null).first
        repeat(2) { assertArrayEquals(ts(), get(early)) }
        val video = ts(45_000)
        val url = s.serve(parts(video), 0, null, onAskedAgain = { again.countDown() }).first
        assertArrayEquals(video, get(url))
        assertTrue(s.finished)
        get(url, method = "HEAD")
        assertEquals(0, get(url, 503).size)
        assertTrue(again.await(1, TimeUnit.SECONDS))
    }

    /** Three pieces of 4 s, each of its own bytes; [video] tells them apart by the first byte after the sync one. */
    private fun episode(big: Boolean = false, before: (Int) -> Unit = {}) =
        parts(ts(if (big) 45_000 else 10), listOf(part(0, 4_000), part(4_000, 8_000), part(8_000, 12_000)), before = before)

    private fun head(address: String, extra: String = "", method: String = "HEAD"): Pair<Int, Map<String, String>> {
        val uri = URI(address)
        Socket(home, uri.port).use { s ->
            s.soTimeout = 2_000
            s.getOutputStream().write("$method ${uri.path} HTTP/1.1\r\n$extra\r\n".toByteArray())
            val input = s.getInputStream().buffered()
            return TvHttp.readLine(input).split(' ')[1].toInt() to TvHttp.readHeaders(input)
        }
    }

    private fun npt(time: String) = "TIMESEEKRANGE.dlna.org: npt=$time\r\n"

    @Test fun timesAskedFor() {
        val times = mapOf(
            "npt=10-" to 10_000L, "npt=10.5-20" to 10_500L, "npt=0:01:02.500-" to 62_500L, "NPT = 1:00:00-1:10:00" to 3_600_000L, "npt=0-" to 0L,
            "npt=-30" to null, "npt=now-" to null, "npt=10" to null, "npt=1:2-" to null, "bytes=0-" to null, "npt=1e3-" to null, "" to null,
        )
        times.forEach { (text, ms) -> assertEquals(text, ms, TvServer.parseTimeSeek(text)) }
        assertEquals(null, TvServer.parseTimeSeek(null))
    }

    @Test fun aStreamIsAskedForByTime() = server().use { s ->
        val jumps = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val url = s.serve(episode(), 0, null, lengthMs = 12_000, onJumped = { jumps += it }).first
        assertEquals("npt=8.000-12.000/12.000", head(url, npt("6.5-")).second["timeseekrange.dlna.org"])
        val (status, headers) = head(url, npt("0:00:05.500-") + "getMediaInfo.sec: 1\r\n")
        assertEquals(200, status)
        assertEquals("npt=4.000-12.000/12.000", headers["timeseekrange.dlna.org"])
        assertEquals("npt=4.000-12.000/12.000", headers["x-seek-range"])
        assertEquals("1 npt=0-12.000", headers["x-availableseekrange"])
        assertEquals("SEC_Duration=12000;", headers["mediainfo.sec"])
        assertEquals("none", headers["accept-ranges"])
        assertTrue(headers.getValue("contentfeatures.dlna.org").startsWith("DLNA.ORG_OP=10;"))
        assertTrue(jumps.isEmpty())
        assertEquals(1_880 * 3, get(url).size)
        assertEquals(1_880 * 2, get(url, range = npt("5.5-")).size)
        assertEquals(1_880, get(url, range = npt("11.9-")).size)
        assertEquals(listOf(4_000L, 8_000L), jumps)
        assertEquals(416, head(url, npt("12-")).first)
        assertEquals(1_880 * 3, get(url, range = npt("soon-")).size)
    }

    @Test fun aStreamFromHalfwayStartsThereWhateverTheHabitOfTheTelevision() = server().use { s ->
        val jumps = AtomicInteger()
        val url = s.serve(episode(), 1, null, lengthMs = 12_000, onJumped = { jumps.incrementAndGet() }).first
        assertEquals(1_880 * 2, get(url).size)
        assertEquals(1_880 * 2, get(url, range = npt("0-")).size)
        assertEquals("npt=4.000-12.000/12.000", head(url, npt("0-")).second["timeseekrange.dlna.org"])
        assertEquals(0, jumps.get())
    }

    @Test fun timesAreThoseOfTheClockOfTheTelevision() = server().use { s ->
        val jumps = java.util.concurrent.CopyOnWriteArrayList<Long>()
        // It was given the second piece, and calls its start zero.
        val url = s.serve(episode(), 1, null, lengthMs = 12_000, clock = TvClock().apply { start(4_000); episode(1_000, 5_000) }, onJumped = { jumps += it }).first
        val headers = head(url, npt("5-")).second
        assertEquals("npt=4.000-8.000/12.000", headers["timeseekrange.dlna.org"])
        assertEquals("1 npt=0-8.000", headers["x-availableseekrange"])
        assertEquals(1_880, get(url, range = npt("5-")).size)
        assertEquals(1_880 * 2, get(url, range = npt("1-")).size)
        assertEquals(listOf(8_000L, 4_000L), jumps)
        // It cannot know that there are only eight seconds left: past them, the last piece.
        assertEquals(1_880, get(url, range = npt("11-")).size)
    }

    @Test fun withoutTheLengthEverythingIsAsBefore() = server().use { s ->
        val (status, headers) = head(s.serve(episode(), 0, null).first, npt("5-") + "getMediaInfo.sec: 1\r\n")
        assertEquals(200, status)
        assertTrue(headers.getValue("contentfeatures.dlna.org").startsWith("DLNA.ORG_OP=00;"))
        assertTrue(headers.keys.none { "seek" in it || "mediainfo" in it })
        val file = head(s.serve(file(), 0, null, lengthMs = 9_000).first, npt("5-")).second
        assertTrue(file.getValue("contentfeatures.dlna.org").startsWith("DLNA.ORG_OP=01;"))
        assertEquals("1 npt=0-9.000", file["x-availableseekrange"])
        assertFalse("timeseekrange.dlna.org" in file)
        assertTrue(" duration=\"0:00:09.050\"" in TvServer.didl("", file(), "u", null, 9_050))
        assertTrue("OP=10" in TvServer.didl("", episode(), "u", null, 9_050))
        assertFalse("duration" in TvServer.didl("", episode(), "u", null))
        assertTrue("OP=00" in TvServer.didl("", episode(), "u", null))
    }

    /** Opens the video and leaves it unread, as a television whose memory is full. */
    private fun watch(address: String, extra: String = "") = Socket().apply {
        receiveBufferSize = 1_024
        connect(InetSocketAddress(home, URI(address).port))
        getOutputStream().write("GET ${URI(address).path} HTTP/1.1\r\n$extra\r\n".toByteArray())
        getInputStream().read()
    }

    @Test fun aJumpIsNotABrokenConnection() = server().use { s ->
        val jumps = AtomicInteger()
        val again = AtomicInteger()
        val url = s.serve(episode(big = true), 0, null, onAskedAgain = { again.incrementAndGet() }, lengthMs = 12_000, onJumped = { jumps.incrementAndGet() }).first
        // It leaves, then asks.
        watch(url).close()
        until { s.cutAt != 0L }
        val second = watch(url, npt("5-"))
        until { jumps.get() == 1 }
        assertEquals(0L, s.cutAt)
        // It asks, then leaves.
        val third = watch(url, npt("9-"))
        until { jumps.get() == 2 }
        second.close()
        Thread.sleep(300)
        assertEquals(0L, s.cutAt)
        assertEquals(0L, s.brokenAt)
        assertTrue(s.sending)
        // This time it only leaves.
        third.close()
        until { s.cutAt != 0L && !s.sending }
        assertEquals(0, again.get())
    }

    @Test fun afterABreakTheSameTimeIsTheSameRequestAndAnotherOneAJump() = server().use { s ->
        val jumps = AtomicInteger()
        val again = AtomicInteger()
        val url = s.serve(episode(big = true), 0, null, onAskedAgain = { again.incrementAndGet() }, lengthMs = 12_000, onJumped = { jumps.incrementAndGet() }).first
        get(url, range = npt("0-"))
        get(url, range = npt("5-"))
        assertEquals(1, jumps.get())
        val open = watch(url, npt("5-"))
        until { jumps.get() == 2 }
        assertTrue(s.reopen(home))
        open.close()
        get(url, 503, range = npt("5-"))
        assertEquals(1, again.get())
        assertEquals(2, jumps.get())
        get(url, range = npt("9-"))
        assertEquals(3, jumps.get())
        assertEquals(0L, s.brokenAt)
        // Back to the start for real.
        get(url, range = npt("0-"))
        assertEquals(4, jumps.get())
    }

    @Test fun aTelevisionThatComesBackByItselfToTheStartHasLostTheConnection() {
        val time = AtomicLong(100)
        val jumps = AtomicInteger()
        val again = AtomicInteger()
        TvServer(home, home, now = time::get).use { s ->
            val url = s.serve(episode(big = true), 0, null, onAskedAgain = { again.incrementAndGet() }, lengthMs = 12_000, onJumped = { jumps.incrementAndGet() }).first
            get(url)
            fun leave() { watch(url, npt("5-")).close(); until { s.cutAt != 0L && !s.sending } }
            // Its remote cuts and asks in the same moment.
            leave()
            get(url, range = npt("0-"))
            assertEquals(2, jumps.get())
            s.serve(episode(big = true), 0, null, onAskedAgain = { again.incrementAndGet() }, lengthMs = 12_000, onJumped = { jumps.incrementAndGet() }).first.let { other ->
                val open = watch(other, npt("0-"))
                Thread.sleep(300)
                val half = open.getInputStream()
                repeat(9 * 1024) { half.readNBytes(1024) }
                open.close()
                until { s.cutAt != 0L && !s.sending }
                time.addAndGet(4_000)
                get(other, 503, range = npt("0-"))
            }
            assertEquals(1, again.get())
            assertEquals(2, jumps.get())
        }
    }

    @Test fun otherBytesOfAFileAreNotABrokenConnection() = server().use { s ->
        val url = s.serve(file(ByteArray(12 * 1024 * 1024)), 0, null).first
        val first = watch(url)
        val second = watch(url, "Range: bytes=1000000-\r\n")
        until { s.sending }
        first.close()
        Thread.sleep(300)
        assertEquals(0L, s.cutAt)
        second.close()
        until { s.cutAt != 0L }
        get(url, 206, range = "Range: bytes=0-9\r\n")
        assertEquals(0L, s.cutAt)
    }

    @Test fun aServerThatIsNotListeningSaysSo() {
        val s = server()
        s.close()
        org.junit.Assert.assertThrows(NotListening::class.java) { s.serve(file(), 0, null) }
    }

    @Test fun closeInterruptsTheReaderAndAllTheThreadsLeave() {
        val s = server()
        val entered = CountDownLatch(1)
        val reader = s.use {
            val url = s.serve(parts(ts()) { throw expired() }, 0, null, renew = {
                entered.countDown()
                CountDownLatch(1).await()
                null
            }).first
            val reader = thread { try { get(url) } catch (_: IOException) { } }
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            assertTrue(s.sending)
            until { s.hungry != 0L }
            reader
        }
        until { !reader.isAlive && Thread.getAllStackTraces().keys.none { it.name in setOf("tv-accept", "tv-server", "tv-ahead", "tv-piece") } }
    }

    @Test fun aDownloadTellsItsLengthToo() {
        val film = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + bytes
        val mute = DataSource.Factory { object : DataSource by source(film).createDataSource() {
            private val inner = source(film).createDataSource()
            override fun open(dataSpec: DataSpec): Long { inner.open(dataSpec); return -1 }
            override fun read(buffer: ByteArray, offset: Int, length: Int) = inner.read(buffer, offset, length)
        } }
        val media = TvMedia.open(mute, spec) { film.size.toLong() } as TvMedia.File
        assertEquals(film.size.toLong(), media.length)
        assertTrue(TvServer.dlnaFeatures(media).startsWith("DLNA.ORG_OP=01;"))
        server().use { s ->
            val url = s.serve(media, 0, null).first
            assertArrayEquals(film.takeLast(9).toByteArray(), get(url, 206, range = "Range: bytes=-9\r\n"))
        }
        // Nobody knows it: still sent, but from the start only.
        assertTrue(TvServer.dlnaFeatures(TvMedia.open(mute, spec)).startsWith("DLNA.ORG_OP=00;"))
        // The source knows better.
        assertEquals(film.size.toLong(), (TvMedia.open(source(film), spec) { 1 } as TvMedia.File).length)
    }

    @Test fun onlyTheSameVideoCanTakeOver() {
        assertTrue(file().takeOver(file()))
        assertFalse(file().takeOver(file(length = 1)))
        assertFalse(file(length = -1).takeOver(file(length = -1)))
        assertFalse(file().takeOver(file(mime = "video/webm")))
        assertFalse(file().takeOver(parts()))
        assertTrue(parts().takeOver(parts(pieces = listOf(part(50, 4_950)))))
        assertFalse(parts().takeOver(parts(pieces = listOf(part(), part()))))
        assertFalse(parts().takeOver(parts(pieces = listOf(part(51)))))
        assertFalse(parts().takeOver(parts(pieces = listOf(part(to = 5_051)))))
        assertFalse(parts().takeOver(parts(sound = listOf(part()))))
        assertFalse(parts(sound = listOf(part())).takeOver(parts(sound = listOf(part(51)))))
    }
}
