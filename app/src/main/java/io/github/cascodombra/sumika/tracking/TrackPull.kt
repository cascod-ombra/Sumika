package io.github.cascodombra.sumika.tracking

import androidx.room.withTransaction
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.ContentMode
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.data.SumikaDatabase
import io.github.cascodombra.sumika.data.Track
import io.github.cascodombra.sumika.ui.home.HomePrefs
import java.time.OffsetDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Where a title stands on the account. */
internal data class RemoteProgress(val progress: Int, val status: String)

/** One page of an account's list: what it says of each title, the oldest change on it and whether there are more pages. */
internal data class RemotePage(val entries: Map<Int, RemoteProgress>, val oldest: Long, val more: Boolean)

internal fun parseAniListProgress(response: String): Map<Int, RemoteProgress> =
    Json.parseToJsonElement(response).jsonObject.getValue("Page").jsonObject.getValue("mediaList").jsonArray.mapNotNull { item ->
        val row = item as? JsonObject ?: return@mapNotNull null
        val id = (row["media"] as? JsonObject)?.get("id")?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
        id to RemoteProgress(row["progress"]?.jsonPrimitive?.intOrNull ?: 0, row["status"]?.jsonPrimitive?.contentOrNull.orEmpty())
    }.toMap()

internal fun parseMalProgress(response: String, kind: String): RemotePage {
    val data = Json.parseToJsonElement(response).jsonObject
    var oldest = Long.MAX_VALUE
    val entries = data.getValue("data").jsonArray.mapNotNull { item ->
        val row = item as? JsonObject ?: return@mapNotNull null
        val id = (row["node"] as? JsonObject)?.get("id")?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
        val state = row["list_status"] as? JsonObject ?: return@mapNotNull null
        runCatching { OffsetDateTime.parse(state["updated_at"]?.jsonPrimitive?.contentOrNull).toInstant().toEpochMilli() }
            .onSuccess { oldest = minOf(oldest, it) }
        val field = if (kind == "manga") "num_chapters_read" else "num_episodes_watched"
        id to RemoteProgress(state[field]?.jsonPrimitive?.intOrNull ?: 0, state["status"]?.jsonPrimitive?.contentOrNull.orEmpty())
    }.toMap()
    val next = (data["paging"] as? JsonObject)?.get("next")?.jsonPrimitive?.contentOrNull
    return RemotePage(entries, oldest, !next.isNullOrBlank())
}

/**
 * The numbers to mark as read: above the first, up to the second included. Null when there is nothing new. What was
 * brought here once is not marked again, so a chapter put back to unread by hand stays unread.
 */
internal fun numbersToMark(pulled: Int, remote: Int): Pair<Int, Int>? =
    if (remote <= 0 || remote <= pulled) null else (if (pulled <= 0) -1 else pulled) to remote

/** How the last look at an account went, for its row in Settings. */
internal data class PullState(val running: Boolean = false, val at: Long = 0, val marked: Int = 0, val linked: Int = 0, val failed: Boolean = false)

/**
 * Progress made elsewhere comes to Sumika: chapters and episodes the account counts as finished are marked here, for
 * linked series only. It only goes forward. On when the user asks for it, it looks when the app is opened, once an hour
 * at most; never in incognito.
 */
internal object TrackPull {
    private const val EVERY_MS = 3_600_000L
    /** After a failure (no connection, a busy site) it tries again sooner, but not at every return to the app. */
    private const val AGAIN_MS = 5 * 60_000L
    /** Clocks of phone and site may differ. */
    private const val MARGIN_MS = 24 * 3_600_000L
    private val tried = java.util.concurrent.ConcurrentHashMap<Service, Long>()
    val state = MutableStateFlow<Map<Service, PullState>>(emptyMap())

