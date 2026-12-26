package sumika.host

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A source of an extension, of manga or of anime. */
class Shop private constructor(val manga: Source?, val anime: AnimeSource?) {
    constructor(source: Source) : this(source, null)
    constructor(source: AnimeSource) : this(null, source)

    val id = manga?.id ?: anime!!.id
    val name get() = manga?.name ?: anime!!.name
    val lang get() = manga?.language ?: anime!!.lang
    val latest get() = manga?.supportsLatest ?: anime!!.supportsLatest
    val hasSettings get() = manga is ConfigurableSource || anime is ConfigurableAnimeSource
    val baseUrl get() = (manga as? HttpSource)?.baseUrl ?: (anime as? AnimeHttpSource)?.baseUrl

    /** To download what belongs to the site: its client and its headers. */
    val web get() = (manga as? HttpSource)?.let { it.client to it.headers }
        ?: (anime as? AnimeHttpSource)?.let { it.client to it.headers }
}

/** What anime sources add. Titles and episodes travel in the same form as series and chapters. */
class AnimeDesk {
    /** Servers of the last episodes opened: they carry objects of the extension, so they stay here. */
    private val servers = object : LinkedHashMap<String, List<Hoster>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Hoster>>) = size > 6
    }

    fun forget() = synchronized(servers) { servers.clear() }

    suspend fun title(source: AnimeSource, given: SAnime): JsonElement {
        val update = source.getAnimeEpisodeUpdate(given, emptyList(), fetchDetails = true, fetchEpisodes = true)
        val http = source as? AnimeHttpSource
        update.episodes.forEach { e -> runCatching { http?.prepareNewEpisode(e, update.anime) } }
        return buildJsonObject {
            put("manga", update.anime.toJson(fallback = given))
            put("webUrl", runCatching { http?.getAnimeUrl(given) }.getOrNull())
            put("chapters", buildJsonArray {
                update.episodes.forEach { e ->
                    add(buildJsonObject {
                        put("url", e.url)
                        put("name", e.name)
                        put("number", e.episode_number)
                        put("scanlator", e.scanlator)
                        put("date", e.date_upload)
                        put("memo", e.memo)
                    })
                }
            })
        }
    }

    /** The servers of an episode, the favourite first. Sources of the older kind give the videos at once. */
    @Suppress("DEPRECATION")
    suspend fun servers(source: AnimeSource, episode: SEpisode): JsonElement {
        val http = source as? AnimeHttpSource
        val list = when {
            http != null && listsServers(http) -> with(http) { http.getHosterList(episode).sortHosters() }
            http != null -> with(http) { http.getVideoList(episode).sortVideos() }.let { listOf(Hoster(hosterName = "", videoList = it)) }
            else -> listOf(Hoster(hosterName = "", videoList = source.getVideoList(episode)))
        }
        synchronized(servers) { servers["${source.id}|${episode.url}"] = list }
        return JsonArray(list.map { JsonPrimitive(it.hosterName.takeIf { n -> n != Hoster.NO_HOSTER_LIST }.orEmpty()) })
    }

    /** The videos of one server, with the final address and the headers the site wants. */
    suspend fun videos(source: AnimeSource, episode: String, index: Int): JsonElement {
        val server = synchronized(servers) { servers["${source.id}|$episode"] }?.getOrNull(index) ?: error("NO_SERVERS")
        val http = source as? AnimeHttpSource
        var problem: Throwable? = null
        val list = (server.videoList ?: source.getVideoList(server)).mapNotNull { v ->
            try {
                resolve(http, v)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                problem = e
                null
            }
        }
        if (list.isEmpty()) problem?.let { throw it }
        return JsonArray(list.map { v ->
            buildJsonObject {
                put("title", v.videoTitle)
                put("url", v.videoUrl)
                // Its addresses still lack the port: the app opens it and puts it there.
                if (v.usesHttpServer()) put("local", true)
                put("height", v.resolution)
                put("preferred", v.preferred)
                val headers = v.headers ?: runCatching { http?.headers }.getOrNull()
                put("headers", JsonObject(headers?.names().orEmpty().associateWith { JsonPrimitive(headers!![it]) }))
                put("subtitles", JsonArray(v.subtitleTracks.map { track(it.url, it.lang) }))
                put("audio", JsonArray(v.audioTracks.map { track(it.url, it.lang) }))
                put("marks", JsonArray(v.timestamps.map { t ->
                    buildJsonObject { put("start", t.start); put("end", t.end); put("kind", t.type.name) }
                }))
            }
        })
    }

    private fun track(url: String, lang: String) = buildJsonObject { put("url", url); put("lang", lang) }

    private fun Video.missing() = videoUrl.isBlank() || videoUrl == "null"

    private suspend fun resolve(http: AnimeHttpSource?, video: Video): Video? {
        var v = video
        if (http != null) {
            if (v.missing()) v = v.copy(videoUrl = http.getVideoUrl(v))
            if (!v.initialized) v = http.resolveVideo(v) ?: return null
        }
        return v.takeIf { !it.missing() }
    }

    private fun listsServers(source: AnimeHttpSource): Boolean =
        generateSequence<Class<*>>(source.javaClass) { it.superclass }
            .takeWhile { it != ParsedAnimeHttpSource::class.java && it != AnimeHttpSource::class.java }
            .any { c -> c.declaredMethods.any { it.name in SERVER_METHODS } }

    private companion object {
        val SERVER_METHODS = setOf("getHosterList", "hosterListRequest", "hosterListParse")
    }
}

fun SAnime.toJson(fallback: SAnime? = null): JsonObject = buildJsonObject {
    // Extensions may leave url and title unset (lateinit) in the details: keep what we had.
    put("url", runCatching { url }.getOrNull()?.ifBlank { null } ?: fallback?.url.orEmpty())
    put("title", runCatching { title }.getOrNull()?.ifBlank { null } ?: fallback?.title.orEmpty())
    put("thumbnail", thumbnail_url ?: fallback?.thumbnail_url)
    put("author", author)
    put("artist", artist)
    put("description", description)
    put("genres", JsonArray(genre.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().map { JsonPrimitive(it) }))
    put("status", status)
    put("memo", memo)
}
