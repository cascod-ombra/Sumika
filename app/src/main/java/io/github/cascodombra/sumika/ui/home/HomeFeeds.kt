package io.github.cascodombra.sumika.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.Incognito
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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
     * The shared flow for [key]; made again when [owner] (the library behind it) or the
     * incognito [session] changed, so the history of one is never shown, not even for a moment, in the other. */
    @Suppress("UNCHECKED_CAST")
    fun <T> get(scope: CoroutineScope, key: String, owner: Any, session: Int? = null, keepMs: Long = KEEP_MS, create: () -> Flow<T>): StateFlow<T?> = synchronized(feeds) {
        val current = feeds[key]
        val flow = if (current != null && current.owner === owner && current.session == session) current.flow else {
            (create() as Flow<Any?>).stateIn(scope, SharingStarted.WhileSubscribed(keepMs, 0), null).also { feeds[key] = Feed(owner, session, it) }
        }
        flow as StateFlow<T?>
    }
}

/** Collects a Home list through [HomeFeeds]; null until the first value is known. */
@Composable
internal fun <T> rememberHomeFeed(key: String, owner: Any, create: () -> Flow<T>): State<T?> {
    val app = LocalContext.current.applicationContext as SumikaApplication
    val session by Incognito.session.collectAsStateWithLifecycle()
    val id = session?.id
    return key(key, owner, id) {
        val flow = remember { HomeFeeds.get(app.appScope, key, owner, id, create = create) }
        flow.collectAsStateWithLifecycle()
    }
}
