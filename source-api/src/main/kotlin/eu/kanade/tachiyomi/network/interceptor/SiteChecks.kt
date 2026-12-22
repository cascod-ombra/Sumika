package eu.kanade.tachiyomi.network.interceptor

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * One verification at a time for each site. A page of covers runs into the check with a dozen requests
 * at once: each opening its own invisible browser cost memory, battery and data for the same cookie.
 */
internal class SiteChecks(
    private val failedForMs: Long = 60_000L,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Site {
        val lock = ReentrantLock()
        var failedAt: Long? = null
        var failedWith: String? = null
    }

    private val sites = ConcurrentHashMap<String, Site>()

    /**
     * Returns true when the request can be sent again. [sent] is the cookie it was refused with: if
     * [cookie] is another one by now, someone else has passed the check in the meantime. A check that
     * did not succeed is not repeated for a while, unless the cookie changes (the user passed it by hand).
     */
    fun pass(
        site: String,
        sent: String?,
        cookie: () -> String?,
        canceled: () -> Boolean,
        solve: (before: String?) -> Boolean,
    ): Boolean {
        val state = sites.getOrPut(site) { Site() }
        while (!state.lock.tryLock(500, TimeUnit.MILLISECONDS)) if (canceled()) throw IOException("Canceled")
        try {
            if (canceled()) throw IOException("Canceled")
            val now = cookie()
            if (now != null && now != sent) return true
            val failedAt = state.failedAt
            if (failedAt != null && state.failedWith == now && clock() - failedAt < failedForMs) return false
            val solved = solve(now)
            if (solved) {
                state.failedAt = null
            } else if (!canceled()) {
                state.failedAt = clock()
                state.failedWith = now
            }
            return solved
        } finally {
            state.lock.unlock()
        }
    }
}
