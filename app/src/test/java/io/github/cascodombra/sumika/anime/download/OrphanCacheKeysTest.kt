package io.github.cascodombra.sumika.anime.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrphanCacheKeysTest {
    @Test
    fun extractsExactEpisodeIdFromPrefixedCacheKey() {
        assertEquals(1L, cacheKeyEpisodeId("ep1|https://cdn.example.com/seg.m4s"))
        assertEquals(42L, cacheKeyEpisodeId("ep42|custom-key"))
        assertEquals(0L, cacheKeyEpisodeId("ep0|foo"))

        assertNull(cacheKeyEpisodeId("https://dash.akamaized.net/akamai/bbb_30fps/segment_1.m4s"))
        assertNull(cacheKeyEpisodeId("ep|missing-id"))
        assertNull(cacheKeyEpisodeId("epabc|non-numeric"))
        assertNull(cacheKeyEpisodeId("ep01|leading-zero"))
        assertNull(cacheKeyEpisodeId("ep+1|plus-sign"))
        assertNull(cacheKeyEpisodeId("ep1-no-delimiter"))
    }

    @Test
    fun removesUnprefixedUnknownAndMalformedKeysWhileKeepingValidEpisodes() {
        val keys = listOf(
            "https://dash.akamaized.net/akamai/bbb_30fps/seg1.m4s",
            "ep1|https://cdn.example.com/shared.mp4",
            "ep12|https://cdn.example.com/shared.mp4",
            "ep2|https://cdn.example.com/queued.m3u8",
            "ep99|https://cdn.example.com/deleted.mp4",
            "ep|malformed",
            "ep01|non-canonical",
        )
        val validIds = setOf(1L, 2L) // 1 completed, 2 queued

        val orphans = findOrphanCacheKeys(keys, validIds)
        assertEquals(
            listOf(
                "https://dash.akamaized.net/akamai/bbb_30fps/seg1.m4s",
                "ep12|https://cdn.example.com/shared.mp4",
                "ep99|https://cdn.example.com/deleted.mp4",
                "ep|malformed",
                "ep01|non-canonical",
            ),
            orphans,
        )
    }

    @Test
    fun removesAllKeysWhenNoEpisodesAreCompletedOrQueued() {
        val keys = listOf("legacy-key", "ep1|seg.ts", "ep2|seg.ts")
        assertEquals(keys, findOrphanCacheKeys(keys, emptySet()))
    }
}
