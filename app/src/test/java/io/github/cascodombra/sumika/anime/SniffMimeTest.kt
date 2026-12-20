package io.github.cascodombra.sumika.anime

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SniffMimeTest {
    @Test
    fun hlsByBodyOrType() {
        assertEquals(MimeTypes.APPLICATION_M3U8, AnimeEngine.sniffMime("text/plain", "#EXTM3U\n#EXT-X-VERSION:3"))
        assertEquals(MimeTypes.APPLICATION_M3U8, AnimeEngine.sniffMime("application/vnd.apple.mpegurl", ""))
        assertEquals(MimeTypes.APPLICATION_M3U8, AnimeEngine.sniffMime(null, "\uFEFF\n#EXTM3U"))
    }

    @Test
    fun dashAndPlainFiles() {
        assertEquals(MimeTypes.APPLICATION_MPD, AnimeEngine.sniffMime("application/dash+xml", ""))
        assertEquals(MimeTypes.APPLICATION_MPD, AnimeEngine.sniffMime("text/xml", "<?xml version=\"1.0\"?><MPD xmlns="))
        assertNull(AnimeEngine.sniffMime("video/mp4", "\u0000\u0000\u0000 ftypisom"))
        assertNull(AnimeEngine.sniffMime(null, ""))
    }

    @Test
    fun urlWithExtensionNeedsNoProbe() {
        assertEquals(MimeTypes.APPLICATION_M3U8, AnimeEngine.videoMime("https://x/a/master.m3u8?t=1"))
        assertNull(AnimeEngine.videoMime("https://vixcloud.co/playlist/123?token=abc"))
    }
}
