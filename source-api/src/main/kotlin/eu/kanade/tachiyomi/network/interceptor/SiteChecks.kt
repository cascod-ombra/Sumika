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
        var failedAt = 0L
        var failedWith: String? = null
        val failedPages = HashSet<String>()

        /** Set from outside the lock, which a check in progress may hold for a while. */
        @Volatile
        var forgiven = false
    }

    private val sites = ConcurrentHashMap<String, Site>()

    /** Forgets the checks that failed on [site]: the user has just dealt with it. */
    fun forgive(site: String) {
        sites[site]?.forgiven = true
    }

    /**
     * Returns true when the request can be sent again. [sent] is the cookie it was refused with: if
     * [cookie] is another one by now, someone else has passed the check in the meantime. A check that
     * did not succeed on a [page] is not repeated for a while, unless the cookie changes; after two pages
     * the whole site waits (one alone may be special: an address that only answers to the site's own code).
     */
    fun pass(
        site: String,
        page: String,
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
            if (state.forgiven || state.failedWith != now || clock() - state.failedAt >= failedForMs) state.failedPages.clear()
            state.forgiven = false
            if (page in state.failedPages || state.failedPages.size >= 2) return false
            val solved = solve(now)
            if (solved) {
                state.failedPages.clear()
            } else if (!canceled()) {
                state.failedAt = clock()
                state.failedWith = now
                state.failedPages += page
            }
            return solved
        } finally {
            state.lock.unlock()
        }
    }
}
