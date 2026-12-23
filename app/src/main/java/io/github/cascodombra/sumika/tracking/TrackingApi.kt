package io.github.cascodombra.sumika.tracking

import io.github.cascodombra.sumika.data.Interest
import io.github.cascodombra.sumika.data.TOPICS
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.data.Track
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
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

    /** Fetch private lists read-only, scoped to the session that started pagination. */
    suspend fun interests(type: String, account: Long): List<Interest> {
        val entries = mutableListOf<Interest>()
        var page = 1
        var more: Boolean
        do {
            val result = if (service == Service.ANILIST) {
                val query = "{ Page(page:$page,perPage:50) { pageInfo { hasNextPage } " +
                    "mediaList(userId:$account,type:$type,sort:UPDATED_TIME_DESC) { status progress " +
                    "score(format:POINT_100) media { id idMal title { userPreferred } $TOPICS } } } }"
                call(graph(query), account)
            } else {
                val path = "${type.lowercase()}list"
                val url = "https://api.myanimelist.net/v2/users/@me/$path".toHttpUrl().newBuilder()
                    .addQueryParameter("limit", "500").addQueryParameter("offset", ((page - 1) * 500).toString())
                    .addQueryParameter("sort", "list_updated_at").addQueryParameter("fields", "list_status,genres")
                    .build()
                call(Request.Builder().url(url).build(), account)
            }
            val batch = parseListPage(service, result.toString())
            entries.addAll(batch.first)
            more = batch.second && batch.first.isNotEmpty()
            page++
        } while (more)
        return entries
    }

    /** What the account says of [ids]. Titles that did not change after [since] may be missing. */
    suspend fun progress(kind: String, account: Long, ids: Set<Int>, since: Long): Map<Int, RemoteProgress> {
        val found = HashMap<Int, RemoteProgress>()
        if (service == Service.ANILIST) {
            for (some in ids.chunked(50)) {
                if (Incognito.on) throw java.io.IOException("Incognito")
                val query = "{ Page(perPage:50) { mediaList(userId:$account,type:${kind.uppercase()},mediaId_in:$some) " +
                    "{ progress status media { id } } } }"
                found.putAll(parseAniListProgress(call(graph(query), account).toString()))
            }
            return found
        }
        var offset = 0
        while (true) {
            if (Incognito.on) throw java.io.IOException("Incognito")
            val url = "https://api.myanimelist.net/v2/users/@me/${kind}list".toHttpUrl().newBuilder()
                .addQueryParameter("limit", "500").addQueryParameter("offset", offset.toString())
                .addQueryParameter("sort", "list_updated_at").addQueryParameter("fields", "list_status")
                .addQueryParameter("nsfw", "true").build()
            val page = parseMalProgress(call(Request.Builder().url(url).build(), account).toString(), kind)
            page.entries.filterKeys { it in ids }.let(found::putAll)
            // Latest changes first: the rest of the list has nothing new to say.
            if (!page.more || page.entries.isEmpty() || page.oldest < since || found.size == ids.size) return found
            offset += 500
        }
    }

    /** Raises the account's progress to [highest] if it is behind. Also returns the progress it had before. */
    suspend fun sync(link: Track, highest: Int): Pair<Track, Int> {
        val manga = link.kind == "manga"
        val count = if (manga) "chapters" else "episodes"
        val url = "https://api.myanimelist.net/v2/${link.kind}/${link.remoteId}"
        val isMal = service == Service.MAL
        val read = if (isMal) Request.Builder().url("$url?fields=my_list_status,num_$count").build()
        else graph("{ Media(id:${link.remoteId}) { $count mediaListEntry { progress status } } }")
        val response = call(read, link.owner)
        val media = if (isMal) response else response.getJSONObject("Media")
        val entry = media.optJSONObject(if (isMal) "my_list_status" else "mediaListEntry")
        val field = if (manga) "num_chapters_read" else "num_episodes_watched"
        val current = link.copy(
            progress = entry?.optInt(if (isMal) field else "progress") ?: 0,
            status = entry?.optString("status").orEmpty(),
            total = media.optInt(if (isMal) "num_$count" else count),
        )
        val target = advance(current, highest) ?: return current to current.progress
        val write = if (isMal) {
            val body = FormBody.Builder().add("status", target.status)
                .add(if (manga) field else "num_watched_episodes", target.progress.toString()).build()
            Request.Builder().url("$url/my_list_status").put(body).build()
        } else {
            graph("mutation { SaveMediaListEntry(mediaId:${link.remoteId},progress:${target.progress}," +
                "status:${target.status}) { progress status } }")
        }
        val saved = call(write, link.owner)
        val result = if (isMal) saved else saved.getJSONObject("SaveMediaListEntry")
        return target.copy(progress = result.getInt(if (isMal) field else "progress"), status = result.getString("status")) to current.progress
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
