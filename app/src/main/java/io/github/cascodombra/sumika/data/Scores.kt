package io.github.cascodombra.sumika.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.Normalizer

/** Voti pubblici di una serie. [anilistScore] 0–100, [malScore] 0–10. */
data class Scores(
    val anilistId: Int,
    val malId: Int?,
    val anilistScore: Int?,
    val malScore: Double?,
    /** Il voto MAL c'è ma non si è potuto leggere (Jikan irraggiungibile): si riprova presto. */
    val malFailed: Boolean = false,
)

/** Match exact title aliases on AniList, then look up the public MAL mean by its mapped ID. */
class ScoreClient(private val http: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun find(title: String, type: String = "MANGA"): Scores? = withContext(Dispatchers.IO) {
        val media = searchAniList(title, type) ?: return@withContext null
        val anilistId = media["id"]?.jsonPrimitive?.intOrNull ?: return@withContext null
        val malId = media["idMal"]?.jsonPrimitive?.intOrNull
        val anilistScore = media["averageScore"]?.jsonPrimitive?.intOrNull ?: media["meanScore"]?.jsonPrimitive?.intOrNull
        val mal = malId?.let { runCatching { publicMean(it, type) } }
        Scores(anilistId, malId, anilistScore, mal?.getOrNull(), malFailed = mal?.isFailure == true)
    }

    private fun searchAniList(title: String, type: String): JsonObject? {
        val query = "query(\$s:String,\$t:MediaType){Page(perPage:8){media(search:\$s,type:\$t){id idMal averageScore meanScore " +
            "title{romaji english native} synonyms}}}"
        val body = buildJsonObject {
            put("query", query)
            put("variables", buildJsonObject { put("s", title); put("t", type) })
        }.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("https://graphql.anilist.co").post(body)
            .header("Accept", "application/json").build()
        val text = http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) error("AniList HTTP ${r.code}")
            r.body.string()
        }
        val list = json.parseToJsonElement(text).jsonObject["data"]?.jsonObject?.get("Page")?.jsonObject
            ?.get("media")?.jsonArray ?: return null
        val wanted = normalizeTitle(title)
        return list.map { it.jsonObject }.firstOrNull { m -> titlesOf(m).any { normalizeTitle(it) == wanted } }
    }

    private fun titlesOf(m: JsonObject): List<String> {
        val t = m["title"]?.jsonObject
        val names = listOfNotNull(
            t?.get("romaji")?.jsonPrimitive?.contentOrNull,
            t?.get("english")?.jsonPrimitive?.contentOrNull,
            t?.get("native")?.jsonPrimitive?.contentOrNull,
        )
        val synonyms = m["synonyms"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        return names + synonyms
    }

    suspend fun missingMean(id: Int, type: String): Double? = withContext(Dispatchers.IO) {
        publicMean(id, type)
    }

    private fun publicMean(id: Int, type: String): Double? {
        val request = Request.Builder()
            .url("https://api.myanimelist.net/v2/${type.lowercase()}/$id?fields=mean")
            .header("X-MAL-CLIENT-ID", io.github.cascodombra.sumika.tracking.MAL_ID)
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw java.io.IOException()
                parseMean(response.body.string())
            }
        } catch (_: java.io.IOException) {
            jikanScore(id, type)
        }
    }

    private fun jikanScore(malId: Int, type: String): Double? {
        val kind = if (type == "ANIME") "anime" else "manga"
        val request = Request.Builder().url("https://api.jikan.moe/v4/$kind/$malId").build()
        val text = http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) error("Jikan HTTP ${r.code}")
            r.body.string()
        }
        return json.parseToJsonElement(text).jsonObject["data"]?.jsonObject?.get("score")?.jsonPrimitive?.doubleOrNull
    }
}

internal fun parseMean(body: String): Double? =
    Json.parseToJsonElement(body).jsonObject["mean"]?.jsonPrimitive?.doubleOrNull?.takeIf { it > 0 && it <= 10 }

/** A recommended title: shown in Home, tapping it searches every installed source for it. */
data class Recommendation(val anilistId: Int, val title: String, val cover: String?, val votes: Int)

