package io.github.cascodombra.sumika.anime.tv

import java.io.IOException
import java.net.InetAddress
import java.net.URI
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TvProtocolTest {
    private val here = InetAddress.getByName("192.168.1.20")
    private val location = URI("http://192.168.1.20:9197/dmr")

    private fun description(control: String, extra: String = "") = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0">$extra<device>
        <friendlyName>[TV] Salotto &amp; co</friendlyName><manufacturer>Samsung Electronics</manufacturer><UDN>uuid:1</UDN><serviceList>
        <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/upnp/control/RenderingControl1</controlURL></service>
        <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>$control</controlURL></service>
        </serviceList></device></root>"""

    @Test fun readsASamsungDescription() {
        val tv = TvFinder.describe(description("/upnp/control/AVTransport1"), location, here)!!
        assertEquals("[TV] Salotto & co", tv.name)
        assertTrue(tv.samsung)
        assertEquals("http://192.168.1.20:9197/upnp/control/AVTransport1", tv.avTransport.toString())
        assertEquals("http://192.168.1.20:9197/upnp/control/RenderingControl1", tv.rendering.toString())
    }

    @Test fun commandsNeverGoToAnotherMachine() {
        assertNull(TvFinder.describe(description("http://10.0.0.1/admin"), location, here))
        assertEquals("192.168.1.20", TvFinder.describe(description("control", "<URLBase>http://10.0.0.1/</URLBase>"), location, here)!!.avTransport.host)
    }

    @Test fun refusesDocumentTypes() {
        assertThrows(IOException::class.java) { parseXml("<!DOCTYPE a [<!ENTITY x \"y\">]><a>&x;</a>") }
        assertThrows(IOException::class.java) { parseXml("not xml") }
    }

    @Test fun findsTheLocation() {
        assertEquals(location, TvFinder.locationOf("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.20:9197/dmr\r\nST: x\r\n\r\n"))
        assertNull(TvFinder.locationOf("HTTP/1.1 200 OK\r\n\r\n"))
        assertNull(TvFinder.locationOf("Location: file:///etc/passwd\r\n"))
        assertNull(TvFinder.locationOf("Location: http://bad host/\r\n"))
    }

    @Test fun times() {
        assertEquals("0:00:00", dlnaTime(-5))
        assertEquals("1:02:03", dlnaTime(3_723_900))
        assertEquals(3_723_000L, parseDlnaTime("1:02:03"))
        assertEquals(3_500L, parseDlnaTime("00:00:03.500"))
        assertNull(parseDlnaTime("NOT_IMPLEMENTED"))
        assertNull(parseDlnaTime(""))
    }

    @Test fun readsAnswersOfEveryKind() {
        fun read(s: String) = TvHttp.readAnswer(s.byteInputStream())
        assertEquals(200 to "hello", read("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhelloJUNK"))
        assertEquals(200 to "hello", read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nhel\r\n2;x=1\r\nlo\r\n0\r\n\r\n"))
        assertEquals(500 to "until the end", read("HTTP/1.0 500 Error\n\nuntil the end"))
        assertEquals(200 to "x", read("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 1\r\n\r\nx"))
        assertThrows(IOException::class.java) { read("HTTP/1.1 200 OK\r\nContent-Length: 50\r\n\r\nshort") }
        assertThrows(IOException::class.java) { read("") }
        assertThrows(IOException::class.java) { read("HTTP/1.1 200 OK\r\n\r\n" + "x".repeat(600_000)) }
    }

    @Test fun ranges() {
        assertNull(TvServer.parseRange(null, 100))
        assertNull(TvServer.parseRange("bytes=0-1,5-6", 100))
        assertEquals(0L..99L, TvServer.parseRange("bytes=0-", 100))
        assertEquals(10L..19L, TvServer.parseRange("bytes=10-19", 100))
        assertEquals(90L..99L, TvServer.parseRange("bytes=90-500", 100))
        assertEquals(95L..99L, TvServer.parseRange("bytes=-5", 100))
        assertTrue(TvServer.parseRange("bytes=100-", 100)!!.isEmpty())
        assertTrue(TvServer.parseRange("bytes=9-3", 100)!!.isEmpty())
    }

    private fun at(base: Long) = TvClock().apply { start(base) }

    @Test fun positionInAStreamThatStartsHalfway() {
        // Counted from its own start, and by the times inside it.
        assertEquals(605_000L, at(600_000).episode(5_000, 604_000))
        assertEquals(605_000L, at(600_000).episode(605_000, 604_000))
        assertEquals(5_000L, at(0).episode(5_000, 4_000))
    }

    @Test fun theClockOfAStreamDoesNotChangeAfterASilence() {
        val own = at(300_000)
        assertEquals(302_000L, own.episode(2_000, 302_500))
        // Three minutes went by unheard, and what was expected stood still.
        assertEquals(482_000L, own.episode(182_000, 317_000))
        val whole = at(300_000)
        assertEquals(300_000L, whole.episode(0, 301_000))
        assertEquals(302_000L, whole.episode(302_000, 302_500))
        assertEquals(700_000L, whole.episode(700_000, 320_000))
        whole.start(300_000)
        assertEquals(302_000L, whole.episode(2_000, 302_500))
    }

    @Test fun stoppedIsNotAlwaysTheEnd() {
        assertTrue(TvPlayer.nearEnd(1_430_000, 1_440_000))
        assertFalse(TvPlayer.nearEnd(700_000, 1_440_000))
        assertFalse(TvPlayer.nearEnd(700_000, 0))
    }

    @Test fun recognisesFiles() {
        assertEquals("video/mp4", TvMedia.fileMime(byteArrayOf(0, 0, 0, 24) + "ftypisom0000".toByteArray()))
        assertEquals("video/x-matroska", TvMedia.fileMime(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + "..matroska".toByteArray()))
        assertNull(TvMedia.fileMime("<!doctype html>".toByteArray()))
        assertNull(TvMedia.fileMime(ByteArray(0)))
    }

    @Test fun findsThePacketsBehindAFakePicture() {
        val ts = ByteArray(188 * 4) { if (it % 188 == 0) 0x47 else 1 }
        assertEquals(0, TvMedia.tsStart(ts))
        assertEquals(70, TvMedia.tsStart(ByteArray(70) { 9 } + ts))
        assertEquals(-1, TvMedia.tsStart(ByteArray(1000)))
        assertEquals(-1, TvMedia.tsStart(ByteArray(10)))
    }

    @Test fun decryptsWithShortAndLongNumbers() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16).also { it[15] = 7 }
        val secret = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv)); doFinal("video".toByteArray())
        }
        assertArrayEquals("video".toByteArray(), TvMedia.decrypt(secret, key, "7"))
        assertArrayEquals("video".toByteArray(), TvMedia.decrypt(secret, key, "0x00000000000000000000000000000007"))
    }
}
