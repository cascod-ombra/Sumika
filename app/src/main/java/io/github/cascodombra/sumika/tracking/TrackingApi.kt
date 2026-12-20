package io.github.cascodombra.sumika.tracking

import io.github.cascodombra.sumika.data.Track
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal class RateLimited(val seconds: Long) : IOException()

internal fun retryDelay(value: String?, now: Long): Long {
    val seconds = value?.toLongOrNull() ?: runCatching {
        (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now + 999) / 1000
    }.getOrNull()
    return seconds?.takeIf { it > 0 } ?: 60L
}

private class Gate {
    val lock = Mutex()
    var next = 0L
}

private val gates = Service.entries.associateWith { Gate() }

internal class TrackingApi(private val accounts: Accounts, private val service: Service) {
    private val gate = gates.getValue(service)

    private suspend fun call(request: Request, owner: Long? = null, identify: Boolean = false): JSONObject =
        gate.lock.withLock {
            var rejected: String? = null
            repeat(2) {
                val wait = gate.next - System.currentTimeMillis()
                if (wait > 2200) throw RateLimited((wait + 999) / 1000)
                if (wait > 0) delay(wait)
                val token = accounts.token(service, rejected, owner)
                val signed = request.newBuilder().header("Authorization", "Bearer $token").build()
                gate.next = System.currentTimeMillis() + 2100
                accounts.client.newCall(signed).execute().use { response ->
                    when (response.code) {
                        401 -> rejected = token
                        429 -> {
                            val now = System.currentTimeMillis()
                            val seconds = retryDelay(response.header("Retry-After"), now)
                            gate.next = now + seconds * 1000
                            throw RateLimited(seconds)
                        }
                        in 200..299 -> {
                            val json = JSONObject(response.body.string())
                            if (json.has("errors")) throw IOException()
                            val data = json.optJSONObject("data") ?: json
                            if (identify) accounts.identify(service, token, (data.optJSONObject("Viewer") ?: data).getLong("id"))
                            return data
                        }
                        else -> throw IOException()
                    }
                }
            }
            throw LoginRequired()
        }

    private fun graph(query: String, variables: JSONObject = JSONObject()): Request {
        val body = JSONObject().put("query", query).put("variables", variables).toString()
        return Request.Builder().url("https://graphql.anilist.co")
            .post(body.toRequestBody("application/json".toMediaType())).build()
    }

    suspend fun owner(): Long {
        accounts.owner(service)?.let { return it }
        val request = when (service) {
            Service.MAL -> Request.Builder().url("https://api.myanimelist.net/v2/users/@me").build()
            Service.ANILIST -> graph("{ Viewer { id } }")
        }
        call(request, identify = true)
        return accounts.owner(service) ?: throw LoginRequired()
    }

    suspend fun search(id: Long, kind: String, owner: Long, title: String): List<Track> {
        val manga = kind == "manga"
        val count = if (manga) "chapters" else "episodes"
        if (service == Service.ANILIST) {
            val query = "query(\$q:String!){Page(perPage:15){media(type:${kind.uppercase()},search:\$q)" +
                "{id title{userPreferred} $count mediaListEntry{status progress score}}}}"
            val rows = call(graph(query, JSONObject().put("q", title)), owner).getJSONObject("Page").getJSONArray("media")
            return List(rows.length()) {
                val row = rows.getJSONObject(it)
                val entry = row.optJSONObject("mediaListEntry") ?: JSONObject()
                Track(id, kind, service, owner, row.getInt("id"), row.getJSONObject("title").getString("userPreferred"),
                    entry.optString("status"), entry.optInt("progress"), entry.optDouble("score", 0.0), row.optInt(count))
            }
        }
        val url = "https://api.myanimelist.net/v2/$kind".toHttpUrl().newBuilder()
            .addQueryParameter("q", title.take(64)).addQueryParameter("limit", "15")
            .addQueryParameter("fields", "my_list_status,num_$count").build()
        val rows = call(Request.Builder().url(url).build(), owner).getJSONArray("data")
        return List(rows.length()) {
            val row = rows.getJSONObject(it).getJSONObject("node")
            val entry = row.optJSONObject("my_list_status") ?: JSONObject()
            val progress = if (manga) entry.optInt("num_chapters_read") else entry.optInt("num_episodes_watched")
            Track(id, kind, service, owner, row.getInt("id"), row.getString("title"),
                entry.optString("status"), progress, entry.optDouble("score", 0.0), row.optInt("num_$count"))
        }
    }
}
