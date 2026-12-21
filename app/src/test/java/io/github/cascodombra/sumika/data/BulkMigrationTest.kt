package io.github.cascodombra.sumika.data

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BulkMigrationTest {

    @Test
    fun matchKeyIgnoresTagsAccentsCaseAndPunctuation() {
        assertEquals("ao ashi", matchKey("Ao-Ashi! (ITA)"))
        assertEquals("pokemon", matchKey("Pokémon [SUB ITA]"))
        assertEquals("one piece", matchKey("  ONE   PIECE "))
    }

    @Test
    fun similarityIsOneForSameKeyAndLowForOtherSeries() {
        assertEquals(1.0, titleSimilarity("Ao Ashi", "AoAshi"), 0.0)
        assertEquals(1.0, titleSimilarity("Blue Lock (ITA)", "blue lock"), 0.0)
        assertTrue(titleSimilarity("Blue Lock", "Blue Lock: Episode Nagi") < MATCH_THRESHOLD)
        assertTrue(titleSimilarity("Naruto", "Boruto") < MATCH_THRESHOLD)
        assertEquals(0.0, titleSimilarity("", "Naruto"), 0.0)
        assertEquals(0.0, titleSimilarity("!!!", "???"), 0.0)
    }

    @Test
    fun smallTypoStillMatches() {
        assertTrue(titleSimilarity("Kaguya-sama wa Kokurasetai", "Kaguya sama wa Kokuraseta") >= MATCH_THRESHOLD)
    }

    @Test
    fun duplicateNumbersFromSeveralGroupsCountOnce() {
        assertEquals(3, distinctChapterCount(listOf(1f, 1f, 2f, 2f, 3f)))
        assertEquals(4, distinctChapterCount(listOf(1f, 2f, -1f, -1f)))
        assertEquals(0, distinctChapterCount(emptyList()))
        assertEquals(2, distinctChapterCount(listOf(10.5f, 10.5f, 11f)))
    }

    @Test
    fun closeResultsKeepsBestTitlesOnly() {
        val titles = listOf("Blue Lock: Episode Nagi", "Blue Lock", "BLUE LOCK (ITA)", "Blue Exorcist")
        assertEquals(listOf(1, 2), closeResults("Blue Lock", titles))
        assertEquals(emptyList<Int>(), closeResults("Vinland Saga", titles))
    }

    private fun c(src: String, idx: Int, count: Int, sim: Double = 1.0) = MatchCandidate(src, idx, "$src-r", "t", sim, count)

    @Test
    fun mostChaptersPicksBiggestAndSkipsEmpty() {
        val list = listOf(c("a", 0, 10), c("b", 1, 0), c("c", 2, 25), c("d", 3, 25, sim = 0.9))
        assertEquals("c", pickMatch(list, BulkPick.MOST_CHAPTERS)!!.source)
    }

    @Test
    fun firstSourceFollowsUserOrderButSkipsEmpty() {
        val list = listOf(c("a", 0, 0), c("b", 1, 3), c("c", 2, 99))
        assertEquals("b", pickMatch(list, BulkPick.FIRST_SOURCE)!!.source)
    }

    @Test
    fun noUsableCandidateGivesNull() {
        assertNull(pickMatch(listOf(c("a", 0, 0)), BulkPick.MOST_CHAPTERS))
        assertNull(pickMatch(listOf(c("a", 0, 5, sim = 0.5)), BulkPick.MOST_CHAPTERS))
        assertNull(pickMatch(emptyList<MatchCandidate<String, String>>(), BulkPick.FIRST_SOURCE))
    }

    /** Fake sources: name -> (result title -> chapter count); "broken" throws on search. */
    private val catalogue = mapOf(
        "s1" to mapOf("Blue Lock" to 120, "Blue Lock: Episode Nagi" to 20),
        "s2" to mapOf("BLUE LOCK (ITA)" to 290),
        "s3" to mapOf("Blue Lock" to 0),
        "broken" to emptyMap(),
    )
    private val searched = mutableListOf<String>()

    private fun find(sources: List<String>, mode: BulkPick) = runBlocking {
        findMigrationTarget(
            title = "Blue Lock (ENG)",
            sources = sources,
            mode = mode,
            limit = Semaphore(2),
            search = { s, q ->
                synchronized(searched) { searched += s }
                if (s == "broken") throw IOException("offline")
                assertEquals("Blue Lock", q)
                catalogue.getValue(s).keys.toList()
            },
            resultTitle = { it },
            chapterCount = { s, t -> catalogue.getValue(s).getValue(t) },
        )
    }

    @Test
    fun mostChaptersSearchesAllAndCountsFailures() {
        val r = find(listOf("s1", "broken", "s2", "s3"), BulkPick.MOST_CHAPTERS)
        assertEquals("s2", r.best!!.source)
        assertEquals(290, r.best!!.count)
        assertEquals(1, r.failedSources)
        assertEquals(setOf("s1", "broken", "s2", "s3"), searched.toSet())
        // The spin-off is never a candidate.
        assertTrue(r.candidates.none { it.result == "Blue Lock: Episode Nagi" })
    }

    @Test
    fun firstSourceStopsAtFirstHitAndSkipsEmptyAndBroken() {
        val r = find(listOf("broken", "s3", "s1", "s2"), BulkPick.FIRST_SOURCE)
        assertEquals("s1", r.best!!.source)
        assertEquals(listOf("broken", "s3", "s1"), searched)
        assertEquals(1, r.failedSources)
    }

    @Test
    fun nothingFoundWhenNoSourceHasIt() {
        val r = find(listOf("s3", "broken"), BulkPick.MOST_CHAPTERS)
        assertNull(r.best)
        assertEquals(1, r.failedSources)
    }
}
