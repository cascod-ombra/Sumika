package io.github.cascodombra.sumika.data

import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

internal const val TOPICS = "genres tags { name rank isMediaSpoiler }"
private const val CARD = "id idMal type isAdult title { english romaji native } coverImage { large } $TOPICS"

internal fun JsonObject.topics(): Set<String> = buildSet {
    get("genres")?.jsonArray?.forEach { it.jsonPrimitive.contentOrNull?.let(::add) }
    get("tags")?.jsonArray?.forEach {
        val tag = it as? JsonObject ?: return@forEach
        if ((tag["rank"]?.jsonPrimitive?.intOrNull ?: 0) >= 60 &&
            tag["isMediaSpoiler"]?.jsonPrimitive?.booleanOrNull != true
        ) tag["name"]?.jsonPrimitive?.contentOrNull?.let(::add)
    }
}

internal fun JsonObject.card(type: String): Recommendation? {
    if (get("type")?.jsonPrimitive?.contentOrNull != type || get("isAdult")?.jsonPrimitive?.booleanOrNull == true) return null
    val id = get("id")?.jsonPrimitive?.intOrNull ?: return null
    val names = (get("title") as? JsonObject) ?: return null
    val aliases = listOf("english", "romaji", "native").mapNotNull { names[it]?.jsonPrimitive?.contentOrNull }
        .filter { it.isNotBlank() }
    return Recommendation(id, get("idMal")?.jsonPrimitive?.intOrNull, aliases.firstOrNull() ?: return null,
        (get("coverImage") as? JsonObject)?.get("large")?.jsonPrimitive?.contentOrNull,
        topics(), aliases.map(::normalizeTitle).toSet())
}

internal class Discovery(private val http: OkHttpClient) {
    private fun query(fields: String): JsonObject {
        val body = buildJsonObject { put("query", "query { $fields }") }.toString()
        val request = Request.Builder().url("https://graphql.anilist.co")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        return http.newCall(request).execute().use {
            if (!it.isSuccessful) throw IOException()
            Json.parseToJsonElement(it.body.string()).jsonObject["data"] as? JsonObject ?: throw IOException()
        }
    }

    fun catalogue(type: String): Catalogue {
        fun page(order: String) = "Page(perPage:30){media(type:$type,sort:$order,isAdult:false){$CARD}}"
        val data = query("hot:${page("TRENDING_DESC")} picks:${page("POPULARITY_DESC")}")
        fun items(key: String) = (data[key] as? JsonObject)?.get("media")?.jsonArray.orEmpty()
            .mapNotNull { (it as? JsonObject)?.card(type) }
        return Catalogue(items("hot"), items("picks"))
    }

    fun community(type: String, seeds: List<Interest>): List<Related> {
        if (seeds.isEmpty()) return emptyList()
        val fields = seeds.mapIndexed { i, seed ->
            val filter = seed.anilistId?.let { "id:$it" } ?: "idMal:${seed.malId}"
            "m$i:Media(type:$type,$filter){$TOPICS recommendations(sort:RATING_DESC,perPage:12)" +
                "{nodes{mediaRecommendation{$CARD}}}}"
        }
        val data = query(fields.joinToString(" "))
        return seeds.indices.map { index ->
            val media = data["m$index"] as? JsonObject
            val nodes = (media?.get("recommendations") as? JsonObject)?.get("nodes") as? JsonArray
            Related(media?.topics().orEmpty(), nodes.orEmpty().mapNotNull {
                ((it as? JsonObject)?.get("mediaRecommendation") as? JsonObject)?.card(type)
            })
        }
    }
}
