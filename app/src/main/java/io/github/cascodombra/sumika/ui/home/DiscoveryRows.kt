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

private data class Snapshot<T>(val data: T, val at: Long = System.currentTimeMillis()) {
    fun fresh() = System.currentTimeMillis() - at in 0 until HomeRowCache.TTL
}

private val catalogues = mutableMapOf<String, Snapshot<Catalogue>>()
private val communities = mutableMapOf<String, Pair<List<Pair<Int?, Int?>>, Snapshot<List<Related>>>>()

private suspend fun <T> fetch(load: () -> T): T? = try {
    withContext(Dispatchers.IO) { load() }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

@Composable
internal fun rememberSuggestions(
    type: String,
    hiddenKeys: HiddenSeriesKeys? = HiddenSeriesKeys(),
): Suggestions {
    val app = LocalContext.current.applicationContext as SumikaApplication
    val local by remember(type) {
        val db = app.library.db
        if (type == "MANGA") db.manga().interests() else db.anime().interests()
    }.collectAsStateWithLifecycle(null)
    val keys = hiddenKeys ?: return Suggestions()
    val localProfile = remember(local, keys) {
        local?.let { filterHiddenInterests(it, keys) }
    } ?: return Suggestions()
    val connected by app.tracking.connected.collectAsStateWithLifecycle()
    val remote by key(type, connected) {
        produceState(emptyList<Interest>(), type, connected) {
            supervisorScope {
                connected.map { service ->
                    async(Dispatchers.IO) {
                        try {
                            val api = TrackingApi(app.tracking, service)
                            api.interests(type, api.owner())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.forEach { value = value + it.await() }
            }
        }
    }
    val profile = remember(localProfile, remote) { mergeInterests(localProfile + remote) }
    val api = remember { Discovery(app.http) }
    val catalogue by produceState(catalogues[type]?.data, type) {
        if (catalogues[type]?.fresh() == true) return@produceState
        fetch { api.catalogue(type) }?.let {
            if (it.popular.isNotEmpty() || it.trending.isNotEmpty()) {
                catalogues[type] = Snapshot(it)
                value = it
            }
        }
    }
    val seeds = remember(profile) { seedsFor(profile) }
    val ids = seeds.map { it.anilistId to it.malId }
    val related by key(type, ids) {
        produceState(emptyList<Related>(), type, ids) {
            val cached = communities[type]?.takeIf { it.first == ids }?.second
            value = cached?.data.orEmpty()
            if (seeds.isEmpty() || cached?.fresh() == true) return@produceState
            fetch { api.community(type, seeds) }?.let {
                communities[type] = ids to Snapshot(it)
                value = it
            }
        }
    }
    return remember(profile, related, catalogue) {
        suggest(profile, seeds, related, catalogue ?: Catalogue(emptyList(), emptyList()))
    }
}
