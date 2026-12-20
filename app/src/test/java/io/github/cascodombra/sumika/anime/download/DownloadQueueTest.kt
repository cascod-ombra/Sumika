package io.github.cascodombra.sumika.anime.download

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadQueueTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun failedItemMovesToEndWithError() {
        val initial = listOf(
            QueuedEpisode(episodeId = 1L, animeId = 10L),
            QueuedEpisode(episodeId = 2L, animeId = 10L),
            QueuedEpisode(episodeId = 3L, animeId = 10L),
        )
        val afterFirstFail = moveFailedToEnd(initial, episodeId = 1L, errorMessage = "HTTP 503")
        assertEquals(
            listOf(
                QueuedEpisode(episodeId = 2L, animeId = 10L, error = null),
                QueuedEpisode(episodeId = 3L, animeId = 10L, error = null),
                QueuedEpisode(episodeId = 1L, animeId = 10L, error = "HTTP 503"),
            ),
            afterFirstFail,
        )

        val afterSecondFail = moveFailedToEnd(afterFirstFail, episodeId = 2L, errorMessage = "Timeout")
        assertEquals(
            listOf(
                QueuedEpisode(episodeId = 3L, animeId = 10L, error = null),
                QueuedEpisode(episodeId = 1L, animeId = 10L, error = "HTTP 503"),
                QueuedEpisode(episodeId = 2L, animeId = 10L, error = "Timeout"),
            ),
            afterSecondFail,
        )
    }

    @Test
    fun enqueueSkipsDuplicatesAndAlreadyDownloaded() {
        val current = listOf(QueuedEpisode(episodeId = 1L, animeId = 10L))
        val updated = enqueueQueueItems(
            current = current,
            downloadedIds = setOf(2L),
            animeId = 10L,
            episodeIds = listOf(1L, 2L, 3L, 3L, 4L),
        )
        assertEquals(listOf(1L, 3L, 4L), updated.map { it.episodeId })
    }

    @Test
    fun queueJsonRoundTrip() {
        val queue = listOf(
            QueuedEpisode(episodeId = 11L, animeId = 1L),
            QueuedEpisode(episodeId = 12L, animeId = 1L, error = "Network error"),
        )
        val decoded = json.decodeFromString<List<QueuedEpisode>>(json.encodeToString(queue))
        assertEquals(queue, decoded)
    }

    @Test
    fun retryClearsErrorsWithoutChangingQueueOrder() {
        val queue = listOf(
            QueuedEpisode(episodeId = 3L, animeId = 10L),
            QueuedEpisode(episodeId = 1L, animeId = 10L, error = "HTTP 503"),
            QueuedEpisode(episodeId = 2L, animeId = 10L, error = "Timeout"),
        )
        val afterSingle = clearQueueError(queue, episodeId = 1L)
        assertEquals(
            listOf(
                QueuedEpisode(episodeId = 3L, animeId = 10L, error = null),
                QueuedEpisode(episodeId = 1L, animeId = 10L, error = null),
                QueuedEpisode(episodeId = 2L, animeId = 10L, error = "Timeout"),
            ),
            afterSingle,
        )

        val afterAll = clearAllQueueErrors(queue)
        assertEquals(
            listOf(
                QueuedEpisode(episodeId = 3L, animeId = 10L, error = null),
                QueuedEpisode(episodeId = 1L, animeId = 10L, error = null),
                QueuedEpisode(episodeId = 2L, animeId = 10L, error = null),
            ),
            afterAll,
        )
    }
}
