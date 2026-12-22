package io.github.cascodombra.sumika.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.Incognito
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Database lists shown on Home, shared and kept running for a minute after Home closes.
 *
 * Home is rebuilt every time its tab is opened. Collecting the database from scratch drew the page
 * empty for a moment (no history, no library, sometimes the "nothing here yet" card) before the
 * real content arrived. A shared flow still running from the last visit has the current value at
 * once. After [KEEP_MS] without Home the query stops and the value is dropped (replay expires), so
 * a stale list is never shown: a later visit waits for fresh data, as before.
 */
internal object HomeFeeds {
    const val KEEP_MS = 60_000L

    private class Feed(val owner: Any, val session: Int?, val flow: StateFlow<Any?>)

    private val feeds = HashMap<String, Feed>()

    /**
     * The shared flow for [key]; made again when [owner] (the library behind it) changed. Every incognito [session]
     * has its own, so the history of one is never shown, not even for a moment, in the other. The real one waits
     * while incognito is on: it reads nothing, and what it had is there again at once when the session ends.
     */
    @Suppress("UNCHECKED_CAST")
    fun <T> get(scope: CoroutineScope, key: String, owner: Any, session: Int? = null, keepMs: Long = KEEP_MS, create: () -> Flow<T>): StateFlow<T?> = synchronized(feeds) {
        val slot = if (session == null) key else "$key (incognito)"
        val current = feeds[slot]
        val flow = if (current != null && current.owner === owner && current.session == session) current.flow else {
            (during(session, Incognito.session, create) as Flow<Any?>).stateIn(scope, SharingStarted.WhileSubscribed(keepMs, 0), null).also { feeds[slot] = Feed(owner, session, it) }
        }
        flow as StateFlow<T?>
    }
}

/**
 * [create]'s values while the session in [now] is [session], and nothing in between. The lists follow the session by
 * themselves: the filter stops the value one of them may give between the change and its being closed here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> during(session: Int?, now: StateFlow<Incognito.Session?>, create: () -> Flow<T>): Flow<T> =
    now.map { it?.id }.distinctUntilChanged()
        .flatMapLatest { if (it == session) create() else emptyFlow() }
        .filter { now.value?.id == session }

/**
 * The incognito session on now, or null. Also a sleeping page follows it: one that found out only when it is opened
 * again would show for a moment what it had before the session, or during it.
 */
@Composable
internal fun rememberIncognitoId(): Int? {
    val ids = remember { Incognito.session.map { it?.id }.distinctUntilChanged() }
    return ids.collectAsState(remember { Incognito.session.value?.id }).value
}

/** Collects a Home list through [HomeFeeds]; null until the first value is known. */
@Composable
internal fun <T> rememberHomeFeed(key: String, owner: Any, create: () -> Flow<T>): State<T?> {
    val app = LocalContext.current.applicationContext as SumikaApplication
    val id = rememberIncognitoId()
    // Costs no reading while incognito is on: see HomeFeeds.get.
    if (id != null) LaunchedEffect(key, owner) { HomeFeeds.get(app.appScope, key, owner, create = create).collect {} }
    return key(key, owner, id) {
        val flow = remember { HomeFeeds.get(app.appScope, key, owner, id, create = create) }
        flow.collectAsStateWithLifecycle()
    }
}
