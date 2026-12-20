package io.github.cascodombra.sumika.anime

import androidx.media3.common.MimeTypes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimePlaybackPolicyTest {
    @Test
    fun inferMimeHintAvoidsProbingKnownExtensionsAndLocalSchemes() {
        val hls = inferMimeHint("https://cdn.example.com/path/master.m3u8?token=1#frag")
        assertEquals(MimeTypes.APPLICATION_M3U8, hls.mime)
        assertTrue(hls.adaptive)
        assertFalse(hls.needsProbe)

        val dash = inferMimeHint("https://cdn.example.com/path/manifest.MPD?t=2")
        assertEquals(MimeTypes.APPLICATION_MPD, dash.mime)
        assertTrue(dash.adaptive)
        assertFalse(dash.needsProbe)

        val dashNested = inferMimeHint("https://cdn.example.com/manifest.mpd/playlist")
        assertEquals(MimeTypes.APPLICATION_MPD, dashNested.mime)
        assertTrue(dashNested.adaptive)
        assertFalse(dashNested.needsProbe)

        listOf(
            "https://cdn.example.com/ep1.mp4",
            "https://cdn.example.com/ep1.mkv?sig=abc",
            "https://cdn.example.com/ep1.webm#t=10",
            "https://cdn.example.com/ep1.m4v",
            "https://cdn.example.com/audio.m4a",
            "file:///storage/emulated/0/video",
            "content://media/external/video/1",
            "data:text/vtt;base64,V0VCVlRU",
            "",
        ).forEach { url ->
            val hint = inferMimeHint(url)
            assertNull("Expected null mime for $url", hint.mime)
            assertFalse("Expected non-adaptive for $url", hint.adaptive)
            assertFalse("Expected no probe for $url", hint.needsProbe)
        }

        val unknown = inferMimeHint("https://stream.example.com/playlist/123?token=abc")
        assertNull(unknown.mime)
        assertFalse(unknown.adaptive)
        assertTrue(unknown.needsProbe)

        val noExtWithMp4InQuery = inferMimeHint("https://stream.example.com/watch?file=ep1.mp4")
        assertTrue(noExtWithMp4InQuery.needsProbe)
    }

    @Test
    fun selectInitialVideoIndexHonoursPreferredFlagWithoutProbing() {
        assertEquals(0, selectInitialVideoIndex(emptyList()))
        assertEquals(0, selectInitialVideoIndex(listOf(false, false, false)))
        assertEquals(2, selectInitialVideoIndex(listOf(false, false, true, true)))
        assertEquals(0, selectInitialVideoIndex(listOf(true, false)))
    }

    @Test
    fun shouldPrefetchNextEpisodeAt85PercentOrLast90Seconds() {
        assertFalse(shouldPrefetchNextEpisode(0L, 1_440_000L))
        assertFalse(shouldPrefetchNextEpisode(100_000L, 0L))
        // 24-minute episode: 85% = 1,224s, last 90s = 1,350s.
        assertFalse(shouldPrefetchNextEpisode(600_000L, 1_440_000L))
        assertTrue(shouldPrefetchNextEpisode(1_224_000L, 1_440_000L))
        // 10-minute episode: last 90s = 510s (equals 85%).
        assertFalse(shouldPrefetchNextEpisode(500_000L, 600_000L))
        assertTrue(shouldPrefetchNextEpisode(510_000L, 600_000L))
        // 2-minute episode: last 90s starts at 30s (before 85% = 102s).
        assertFalse(shouldPrefetchNextEpisode(20_000L, 120_000L))
        assertTrue(shouldPrefetchNextEpisode(35_000L, 120_000L))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun videoListCacheDeduplicatesExpiresEvictsAndDropsFailures() {
        var now = 1_000L
        val cache = VideoListCache<String>(maxEntries = 2, ttlMs = 500L, clock = { now })

        val first = CompletableDeferred<String>()
        val (d1, c1) = cache.getOrPut(1L) { first }
        val (d2, c2) = cache.getOrPut(1L) { CompletableDeferred("other") }
        assertTrue(c1)
        assertFalse(c2)
        assertSame(d1, d2)

        // Advance past TTL: entry expires and a fresh deferred is created.
        now = 1_600L
        val fresh = CompletableDeferred("v2")
        val (d3, c3) = cache.getOrPut(1L) { fresh }
        assertTrue(c3)
        assertSame(fresh, d3)

        // Failed entry is replaced automatically on next lookup.
        val failed = CompletableDeferred<String>().apply { completeExceptionally(IllegalStateException("boom")) }
        cache.getOrPut(2L) { failed }
        val recovered = CompletableDeferred("ok")
        val (d4, c4) = cache.getOrPut(2L) { recovered }
        assertTrue(c4)
        assertSame(recovered, d4)

        // Access ep 1 so ep 2 is least-recently-used; inserting ep 3 evicts ep 2.
        cache.getOrPut(1L) { CompletableDeferred("unused") }
        val ep3 = CompletableDeferred("v3")
        cache.getOrPut(3L) { ep3 }
        val (_, readded2) = cache.getOrPut(2L) { CompletableDeferred("re2") }
        assertTrue(readded2)

        // removeIfSame only removes the matching deferred instance.
        val other = CompletableDeferred("other")
        cache.removeIfSame(3L, other)
        val (stillEp3, recreated3) = cache.getOrPut(3L) { CompletableDeferred("nope") }
        assertFalse(recreated3)
        assertSame(ep3, stillEp3)

        // clear returns all entries and empties cache.
        assertEquals(2, cache.clear().size)
        val (_, afterClear) = cache.getOrPut(3L) { CompletableDeferred("fresh3") }
        assertTrue(afterClear)
    }
}
