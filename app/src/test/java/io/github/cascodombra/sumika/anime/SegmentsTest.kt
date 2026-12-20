package io.github.cascodombra.sumika.anime

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentsTest {
    @Test
    fun parsesAniSkipAnswer() {
        // Shape of a real answer (Death Note, episode 1).
        val body = """{"found":true,"results":[{"interval":{"startTime":8.634,"endTime":98.634},"skipType":"op",""" +
            """"skipId":"x","episodeLength":1383.8},{"interval":{"startTime":1300.0,"endTime":1380.5},"skipType":"mixed-ed",""" +
            """"skipId":"y","episodeLength":1383.8}],"message":"ok","statusCode":200}"""
        val s = AniSkipClient.parse(body)
        assertEquals(2, s.size)
        assertEquals(Segment(8634, 98634, ChapterType.Opening, ""), s[0])
        assertEquals(ChapterType.Ending, s[1].type)
        assertEquals(1_380_500L, s[1].endMs)
    }

    @Test
    fun notFoundAndBadIntervalsGiveNothing() {
        assertTrue(AniSkipClient.parse("""{"found":false,"results":[]}""").isEmpty())
        val bad = """{"found":true,"results":[{"interval":{"startTime":50,"endTime":10},"skipType":"op"}]}"""
        assertTrue(AniSkipClient.parse(bad).isEmpty())
    }

    @Test
    fun timestampsBecomeSortedSegments() {
        val s = listOf(
            TimeStamp(1300.0, 1390.0, "ED", ChapterType.Ending),
            TimeStamp(0.0, 90.0, "OP", ChapterType.Opening),
            TimeStamp(5.0, 5.0, "empty"),
        ).toSegments()
        assertEquals(listOf(0L, 1_300_000L), s.map { it.startMs })
        assertTrue(s[0].contains(45_000))
        assertFalse(s[0].contains(90_000))
        assertTrue(s[0].skippable)
        assertFalse(Segment(0, 1, ChapterType.Other, "Part A").skippable)
    }
}