/**
 * Recommendations from AniList: for each seed series (recently read, with a known AniList id) the
 * community's "if you liked this" list; titles suggested by several seeds come first. Only AniList ids
 * leave the phone. Titles already in [exclude] (normalised) are skipped.
 */
suspend fun ScoreClient.recommendations(seeds: List<Int>, exclude: Set<String>, http: OkHttpClient): List<Recommendation> =
    withContext(Dispatchers.IO) {
        if (seeds.isEmpty()) return@withContext emptyList()
        val parts = seeds.take(6).mapIndexed { i, id ->
            "m$i:Media(id:$id){recommendations(sort:RATING_DESC,perPage:12){nodes{rating mediaRecommendation{id title{romaji english} coverImage{large}}}}}"
        }
        val body = buildJsonObject { put("query", "query{" + parts.joinToString(" ") + "}") }.toString()
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("https://graphql.anilist.co").post(body).header("Accept", "application/json").build()
        val text = http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) error("AniList HTTP ${r.code}")
            r.body.string()
        }
        val data = Json.parseToJsonElement(text).jsonObject["data"]?.jsonObject ?: return@withContext emptyList()
        val votes = HashMap<Int, Int>()
        val info = HashMap<Int, Pair<String, String?>>()
        for ((_, media) in data) {
            val nodes = media.jsonObjectOrNull()?.get("recommendations")?.jsonObject?.get("nodes")?.jsonArray ?: continue
            for (n in nodes) {
                val rec = n.jsonObject["mediaRecommendation"].jsonObjectOrNull() ?: continue
                val id = rec["id"]?.jsonPrimitive?.intOrNull ?: continue
                if (id in seeds) continue
                val t = rec["title"]?.jsonObject
                val title = t?.get("english")?.jsonPrimitive?.contentOrNull ?: t?.get("romaji")?.jsonPrimitive?.contentOrNull ?: continue
                if (normalizeTitle(title) in exclude) continue
                val rating = n.jsonObject["rating"]?.jsonPrimitive?.intOrNull ?: 0
                votes[id] = (votes[id] ?: 0) + 1000 + rating
                info[id] = title to rec["coverImage"]?.jsonObject?.get("large")?.jsonPrimitive?.contentOrNull
            }
        }
        votes.entries.sortedByDescending { it.value }.take(20).map { (id, v) ->
            Recommendation(id, info[id]!!.first, info[id]!!.second, v / 1000)
        }
    }

private fun kotlinx.serialization.json.JsonElement?.jsonObjectOrNull(): JsonObject? = this as? JsonObject

/** Titolo confrontabile: minuscolo, senza accenti, solo lettere e cifre. */
internal fun normalizeTitle(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase()
        .filter { it.isLetterOrDigit() }

/** AniList's trending list for [type] ("MANGA" or "ANIME"), adult titles left out. Only the query leaves the phone. */
suspend fun ScoreClient.trending(type: String, http: OkHttpClient): List<Recommendation> = withContext(Dispatchers.IO) {
    val query = "query{Page(perPage:20){media(type:$type,sort:TRENDING_DESC,isAdult:false){id title{romaji english} coverImage{large}}}}"
    val body = buildJsonObject { put("query", query) }.toString().toRequestBody("application/json".toMediaType())
    val request = Request.Builder().url("https://graphql.anilist.co").post(body).header("Accept", "application/json").build()
    val text = http.newCall(request).execute().use { r ->
        if (!r.isSuccessful) error("AniList HTTP ${r.code}")
        r.body.string()
    }
    val media = Json.parseToJsonElement(text).jsonObject["data"]?.jsonObject?.get("Page")?.jsonObject?.get("media")?.jsonArray
        ?: return@withContext emptyList()
    media.mapNotNull { m ->
        val o = m.jsonObjectOrNull() ?: return@mapNotNull null
        val id = o["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
        val t = o["title"]?.jsonObject
        val title = t?.get("english")?.jsonPrimitive?.contentOrNull ?: t?.get("romaji")?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        Recommendation(id, title, o["coverImage"]?.jsonObject?.get("large")?.jsonPrimitive?.contentOrNull, 0)
    }
}
