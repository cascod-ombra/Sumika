package io.github.cascodombra.sumika.data

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BulkMigrationTest {

    @Test fun anotherSeasonIsAnotherSeries() {
        for ((a, b) in listOf(
            "Black Clover" to "Black Clover 2", "The Apothecary Diaries 2" to "The Apothecary Diaries 3", "Overlord II" to "Overlord III",
            "Black Clover" to "Black Clover (Season 2)", "Black Clover (2)" to "Black Clover", "Mushishi S1" to "Mushishi S2",
            "Fruits Basket (2001)" to "Fruits Basket (2019)", "Rurouni Kenshin" to "Rurouni Kenshin 2023", "Is It Wrong to Pick Up Girls V" to "Is It Wrong to Pick Up Girls",
            "Black Clover" to "Black Clover (2nd Season) [ITA]", "Mob Psycho 100" to "Mob Psycho 100 II", "Blade Runner" to "Blade Runner 2049",
            "Mushoku Tensei (Part 2)" to "Mushoku Tensei (Season 2)", "Attack on Titan (S3 Part 1)" to "Attack on Titan (S3 Part 2)", "Dragon Ball" to "Dragon Ball Z", "86 Part 2" to "86 Season 2",
            "SPY×FAMILY (第2期)" to "SPY×FAMILY", "進撃の巨人 第2期" to "進撃の巨人 第3期", "86 (Part 2)" to "86", "Re:Zero (Second Season)" to "Re:Zero",
        )) assertEquals("$a / $b", 0.0, titleSimilarity(a, b), 0.0)
        for ((a, b) in listOf(
            "Overlord II" to "Overlord 2", "Hunter x Hunter" to "Hunter X Hunter", "Blue Lock [1080p]" to "Blue Lock", "Fruits Basket (2019)" to "Fruits Basket",
            "Kaiju No. 8" to "Kaiju No.08", "Black Clover (Season 2)" to "Black Clover (Season 2)", "Spy x Family [SUB ITA]" to "Spy x Family",
            "Black Clover (Season 1)" to "Black Clover", "Black Clover S1" to "Black Clover", "One Piece [VI]" to "One Piece", "One Piece [4K]" to "One Piece",
            "Saving 80,000 Gold in Another World" to "Saving 80000 Gold in Another World", "Rurouni Kenshin (2023) (ITA)" to "Rurouni Kenshin (2023)",
            "Rurouni Kenshin 2023" to "Rurouni Kenshin (2023)", "86" to "86 (ITA)", "Overlord (II)" to "Overlord II", "Overlord V" to "Overlord 5",
            "Overlord (Season 2)" to "Overlord Season 2", "Overlord II" to "Overlord Season 2", "Overlord S02" to "Overlord 2", "Vinland Saga 2nd Season" to "Vinland Saga Season 2",
            "Vinland Saga 2" to "Vinland Saga 2ª stagione", "進撃の巨人 第２期" to "進撃の巨人 第2期", "Attack on Titan (Season 3) (Part 2)" to "Attack on Titan Season 3 Part 2",
            "Attack on Titan (S3 Part 1)" to "Attack on Titan Season 3", "DragonBall Z" to "Dragon Ball Z", "86 (Part 2)" to "86 Part 2", "Ranma 1/2" to "Ranma ½", "86 2nd Season" to "86 (Season 2)", "86 Season 1" to "86", "86 Part 2" to "86 2nd Part", "Dragon Ball Z S2" to "Dragon Ball Z Season 2",
            "Re:Zero (Season 2)" to "Re:Zero Second Season", "Naruto" + " [ITA]".repeat(50) to "Naruto" + " [ITA]".repeat(50), "1984" to "1984", "(2)" to "(2)",
        )) assertTrue("$a / $b", titleSimilarity(a, b) >= MATCH_THRESHOLD)
        assertTrue(titleSimilarity("Dragon Ball Z Season 2", "Dragon Ball Season 2") < MATCH_THRESHOLD)
        assertEquals(listOf(1), closeResults("Black Clover", listOf("Black Clover 2", "Black Clover")))
    }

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
