package io.github.cascodombra.sumika.anime.download

import io.github.cascodombra.sumika.download.QueueControl
import io.github.cascodombra.sumika.download.hasRunnable
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class EpisodePauseTest {
    @Test fun oldJsonProgressHoldAndRetries() {
        val old = """[{"episodeId":1,"animeId":9},{"episodeId":2,"animeId":9,"error":"failed"}]"""
        val queue = Json.decodeFromString<List<QueuedEpisode>>(old)
        assertTrue(queue.first().canRun)
        assertEquals(0, queue.first().progress)
        val control = QueueControl()
        val paused = snapshotProgress(control.pause(queue, null, true), mapOf(1L to 61))
        val restored = Json.decodeFromString<List<QueuedEpisode>>(Json.encodeToString(paused))
        assertFalse(restored.hasRunnable())
        assertEquals("failed", restored.last().error)
        assertEquals(EpisodeDownload.Queued(61, paused = true), AnimeDownloads.buildState(restored, emptyMap(), emptyMap())[1L])
        val afterRetry = clearQueueError(restored, 2)
        assertTrue(afterRetry.last().canRun)
        assertTrue(afterRetry.first().paused)
        assertEquals(afterRetry, clearAllQueueErrors(restored))
        val next = QueueControl(control.savedHold(restored))
        val automatic = enqueueQueueItems(restored, emptySet(), 9, listOf(3), automatic = true, control = next)
        assertFalse(automatic.hasRunnable())
        val manual = enqueueQueueItems(automatic, emptySet(), 9, listOf(1, 4), control = next)
        assertEquals(listOf(1L, 4L), manual.filter { it.canRun }.map { it.episodeId })
        assertEquals(61, manual.first().progress)
        val resumed = next.pause(manual, 3, false)
        assertTrue(next.savedHold(resumed))
        val ready = next.pause(resumed, null, false)
        assertFalse(next.savedHold(ready))
        assertFalse(ready[1].canRun)
        assertTrue(enqueueQueueItems(ready, emptySet(), 9, listOf(5), automatic = true, control = next).last().canRun)
    }

    @Test fun pausedEpisodeRangesStayUntilCancelledWithoutAnActiveRequest() {
        val queue = listOf(QueuedEpisode(1, 9, paused = true), QueuedEpisode(10, 9))
        val keys = mutableSetOf("ep1|segment", "ep1|audio", "ep10|segment")
        assertTrue(findOrphanCacheKeys(keys, queue.mapTo(HashSet()) { it.episodeId }).isEmpty())
        assertEquals(2, removeEpisodeRanges(1, keys) { keys.remove(it) })
        assertEquals(setOf("ep10|segment"), keys)
        assertEquals(0, removeEpisodeRanges(1, keys) { error("already removed") })
    }

    @Test fun freedSlotsWakeForResumeAndEnqueueWithoutWaitingForA() = runBlocking {
        withTimeout(5_000) {
            val control = QueueControl()
            val queue = MutableStateFlow((1L..3L).map { QueuedEpisode(it, 9) })
            val changed = Channel<Unit>(Channel.CONFLATED)
            val starts = Channel<Pair<Long, Job>>(Channel.UNLIMITED)
            val finishing = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val drain = launch {
                drainEpisodes(3, changed, { queue.value }) { item ->
                    val job = currentCoroutineContext().job
                    starts.send(item.episodeId to job)
                    try {
                        awaitCancellation()
                    } finally {
                        if (item.episodeId == 2L && !release.isCompleted) {
                            finishing.complete(Unit)
                            withContext(NonCancellable) { release.await() }
                        }
                    }
                }
            }
            val jobs = List(3) { starts.receive() }.toMap()
            try {
                queue.value = control.pause(control.pause(queue.value, 2, true), 3, true)
                jobs.getValue(2).cancel()
                jobs.getValue(3).cancelAndJoin()
                finishing.await()
                queue.value = control.pause(queue.value, 2, false) + QueuedEpisode(4, 9)
                changed.send(Unit)
                // The old B is still unwinding. Only D can take the free slot.
                assertEquals(4L, starts.receive().first)
                assertFalse(attemptCanRun(jobs.getValue(2), queue.value[1]))
                release.complete(Unit)
                assertEquals(2L, starts.receive().first)
                assertTrue(jobs.getValue(1).isActive)
            } finally {
                release.complete(Unit)
                drain.cancelAndJoin()
            }
        }
    }

    @Test fun resumeSignalsAnIdleSlotWhileAnotherEpisodeStaysActive() = runBlocking {
        withTimeout(5_000) {
            val queue = MutableStateFlow(listOf(QueuedEpisode(1, 9), QueuedEpisode(2, 9, paused = true)))
            val changed = Channel<Unit>(Channel.CONFLATED)
            val started = Channel<Long>(Channel.UNLIMITED)
            val drain = launch {
                drainEpisodes(2, changed, { queue.value }) { item ->
                    started.send(item.episodeId)
                    awaitCancellation()
                }
            }
            assertEquals(1L, started.receive())
            queue.value = QueueControl().pause(queue.value, 2, false)
            changed.send(Unit)
            assertEquals(2L, started.receive())
            drain.cancelAndJoin()
        }
    }

    @Test fun pausingTheLastEpisodeEndsTheDrainAndDoesNotRestartIt() = runBlocking {
        withTimeout(5_000) {
            val queue = MutableStateFlow(listOf(QueuedEpisode(1, 9)))
            val changed = Channel<Unit>(Channel.CONFLATED)
            val started = CompletableDeferred<Job>()
            val drain = launch {
                drainEpisodes(3, changed, { queue.value }) {
                    started.complete(currentCoroutineContext().job)
                    awaitCancellation()
                }
            }
            val job = started.await()
            queue.value = QueueControl().pause(queue.value, null, true)
            job.cancel()
            changed.send(Unit)
            drain.join()
            assertTrue(job.isCompleted)
            drainEpisodes(3, changed, { queue.value }) { error("paused queue started") }
        }
    }

    @Test fun cancellationCutsAStalledSocketEvenAfterImmediateResume() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start()
            val attempt = Job()
            val stopped = CompletableDeferred<Unit>()
            val client = OkHttpClient().forAttempt(attempt) { stopped.complete(Unit) }
            val read = async(Dispatchers.IO) {
                try {
                    client.newCall(Request.Builder().url(server.url("/segment")).build()).execute().close()
                    error("expected connection to be cut")
                } catch (e: IOException) {
                    e
                }
            }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(3, TimeUnit.SECONDS) })
            attempt.cancel()
            val resumed = QueuedEpisode(1, 9)
            withTimeout(3_000) {
                stopped.await()
                assertTrue(isRetryableDownloadError(read.await()))
                assertFalse(attemptCanRun(attempt, resumed))
            }
        }
    }
}
