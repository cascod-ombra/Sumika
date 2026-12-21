package io.github.cascodombra.sumika.anime.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class OrphanCacheKeysTest {
    @Test
    fun extractsExactEpisodeIdFromPrefixedCacheKey() {
        assertEquals(1L, cacheKeyEpisodeId("ep1|https://cdn.example.com/seg.m4s"))
        assertEquals(42L, cacheKeyEpisodeId("ep42|custom-key"))
        assertEquals(0L, cacheKeyEpisodeId("ep0|foo"))

        assertNull(cacheKeyEpisodeId("https://dash.akamaized.net/akamai/bbb_30fps/segment_1.m4s"))
        assertNull(cacheKeyEpisodeId("ep|missing-id"))
        assertNull(cacheKeyEpisodeId("epabc|non-numeric"))
        assertNull(cacheKeyEpisodeId("ep01|leading-zero"))
        assertNull(cacheKeyEpisodeId("ep+1|plus-sign"))
        assertNull(cacheKeyEpisodeId("ep1-no-delimiter"))
    }

    @Test
    fun removesUnprefixedUnknownAndMalformedKeysWhileKeepingValidEpisodes() {
        val keys = listOf(
            "https://dash.akamaized.net/akamai/bbb_30fps/seg1.m4s",
            "ep1|https://cdn.example.com/shared.mp4",
            "ep12|https://cdn.example.com/shared.mp4",
            "ep2|https://cdn.example.com/queued.m3u8",
            "ep99|https://cdn.example.com/deleted.mp4",
            "ep|malformed",
            "ep01|non-canonical",
        )
        val validIds = setOf(1L, 2L) // 1 completed, 2 queued

        val orphans = findOrphanCacheKeys(keys, validIds)
        assertEquals(
            listOf(
                "https://dash.akamaized.net/akamai/bbb_30fps/seg1.m4s",
                "ep12|https://cdn.example.com/shared.mp4",
                "ep99|https://cdn.example.com/deleted.mp4",
                "ep|malformed",
                "ep01|non-canonical",
            ),
            orphans,
        )
    }

    @Test
    fun removesAllKeysWhenNoEpisodesAreCompletedOrQueued() {
        val keys = listOf("legacy-key", "ep1|seg.ts", "ep2|seg.ts")
        assertEquals(keys, findOrphanCacheKeys(keys, emptySet()))
    }

    @Test
    fun cleansUpCancelledEpisodeOnlyWhenNeitherQueuedNorCompleted() {
        assertTrue(shouldCleanupCancelledEpisode(episodeId = 2L, validEpisodeIds = setOf(1L, 4L)))
        assertFalse(shouldCleanupCancelledEpisode(episodeId = 2L, validEpisodeIds = setOf(1L, 2L, 4L)))
        assertTrue(shouldCleanupCancelledEpisode(episodeId = 99L, validEpisodeIds = emptySet()))
    }

    @Test
    fun episodeLocksSerializeSameEpisodeSoOldCleanupCannotOverlapNewWriter() = runBlocking {
        val locks = EpisodeLocks()
        val events = CopyOnWriteArrayList<String>()
        val cleanupEntered = CompletableDeferred<Unit>()
        val allowCleanupFinish = CompletableDeferred<Unit>()
        val writerEntered = CompletableDeferred<Unit>()

        val cleanupJob = async(Dispatchers.Default) {
            locks.withLock(42L) {
                events.add("cleanup-start")
                cleanupEntered.complete(Unit)
                allowCleanupFinish.await()
                events.add("cleanup-end")
            }
        }
        cleanupEntered.await()

        val writerJob = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            locks.withLock(42L) {
                events.add("writer-start")
                writerEntered.complete(Unit)
                events.add("writer-end")
            }
        }

        // Writer must wait until cleanup exits the lock.
        assertFalse(writerEntered.isCompleted)
        allowCleanupFinish.complete(Unit)
        withTimeout(2_000L) {
            cleanupJob.await()
            writerJob.await()
        }

        assertEquals(
            listOf("cleanup-start", "cleanup-end", "writer-start", "writer-end"),
            events,
        )
    }

    @Test
    fun episodeLocksDoNotSerializeDifferentEpisodes() = runBlocking {
        val locks = EpisodeLocks()
        val ep1Entered = CompletableDeferred<Unit>()
        val ep2Entered = CompletableDeferred<Unit>()

        val job1 = async(Dispatchers.Default) {
            locks.withLock(1L) {
                ep1Entered.complete(Unit)
                withTimeout(2_000L) { ep2Entered.await() }
            }
        }
        val job2 = async(Dispatchers.Default) {
            locks.withLock(2L) {
                ep2Entered.complete(Unit)
                withTimeout(2_000L) { ep1Entered.await() }
            }
        }

        withTimeout(2_000L) {
            job1.await()
            job2.await()
        }
    }

    @Test
    fun rapidCancelAndReenqueueSkipsOldCleanupAndPreservesNewData() = runBlocking {
        val locks = EpisodeLocks()
        val validIds = mutableSetOf<Long>()
        val store = mutableSetOf("ep7|old-segment")
        val oldCleanupWaiting = CompletableDeferred<Unit>()
        val newWriterFinished = CompletableDeferred<Unit>()

        val newWriter = async(Dispatchers.Default) {
            validIds.add(7L) // re-enqueued before old cleanup enters lock
            locks.withLock(7L) {
                oldCleanupWaiting.complete(Unit)
                store.add("ep7|new-segment")
                newWriterFinished.complete(Unit)
            }
        }

        oldCleanupWaiting.await()
        val oldCleanup = async(Dispatchers.Default) {
            locks.withLock(7L) {
                if (shouldCleanupCancelledEpisode(7L, validIds.toSet())) {
                    store.clear()
                }
            }
        }

        withTimeout(2_000L) {
            newWriter.await()
            oldCleanup.await()
        }

        assertTrue("ep7|new-segment" in store)
    }

    @Test
    fun orphanScanIgnoresDedicatedIndexFlushAnchorKey() {
        val keys = listOf(CACHE_INDEX_FLUSH_KEY, "ep1|seg.ts", "ep2|seg.ts", "legacy-key")
        assertEquals(listOf("ep2|seg.ts", "legacy-key"), findOrphanCacheKeys(keys, setOf(1L)))
        assertEquals(listOf("ep1|seg.ts", "ep2|seg.ts", "legacy-key"), findOrphanCacheKeys(keys, emptySet()))
    }

    @Test
    fun generationGuardRejectsSupersededCleanups() {
        val gens = EpisodeGenerations()
        assertEquals(0L, gens.current(5L))

        val cancelGen1 = gens.next(5L) // 1: cancelled
        assertTrue(shouldCleanupGeneration(5L, cancelGen1, gens.current(5L), emptySet()))

        val requeueGen2 = gens.next(5L) // 2: re-enqueued
        assertFalse(shouldCleanupGeneration(5L, cancelGen1, gens.current(5L), setOf(5L)))
        assertFalse(shouldCleanupGeneration(5L, cancelGen1, gens.current(5L), emptySet()))

        val cancelGen3 = gens.next(5L) // 3: cancelled again
        assertTrue(requeueGen2 < cancelGen3)
        assertFalse(shouldCleanupGeneration(5L, cancelGen1, gens.current(5L), emptySet()))
        assertTrue(shouldCleanupGeneration(5L, cancelGen3, gens.current(5L), emptySet()))
    }

    @Test
    fun rapidDeleteRequeueAndCancelAllKeepOnlyOwningGeneration() = runBlocking {
        val locks = EpisodeLocks()
        val gens = EpisodeGenerations()
        val validIds = mutableSetOf<Long>()
        val store = mutableSetOf("ep10|new", "ep11|old")

        // ep10: delete (gen 1) -> rapid re-enqueue (gen 2)
        val ep10DeleteGen = gens.next(10L)
        val ep10RequeueGen = gens.next(10L)
        validIds.add(10L)
        assertTrue(ep10RequeueGen > ep10DeleteGen)

        // ep11: cancelAll (gen 1), stays removed
        val ep11CancelGen = gens.next(11L)

        val job10 = async(Dispatchers.Default) {
            locks.withLock(10L) {
                if (shouldCleanupGeneration(10L, ep10DeleteGen, gens.current(10L), validIds.toSet())) {
                    store.remove("ep10|new")
                }
            }
        }
        val job11 = async(Dispatchers.Default) {
            locks.withLock(11L) {
                if (shouldCleanupGeneration(11L, ep11CancelGen, gens.current(11L), validIds.toSet())) {
                    store.remove("ep11|old")
                }
            }
        }
        withTimeout(2_000L) {
            job10.await()
            job11.await()
        }

        assertEquals(setOf("ep10|new"), store)
    }
}
