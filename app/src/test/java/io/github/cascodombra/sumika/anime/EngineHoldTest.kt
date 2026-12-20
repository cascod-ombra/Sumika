package io.github.cascodombra.sumika.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineHoldTest {
    @Test
    fun releasesImmediatelyWhenNoHoldsActive() {
        val hold = EngineHold()
        assertTrue(hold.requestRelease(isAnimeMode = false))
        assertFalse(hold.isReleaseRequested())
    }

    @Test
    fun defersReleaseWhileHeldAndReleasesWhenLastHoldEndsInMangaMode() {
        val hold = EngineHold()
        hold.hold()
        hold.hold()
        assertEquals(2, hold.activeHolds())

        // User switches to Manga while two jobs are active: release is deferred.
        assertFalse(hold.requestRelease(isAnimeMode = false))
        assertTrue(hold.isReleaseRequested())

        // First job ends: still one hold left.
        assertFalse(hold.unhold(isAnimeMode = false))
        assertEquals(1, hold.activeHolds())
        assertTrue(hold.isReleaseRequested())

        // Last job ends in Manga mode: should release now.
        assertTrue(hold.unhold(isAnimeMode = false))
        assertEquals(0, hold.activeHolds())
        assertFalse(hold.isReleaseRequested())
    }

    @Test
    fun switchingBackToAnimeCancelsPendingRelease() {
        val hold = EngineHold()
        hold.hold()
        assertFalse(hold.requestRelease(isAnimeMode = false))
        assertTrue(hold.isReleaseRequested())

        // User switches back to Anime while hold is active.
        hold.cancelReleaseRequest()
        assertFalse(hold.isReleaseRequested())

        // Hold ends in Anime mode: must NOT release.
        assertFalse(hold.unhold(isAnimeMode = true))
        assertEquals(0, hold.activeHolds())
    }

    @Test
    fun unholdInAnimeModeNeverReleasesEvenIfRequestWasNotExplicitlyCleared() {
        val hold = EngineHold()
        hold.hold()
        assertFalse(hold.requestRelease(isAnimeMode = false))
        assertFalse(hold.unhold(isAnimeMode = true))
        assertFalse(hold.isReleaseRequested())
    }
}
