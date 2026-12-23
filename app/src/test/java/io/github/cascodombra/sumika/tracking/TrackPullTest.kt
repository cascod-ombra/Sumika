package io.github.cascodombra.sumika.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackPullTest {
    @Test fun `only forward and only once`() {
        assertEquals(-1 to 12, numbersToMark(-1, 12))
        assertEquals(12 to 15, numbersToMark(12, 15))
        assertNull(numbersToMark(12, 12))
        assertNull(numbersToMark(12, 3))
        assertNull(numbersToMark(-1, 0))
        // Chapter 0 belongs to the first ones even when the account was seen at zero before.
        assertEquals(-1 to 2, numbersToMark(0, 2))
    }

    @Test fun `reads an AniList page`() {
        val page = """{"Page":{"mediaList":[{"progress":7,"status":"CURRENT","media":{"id":21}},{"progress":null,"status":"PLANNING","media":{"id":5}},{"progress":3,"media":null}]}}"""
        assertEquals(mapOf(21 to RemoteProgress(7, "CURRENT"), 5 to RemoteProgress(0, "PLANNING")), parseAniListProgress(page))
    }

    @Test fun `reads a MyAnimeList page of either kind`() {
        val manga = """{"data":[{"node":{"id":2},"list_status":{"status":"reading","num_chapters_read":40,"updated_at":"2026-12-20T10:00:00+00:00"}},
            {"node":{"id":3},"list_status":{"status":"completed","num_chapters_read":9,"updated_at":"2026-12-19T10:00:00+00:00"}}],"paging":{"next":"https://x"}}"""
        val page = parseMalProgress(manga, "manga")
        assertEquals(RemoteProgress(40, "reading"), page.entries[2])
        assertEquals(java.time.Instant.parse("2026-12-19T10:00:00Z").toEpochMilli(), page.oldest)
        assertTrue(page.more)
        val anime = parseMalProgress("""{"data":[{"node":{"id":2},"list_status":{"status":"watching","num_episodes_watched":4}}],"paging":{}}""", "anime")
        assertEquals(4, anime.entries.getValue(2).progress)
        // Without dates nothing tells that the rest is old.
        assertEquals(Long.MAX_VALUE, anime.oldest)
        assertFalse(anime.more)
    }
}
