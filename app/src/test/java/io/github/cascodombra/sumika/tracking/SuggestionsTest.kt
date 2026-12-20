package io.github.cascodombra.sumika.tracking

import io.github.cascodombra.sumika.data.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class SuggestionsTest {
    private fun title(id: Int, topic: String = "Action") =
        Recommendation(id, id + 100, "Series $id", null, setOf(topic))
    private fun interest(id: Int, done: Boolean = false) =
        Interest(id, id + 100, "Series $id", "Action", done, 1, 0)
    private val pool = Catalogue(listOf(title(3)), listOf(title(1), title(2)))

    @Test fun mergeTrackingListsByMappedId() {
        val local = interest(1)
        val remote = local.copy(anilistId = null, title = "Alias", finished = true, score = 75)
        assertEquals(listOf(local.copy(finished = true, score = 75)), mergeInterests(listOf(local, remote)))
    }

    @Test fun personalListPaginationAndStatuses() {
        val mal = """{"data":[{"node":{"id":15,"title":"Example","genres":[{"name":"Drama"}]},
            "list_status":{"status":"dropped","score":4,"num_episodes_watched":2}}],
            "paging":{"next":"next"}}"""
        val (entries, more) = parseListPage(Service.MAL, mal)
        assertTrue(more)
        assertEquals(40, entries.single().score)
        assertFalse(entries.single().finished)
        val ani = """{"Page":{"pageInfo":{"hasNextPage":false},"mediaList":[{"status":"COMPLETED","score":92,
            "media":{"id":1,"idMal":2,"title":{"userPreferred":"Example"}}}]}}"""
        val (seen, again) = parseListPage(Service.ANILIST, ani)
        assertFalse(again)
        assertEquals(92, seen.single().score)
        assertTrue(seen.single().finished)
    }

    @Test fun noHistoryOrAccount() {
        assertEquals(3, suggest(emptyList(), emptyList(), emptyList(), pool).recommended.size)
    }

    @Test fun sharedResultsNeverLeaveAnEmptyRow() {
        val history = listOf(interest(4))
        val row = listOf(Related(emptySet(), listOf(title(1))))
        val result = suggest(history, history, row, Catalogue(emptyList(), emptyList()))
        assertEquals(result.because, result.recommended)
        assertEquals(1, result.recommended.size)
    }

    @Test fun excludeOnlyFinishedByEitherId() {
        val history = listOf(interest(1), interest(2, true).copy(anilistId = null), interest(3, true))
        val result = suggest(history, history, listOf(Related(emptySet(), pool.popular)), pool)
        assertEquals(listOf(title(1)), result.recommended)
        assertEquals(listOf(title(1)), result.because)
        assertTrue(result.trending.isEmpty())
    }

    @Test fun genresAndScoresInfluenceOrder() {
        val items = Catalogue(emptyList(), listOf(title(7, "Drama"), title(8)))
        fun first(score: Int) = suggest(listOf(interest(1).copy(score = score)), emptyList(), emptyList(), items)
            .recommended.first().anilistId
        assertEquals(8, first(0))
        assertEquals(7, first(10))
    }

    @Test fun differentMediaAndSpoilersStayOut() {
        val entry = Json.parseToJsonElement("""{"id":1,"type":"ANIME","title":{"english":null,"romaji":"Example"},
            "tags":[{"name":"Magic","rank":80},{"name":"Secret","rank":95,"isMediaSpoiler":true}]}""").jsonObject
        assertNull(entry.card("MANGA"))
        assertEquals(setOf("Magic"), entry.card("ANIME")?.topics)
    }
}
