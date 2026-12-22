package io.github.cascodombra.sumika.ui.home

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.*
import io.github.cascodombra.sumika.tracking.TrackingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SUGGESTED = setOf(HomeRow.BECAUSE, HomeRow.RECOMMENDED, HomeRow.TRENDING)

private data class Snapshot<T>(val data: T, val at: Long = System.currentTimeMillis()) {
    fun fresh(refresh: HomeRefresh) = refresh.fresh(at)
}

private val catalogues = mutableMapOf<String, Snapshot<Catalogue>>()
private val communities = mutableMapOf<String, Pair<List<Pair<Int?, Int?>>, Snapshot<List<Related>>>>()

/** The user's lists from connected trackers, per type and set of trackers: read again only after the TTL, not on every Home visit. */
private val remoteInterests = mutableMapOf<String, Pair<Any, Snapshot<List<Interest>>>>()

private suspend fun <T> fetch(refresh: HomeRefresh, load: () -> T): T? = try {
    refresh.track { withContext(Dispatchers.IO) { load() } }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/** Rows from AniList. Nothing is asked when none of them is shown; in incognito only the ones that say nothing about the user stay. */
@Composable
internal fun rememberSuggestions(
    type: String,
    hiddenKeys: HiddenSeriesKeys? = HiddenSeriesKeys(),
    rows: List<HomeRow> = HomeRow.entries,
): Suggestions {
    val private = rememberIncognitoId() != null
    val refresh = HomeRefresh.of(type)
    if (rows.none { it in SUGGESTED }) return Suggestions(settled = true)
    // Trending alone needs neither the lists on the trackers nor what readers of the same series like.
    val personal = !private && (HomeRow.BECAUSE in rows || HomeRow.RECOMMENDED in rows)
    val app = LocalContext.current.applicationContext as SumikaApplication
    val db = app.library.db
    val local by rememberHomeFeed("interests.$type", db) {
        if (type == "MANGA") db.manga().interests() else db.anime().interests()
    }
    val keys = hiddenKeys ?: return Suggestions()
    val localProfile = remember(local, keys) {
        local?.let { filterHiddenInterests(it, keys) }
    } ?: return Suggestions()
    val accounts by app.tracking.connected.collectAsStateWithLifecycle()
    val connected = if (personal) accounts else emptySet()
    val remote by key(type, connected) {
        produceState(remoteInterests[type]?.takeIf { it.first == connected }?.second?.data.orEmpty(), type, connected, refresh.tick) {
            val cached = remoteInterests[type]?.takeIf { it.first == connected }?.second
            if (cached?.fresh(refresh) == true || connected.isEmpty()) return@produceState
            val loaded = mutableListOf<Interest>()
            var failed = false
            refresh.track { supervisorScope {
                connected.map { service ->
                    async(Dispatchers.IO) {
                        try {
                            val api = TrackingApi(app.tracking, service)
                            api.interests(type, api.owner())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }.forEach { result -> result.await()?.let { loaded += it } ?: run { failed = true } }
            } }
            // A failed read (offline, tracker down) is not kept, so the next visit tries again.
            if (!failed) remoteInterests[type] = connected to Snapshot(loaded.toList())
            if (!failed || loaded.isNotEmpty()) value = loaded.toList()
        }
    }
    val profile = remember(localProfile, remote) { mergeInterests(localProfile + remote) }
    val api = remember { Discovery(app.http) }
    var asked by remember(type) { mutableStateOf(catalogues[type] != null) }
    val catalogue by produceState(catalogues[type]?.data, type, refresh.tick) {
        if (catalogues[type]?.fresh(refresh) == true) return@produceState
        fetch(refresh) { api.catalogue(type) }?.let {
            if (it.popular.isNotEmpty() || it.trending.isNotEmpty()) {
                catalogues[type] = Snapshot(it)
                value = it
            }
        }
        asked = true
    }
    if (private) return Suggestions(emptyList(), emptyList(), catalogue?.trending.orEmpty().take(20), null, asked)
    val seeds = remember(profile, personal) { if (personal) seedsFor(profile) else emptyList() }
    val ids = seeds.map { it.anilistId to it.malId }
    val related by key(type, ids) {
        // What is known already is there from the first frame: later, the row would push down the ones under it.
        produceState(communities[type]?.takeIf { it.first == ids }?.second?.data.orEmpty(), type, ids, refresh.tick) {
            val cached = communities[type]?.takeIf { it.first == ids }?.second
            value = cached?.data.orEmpty()
            if (seeds.isEmpty() || cached?.fresh(refresh) == true) return@produceState
            fetch(refresh) { api.community(type, seeds) }?.let {
                communities[type] = ids to Snapshot(it)
                value = it
            }
        }
    }
    return remember(profile, seeds, related, catalogue, asked) {
        suggest(profile, seeds, related, catalogue ?: Catalogue(emptyList(), emptyList())).copy(settled = asked)
    }
}
