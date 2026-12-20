package io.github.cascodombra.sumika.anime

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/** A part of an episode: opening, ending, recap… Times in milliseconds. */
data class Segment(val startMs: Long, val endMs: Long, val type: ChapterType, val name: String) {
    /** Whether the player offers to skip it. */
    val skippable get() = type != ChapterType.Other

    fun contains(ms: Long) = ms in startMs until endMs
}

fun List<TimeStamp>.toSegments(): List<Segment> =
    mapNotNull { t ->
        val s = (t.start * 1000).toLong()
        val e = (t.end * 1000).toLong()
        if (e > s && s >= 0) Segment(s, e, t.type, t.name) else null
    }.sortedBy { it.startMs }

/**
 * Opening/ending/recap times from AniSkip, a free community database keyed by MyAnimeList id.
 * Only the MAL id, the episode number and the episode length are sent.
 */
class AniSkipClient(private val http: () -> OkHttpClient) {
    suspend fun find(malId: Int, episode: Int, lengthMs: Long): List<Segment> = withContext(Dispatchers.IO) {
        if (malId <= 0 || episode <= 0 || lengthMs <= 0) return@withContext emptyList()
        val url = "https://api.aniskip.com/v2/skip-times/$malId/$episode?types[]=op&types[]=ed&types[]=mixed-op" +
            "&types[]=mixed-ed&types[]=recap&episodeLength=${lengthMs / 1000}"
        runCatching {
            http().newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) return@use emptyList()
                parse(r.body.string())
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        internal fun parse(body: String): List<Segment> {
            val root = Json.parseToJsonElement(body).jsonObject
            if (root["found"]?.jsonPrimitive?.content != "true") return emptyList()
            return root["results"]?.jsonArray.orEmpty().mapNotNull { el ->
                val o = el.jsonObject
                val interval = o["interval"]?.jsonObject ?: return@mapNotNull null
                val s = interval["startTime"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val e = interval["endTime"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val type = when (o["skipType"]?.jsonPrimitive?.content) {
                    "op" -> ChapterType.Opening
                    "ed" -> ChapterType.Ending
                    "mixed-op" -> ChapterType.MixedOp
                    "mixed-ed" -> ChapterType.Ending
                    "recap" -> ChapterType.Recap
                    else -> ChapterType.Other
                }
                if (e > s) Segment((s * 1000).toLong(), (e * 1000).toLong(), type, "") else null
            }.sortedBy { it.startMs }
        }
    }
}
