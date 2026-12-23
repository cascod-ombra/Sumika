package io.github.cascodombra.sumika.data

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One episode of an anime and when it is broadcast, in milliseconds. */
@Serializable
data class Airing(val anilistId: Int, val episode: Int, val at: Long)

/** What AniList said, kept on the phone so the calendar opens at once and without connection. */
@Serializable
internal data class AiringData(
    /** When every running series was last asked about. */
    val at: Long = 0,
    /** The next episode of each series, and those broadcast in the day before [at]. */
    val list: List<Airing> = emptyList(),
    /** Asked about, with or without a date. */
    val asked: Set<Int> = emptySet(),
    /** Finished for good: never asked again. */
    val finished: Set<Int> = emptySet(),
    /** Titles AniList does not know, with the time they were looked for. */
    val unknown: Map<String, Long> = emptyMap(),
)

internal const val AIRING_TTL = 12 * 3_600_000L
private const val DAY = 24 * 3_600_000L

/** The series to ask about now: all the running ones when the data is old or an episode has come out since, else only the new ones. */
internal fun airingToAsk(data: AiringData, ids: Set<Int>, now: Long, force: Boolean): Set<Int> {
    val running = ids - data.finished
    val cameOut = data.list.any { it.anilistId in running && it.at in data.at + 1..now }
    return if (force || now - data.at !in 0 until AIRING_TTL || cameOut) running else running - data.asked
}

/** [data] with the answer about [asked] in it. [whole]: every running series was asked about. */
internal fun mergeAiring(data: AiringData, asked: Set<Int>, found: List<Airing>, finished: Set<Int>, now: Long, whole: Boolean): AiringData = data.copy(
    at = if (whole) now else data.at,
    list = if (whole) found else data.list.filter { it.anilistId !in asked } + found,
    asked = (if (whole) asked else data.asked + asked) - finished,
    finished = data.finished + finished,
)

/** Days with something, in order: from today on, each with its episodes by time. Without [airedToo] what was broadcast already is left out. */
internal fun <T> airingDays(items: List<T>, now: Long, zone: ZoneId, airedToo: Boolean = true, at: (T) -> Long): List<Pair<LocalDate, List<T>>> {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return items.filter { airedToo || at(it) > now }.sortedBy(at)
        .groupBy { Instant.ofEpochMilli(at(it)).atZone(zone).toLocalDate() }
        .filterKeys { !it.isBefore(today) }.toList()
}

/** "One Piece (Sub ITA)" -> "One Piece": what sites add to a title that AniList does not know. */
internal fun plainTitle(title: String): String {
    val short = title.replace(Regex("""(?i)\s*[\[(](sub|dub|subbed|dubbed|ita|eng|sub[ -]?ita|dub[ -]?ita|sub[ -]?eng|dub[ -]?eng)[])]\s*$"""), "")
        .replace(Regex("""(?i)\s+(sub|dub)[ -]?(ita|eng)\s*$"""), "").trim()
    return short.ifEmpty { title }
}

