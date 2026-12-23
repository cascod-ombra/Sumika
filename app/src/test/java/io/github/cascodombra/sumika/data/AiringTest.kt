package io.github.cascodombra.sumika.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AiringTest {
    private val hour = 3_600_000L
    private val now = Instant.parse("2026-12-23T12:00:00Z").toEpochMilli()
    private val data = AiringData(at = now - hour, list = listOf(Airing(1, 5, now + hour)), asked = setOf(1, 2), finished = setOf(9))

    @Test fun `asks only what is needed`() {
        assertEquals(emptySet<Int>(), airingToAsk(data, setOf(1, 2, 9), now, force = false))
        assertEquals(setOf(3), airingToAsk(data, setOf(1, 2, 3, 9), now, force = false))
        assertEquals(setOf(1, 2), airingToAsk(data, setOf(1, 2, 9), now, force = true))
        // An episode came out, or half a day went by, or the clock went back.
        assertEquals(setOf(1, 2), airingToAsk(data, setOf(1, 2, 9), now + 2 * hour, force = false))
        assertEquals(setOf(1, 2), airingToAsk(data.copy(list = emptyList()), setOf(1, 2), now + AIRING_TTL, force = false))
        assertEquals(setOf(1, 2), airingToAsk(data, setOf(1, 2), now - 5 * hour, force = false))
        assertEquals(emptySet<Int>(), airingToAsk(AiringData(), emptySet(), now, force = true))
    }

    @Test fun `a new series does not make the others look fresh`() {
        val merged = mergeAiring(data, setOf(3), listOf(Airing(3, 1, now + 2 * hour)), setOf(3), now, whole = false)
        assertEquals(data.at, merged.at)
        assertEquals(setOf(1, 3), merged.list.map { it.anilistId }.toSet())
        assertEquals(setOf(3, 9), merged.finished)
        assertEquals(setOf(1, 2), merged.asked)
    }

    @Test fun `days follow the time zone of the phone`() {
        val late = Airing(1, 1, Instant.parse("2026-12-23T16:30:00Z").toEpochMilli())
        val early = Airing(2, 4, Instant.parse("2026-12-23T08:00:00Z").toEpochMilli())
        val rome = airingDays(listOf(late, early), now, ZoneId.of("Europe/Rome")) { it.at }
        assertEquals(listOf(LocalDate.of(2026, 12, 23) to listOf(early, late)), rome)
        // In Tokyo the same broadcast is already the day after.
        val tokyo = airingDays(listOf(late, early), now, ZoneId.of("Asia/Tokyo")) { it.at }
        assertEquals(listOf(LocalDate.of(2026, 12, 23), LocalDate.of(2026, 12, 24)), tokyo.map { it.first })
        assertEquals(listOf(late), airingDays(listOf(late, early), now, ZoneId.of("Europe/Rome"), airedToo = false) { it.at }.flatMap { it.second })
        // Broadcast yesterday: gone.
        assertEquals(emptyList<Any>(), airingDays(listOf(early), now + 24 * hour, ZoneId.of("Europe/Rome")) { it.at })
    }

    @Test fun `reads an answer with and without dates`() {
        val answer = """{"m":{"media":[{"id":21,"status":"RELEASING","nextAiringEpisode":{"airingAt":1000,"episode":8}},
            {"id":1,"status":"FINISHED","nextAiringEpisode":null},{"id":4,"status":"HIATUS","nextAiringEpisode":null},null]},
            "s":{"airingSchedules":[{"mediaId":21,"airingAt":400,"episode":7},{"mediaId":1,"airingAt":500,"episode":12}]}}"""
        val (list, finished) = parseAiring(Json.parseToJsonElement(answer).jsonObject)
        assertEquals(setOf(Airing(21, 7, 400_000), Airing(1, 12, 500_000), Airing(21, 8, 1_000_000)), list.toSet())
        assertEquals(setOf(1), finished)
    }

    @Test fun `drops only what sites add to a title`() {
        assertEquals("One Piece", plainTitle("One Piece (ITA)"))
        assertEquals("One Piece", plainTitle("One Piece Sub ITA"))
        assertEquals("One Piece", plainTitle("One Piece [Sub-ITA]"))
        assertEquals("Oshi no Ko (2023)", plainTitle("Oshi no Ko (2023)"))
        assertEquals("Das Sub", plainTitle("Das Sub"))
        assertEquals("(Dub)", plainTitle("(Dub)"))
    }
}
