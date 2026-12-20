package io.github.cascodombra.sumika.tracking

import io.github.cascodombra.sumika.data.Interest
import io.github.cascodombra.sumika.data.topics
import kotlinx.serialization.json.*

internal fun parseListPage(service: Service, response: String): Pair<List<Interest>, Boolean> {
    val data = Json.parseToJsonElement(response).jsonObject
    val ani = service == Service.ANILIST
    val page = if (ani) data.getValue("Page").jsonObject else data
    val more = if (ani) page["pageInfo"]?.jsonObject?.get("hasNextPage")?.jsonPrimitive?.booleanOrNull == true
        else !page["paging"]?.jsonObject?.get("next")?.jsonPrimitive?.contentOrNull.isNullOrBlank()
    val entries = page.getValue(if (ani) "mediaList" else "data").jsonArray.mapNotNull { item ->
        val row = item as? JsonObject ?: return@mapNotNull null
        val media = row[if (ani) "media" else "node"] as? JsonObject ?: return@mapNotNull null
        val state = if (ani) row else row["list_status"] as? JsonObject ?: return@mapNotNull null
        val id = media["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
        val title = if (ani) media["title"]?.jsonObject?.get("userPreferred") else media["title"]
        val score = (state["score"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * (if (ani) 1 else 10)
        val tags = if (ani) media.topics() else media["genres"]?.jsonArray.orEmpty()
            .mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
        val completed = state["status"]?.jsonPrimitive?.contentOrNull.equals("completed", true)
        val started = listOf("progress", "num_chapters_read", "num_episodes_watched")
            .any { (state[it]?.jsonPrimitive?.intOrNull ?: 0) > 0 }
        Interest(if (ani) id else null, if (ani) media["idMal"]?.jsonPrimitive?.intOrNull else id,
            title?.jsonPrimitive?.contentOrNull.orEmpty(), tags.joinToString("\n"), completed,
            if (started || completed) 1 else 0, score.toInt().coerceIn(0, 100))
    }
    return entries to more
}
