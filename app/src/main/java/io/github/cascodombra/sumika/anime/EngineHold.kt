package io.github.cascodombra.sumika.anime

/**
 * Reference-counted hold for [AnimeEngine] so background jobs (downloads, updates) keep the engine
 * alive even if the user switches back to Manga mode mid-job.
 */
class EngineHold {
    private var holds = 0
    private var releaseRequested = false

    @Synchronized
    fun hold() {
        holds++
    }

    /**
     * Releases one hold. Returns true if the last hold just ended, a release was requested, and
     * the app is not in Anime mode.
     */
    @Synchronized
    fun unhold(isAnimeMode: Boolean): Boolean {
        if (holds > 0) holds--
        if (isAnimeMode) {
            releaseRequested = false
            return false
        }
        if (holds == 0 && releaseRequested) {
            releaseRequested = false
            return true
        }
        return false
    }

    /**
     * Requests releasing the engine. Returns true if no holds are active and [isAnimeMode] is
     * false (caller may release immediately); otherwise remembers the request until the last hold ends.
     */
    @Synchronized
    fun requestRelease(isAnimeMode: Boolean = false): Boolean {
        if (isAnimeMode) {
            releaseRequested = false
            return false
        }
        if (holds > 0) {
            releaseRequested = true
            return false
        }
        releaseRequested = false
        return true
    }

    /** Clears any pending release request (e.g. when switching back to Anime mode). */
    @Synchronized
    fun cancelReleaseRequest() {
        releaseRequested = false
    }

    @Synchronized
    fun activeHolds(): Int = holds

    @Synchronized
    fun isReleaseRequested(): Boolean = releaseRequested
}
