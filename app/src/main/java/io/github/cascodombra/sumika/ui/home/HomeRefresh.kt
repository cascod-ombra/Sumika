package io.github.cascodombra.sumika.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Pulling Home down asks again for the rows that come from the network (popular lists, AniList). What is on screen
 * stays until its replacement arrives, and stays for good when there is no connection.
 *
 * One per side: the other Home sleeps behind and must not ask for anything.
 */
internal class HomeRefresh private constructor() {
    /** Goes up at every pull: the rows load again when it changes. */
    var tick by mutableIntStateOf(0)
        private set
    private var loading by mutableIntStateOf(0)
    val running: Boolean get() = loading > 0

    /** Lists read before this are old, whatever their age. */
    @Volatile private var since = 0L

    fun fresh(at: Long): Boolean = isFresh(at, since, System.currentTimeMillis())

    fun ask() {
        val now = System.currentTimeMillis()
        // Pulled again right away: nothing can have changed, no request is worth it.
        if (now - since < AGAIN_MS) return
        since = now
        tick++
    }

    suspend fun <T> track(block: suspend () -> T): T {
        loading++
        try { return block() } finally { loading-- }
    }

    companion object {
        const val AGAIN_MS = 10_000L
        val manga = HomeRefresh()
        val anime = HomeRefresh()
        fun of(type: String) = if (type == "MANGA") manga else anime
    }
}

/** A list read [at] can be used: not older than the TTL and not older than the last pull ([since]). */
internal fun isFresh(at: Long, since: Long, now: Long): Boolean = at >= since && now - at in 0 until HomeRowCache.TTL