    fun onOpened(app: SumikaApplication) {
        if (Incognito.on) return
        val now = System.currentTimeMillis()
        Service.entries.filter {
            // "in": a clock set back must not stop it for long.
            AppPrefs.trackPull(app, it.name) && now - AppPrefs.trackPulledAt(app, it.name) !in 0 until EVERY_MS &&
                now - (tried[it] ?: 0) !in 0 until AGAIN_MS
        }.forEach { start(app, it) }
    }

    fun start(app: SumikaApplication, service: Service) {
        tried[service] = System.currentTimeMillis()
        app.appScope.launch(Dispatchers.IO) { pull(app, service) }
    }

    fun forget(app: SumikaApplication, service: Service) {
        AppPrefs.setTrackPull(app, service.name, false)
        AppPrefs.setTrackPulledAt(app, service.name, 0)
        tried.remove(service)
        state.update { it - service }
    }

    private suspend fun pull(app: SumikaApplication, service: Service) = syncLock.withLock {
        if (Incognito.on || !AppPrefs.trackPull(app, service.name)) return@withLock
        val before = state.value[service] ?: PullState()
        state.update { it + (service to before.copy(running = true)) }
        val started = System.currentTimeMillis()
        val result = try {
            val api = TrackingApi(app.tracking, service)
            val owner = api.owner()
            val only = HomePrefs.switch(app).only
            val links = app.library.db.tracks().ofAccount(service, owner)
                .filter { only == null || (it.kind == "anime") == (only == ContentMode.ANIME) }
            val last = AppPrefs.trackPulledAt(app, service.name)
            var marked = 0
            for ((kind, same) in links.groupBy { it.kind }) {
                // A series linked after the last look may have been finished long ago: then the whole list counts.
                val since = if (last == 0L || same.any { it.pulled < 0 }) 0 else last - MARGIN_MS
                val remote = api.progress(kind, owner, same.mapTo(HashSet()) { it.remoteId }, since)
                for (link in same) {
                    val there = remote[link.remoteId]
                    if (there != null) marked += apply(app, link, there)
                    else if (since == 0L && link.pulled < 0) app.library.db.tracks().setAbsent(link.localId, kind, service, owner, link.remoteId)
                }
            }
            if (Incognito.on) throw java.io.IOException("Incognito")
            AppPrefs.setTrackPulledAt(app, service.name, started)
            PullState(at = started, marked = marked, linked = links.size)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            before.copy(running = false, failed = !Incognito.on)
        }
        // Turned off or disconnected meanwhile: there is nothing to tell.
        state.update { if (AppPrefs.trackPull(app, service.name)) it + (service to result) else it - service }
    }

    /** How far the accounts say the user got in a series, for the chapters its source lists only now. 0 when nothing is brought here. */
    suspend fun reached(context: android.content.Context, db: SumikaDatabase, id: Long, kind: String): Int =
        db.tracks().of(id, kind).filter { AppPrefs.trackPull(context, it.service.name) }.maxOfOrNull { it.pulled } ?: 0

    /** A series just linked: the search already said where it stands on the account. */
    suspend fun linked(app: SumikaApplication, link: Track) {
        if (AppPrefs.trackPull(app, link.service.name)) syncLock.withLock { apply(app, link, RemoteProgress(link.progress, link.status)) }
    }

    /** Straight to the database: it must not go back to the accounts, nor count as read now in the history. */
    private suspend fun apply(app: SumikaApplication, link: Track, remote: RemoteProgress): Int {
        if (Incognito.on) return 0
        val db = app.library.db
        val dao = db.tracks()
        return db.withTransaction {
            // Linked to another title, or unlinked, while the site was answering.
            val pulled = dao.pulled(link.localId, link.kind, link.service, link.owner, link.remoteId) ?: return@withTransaction 0
            val marked = numbersToMark(pulled, remote.progress)?.let { (from, to) ->
                if (link.kind == "manga") dao.markChapters(link.localId, from, to) else dao.markEpisodes(link.localId, from, to)
            } ?: 0
            dao.setPulled(link.localId, link.kind, link.service, link.owner, link.remoteId, remote.progress, remote.status)
            marked
        }
    }
}