internal fun parseAiring(data: JsonObject): Pair<List<Airing>, Set<Int>> {
    val next = mutableListOf<Airing>()
    val finished = mutableSetOf<Int>()
    (data["m"] as? JsonObject)?.get("media")?.jsonArray.orEmpty().forEach { item ->
        val media = item as? JsonObject ?: return@forEach
        val id = media["id"]?.jsonPrimitive?.intOrNull ?: return@forEach
        if (media["status"]?.jsonPrimitive?.contentOrNull in setOf("FINISHED", "CANCELLED")) finished += id
        (media["nextAiringEpisode"] as? JsonObject)?.airing(id)?.let(next::add)
    }
    val aired = (data["s"] as? JsonObject)?.get("airingSchedules")?.jsonArray.orEmpty().mapNotNull { item ->
        val row = item as? JsonObject ?: return@mapNotNull null
        row.airing(row["mediaId"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null)
    }
    // The last episode was broadcast today: it finishes, but the day still shows it.
    return (aired + next).distinctBy { it.anilistId to it.episode } to finished
}

private fun JsonObject.airing(id: Int): Airing? {
    val at = get("airingAt")?.jsonPrimitive?.longOrNull ?: return null
    return Airing(id, get("episode")?.jsonPrimitive?.intOrNull ?: return null, at * 1000)
}

/**
 * When the next episodes of the library anime come out, from AniList's public calendar. Asked only while Home or the
 * calendar is on screen, about fifty series at a time, and kept in a small file.
 */
internal class AiringCalendar(context: Context, private val http: OkHttpClient, private val db: SumikaDatabase) {
    private val file = File(context.cacheDir, "airing.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private var triedAt = 0L
    private var askedAt = -PAUSE
    val data = kotlinx.coroutines.flow.MutableStateFlow<AiringData?>(null)

    /** Reads the file once. Damaged or missing, it starts again from nothing. */
    suspend fun load() = lock.withLock { read() }

    private suspend fun read(): AiringData = data.value ?: withContext(Dispatchers.IO) {
        runCatching { json.decodeFromString<AiringData>(file.readText()) }.getOrDefault(AiringData())
    }.also { data.value = it }

    private suspend fun keep(new: AiringData) {
        data.value = new
        withContext(Dispatchers.IO) { runCatching { file.writeText(json.encodeToString(AiringData.serializer(), new)) } }
    }

    /**
     * Brings the calendar up to date for [ids], and looks for the AniList page of the [unnamed] series (id and title),
     * which is then known for good. True when everything went well.
     */
    suspend fun update(ids: Set<Int>, unnamed: List<Pair<Long, String>>, force: Boolean): Boolean = lock.withLock {
        val now = System.currentTimeMillis()
        val old = read()
        val titles = unnamed.filter { now - (old.unknown[it.second] ?: 0) !in 0 until UNKNOWN_FOR }.take(TITLES_AT_ONCE * TITLE_CALLS)
        val asked = airingToAsk(old, ids, now, force)
        if (asked.isEmpty() && titles.isEmpty()) return@withLock true
        // No connection or a busy site: not again at every visit.
        if (!force && now - triedAt in 0 until AGAIN) return@withLock false
        triedAt = now
        // Finished even if the page closes or the library changes (it does: the ids found are written there). Asking twice costs more.
        withContext(Dispatchers.IO + NonCancellable) {
            try {
                if (asked.isNotEmpty()) {
                    val whole = asked == ids - old.finished
                    val answers = asked.chunked(50).map { some -> parseAiring(query(calendarQuery(some, now))) }
                    keep(mergeAiring(old, asked, answers.flatMap { it.first }, answers.flatMapTo(HashSet()) { it.second }, now, whole))
                }
                titles.chunked(TITLES_AT_ONCE).forEach { find(it, now) }
                triedAt = 0
                true
            } catch (_: IOException) {
                false
            } catch (_: IllegalArgumentException) {
                // An answer that is not what was expected.
                false
            }
        }
    }

    private fun calendarQuery(ids: List<Int>, now: Long) = buildJsonObject {
        put("query", "{ m:Page(perPage:50){media(id_in:$ids,type:ANIME){id status nextAiringEpisode{airingAt episode}}} " +
            "s:Page(perPage:50){airingSchedules(mediaId_in:$ids,airingAt_greater:${(now - DAY) / 1000},airingAt_lesser:${now / 1000 + 1},sort:TIME)" +
            "{mediaId airingAt episode}} }")
    }

    /** Several titles in one request. Only an exact name counts: a wrong series would show wrong dates. */
    private suspend fun find(series: List<Pair<Long, String>>, now: Long) {
        val names = series.indices.joinToString(",") { "\$q$it:String" }
        val pages = series.indices.joinToString(" ") { "t$it:Page(perPage:5){media(type:ANIME,search:\$q$it){id idMal title{romaji english native} synonyms}}" }
        val answer = query(buildJsonObject {
            put("query", "query($names){ $pages }")
            put("variables", buildJsonObject { series.forEachIndexed { i, s -> put("q$i", plainTitle(s.second)) } })
        })
        val unknown = mutableMapOf<String, Long>()
        series.forEachIndexed { i, (id, title) ->
            val wanted = setOf(normalizeTitle(title), normalizeTitle(plainTitle(title)))
            val match = (answer["t$i"] as? JsonObject)?.get("media")?.jsonArray.orEmpty().filterIsInstance<JsonObject>()
                .firstOrNull { m -> titlesOf(m).any { normalizeTitle(it) in wanted } }
            val found = match?.get("id")?.jsonPrimitive?.intOrNull
            if (found == null) unknown[title] = now else db.anime().setAniListId(id, found, match["idMal"]?.jsonPrimitive?.intOrNull)
        }
        if (unknown.isNotEmpty()) read().let { keep(it.copy(unknown = it.unknown.filterValues { t -> now - t in 0 until UNKNOWN_FOR } + unknown)) }
    }

    private suspend fun query(body: JsonObject): JsonObject {
        delay((askedAt + PAUSE - SystemClock.elapsedRealtime()).coerceIn(0, PAUSE))
        if (Incognito.on) throw IOException("Incognito")
        askedAt = SystemClock.elapsedRealtime()
        val request = Request.Builder().url("https://graphql.anilist.co").header("Accept", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return http.newCall(request).execute().use {
            if (!it.isSuccessful) throw IOException("AniList HTTP ${it.code}")
            json.parseToJsonElement(it.body.string()).jsonObject["data"] as? JsonObject ?: throw IOException("AniList: no data")
        }
    }

    private companion object {
        const val AGAIN = 5 * 60_000L
        const val UNKNOWN_FOR = 30 * DAY
        /** AniList allows 30 requests a minute, shared with the rest of Home. */
        const val PAUSE = 2_100L
        const val TITLES_AT_ONCE = 10
        const val TITLE_CALLS = 3
    }
}
