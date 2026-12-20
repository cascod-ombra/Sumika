package io.github.cascodombra.sumika.download

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadSchedulerTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun item(id: Long, sourceId: Long, error: String? = null, done: Int = 0, total: Int = 0) =
        DownloadItem(
            chapterId = id,
            mangaId = sourceId * 10,
            mangaTitle = "Series $sourceId",
            chapterName = "Ch. $id",
            done = done,
            total = total,
            error = error,
            sourceId = sourceId,
        )

    @Test
    fun limitOneStartsOnlyFirstItem() {
        val queue = listOf(item(1, 100), item(2, 200), item(3, 100))
        assertEquals(
            listOf(1L),
            selectNextChapters(queue, active = emptyMap(), limit = 1).map { it.chapterId },
        )
    }

    @Test
    fun respectsPerSourceCapAndFillsFromLaterSources() {
        val queue = listOf(
            item(1, 100),
            item(2, 100),
            item(3, 100),
            item(4, 200),
            item(5, 200),
            item(6, 200),
            item(7, 300),
        )
        assertEquals(
            listOf(1L, 2L, 4L, 5L, 7L),
            selectNextChapters(queue, active = emptyMap(), limit = 5).map { it.chapterId },
        )
    }

    @Test
    fun singleSourceNeverExceedsCapEvenWithHigherLimit() {
        val queue = listOf(item(1, 100), item(2, 100), item(3, 100), item(4, 100))
        assertEquals(
            listOf(1L, 2L),
            selectNextChapters(queue, active = emptyMap(), limit = 5).map { it.chapterId },
        )
    }

    @Test
    fun accountsForAlreadyActiveChaptersAndSources() {
        val queue = listOf(
            item(1, 100),
            item(2, 100),
            item(3, 100),
            item(4, 200),
            item(5, 200),
            item(6, 300),
        )
        val active = mapOf(1L to 100L, 2L to 100L)
        assertEquals(
            listOf(4L, 5L),
            selectNextChapters(queue, active = active, limit = 4).map { it.chapterId },
        )
    }

    @Test
    fun returnsEmptyWhenAtLimit() {
        val queue = listOf(item(4, 200), item(5, 300))
        val active = mapOf(1L to 100L, 2L to 100L, 3L to 200L)
        assertEquals(
            emptyList<DownloadItem>(),
            selectNextChapters(queue, active = active, limit = 3),
        )
    }

    @Test
    fun skipsErroredAndActiveItemsInQueueOrder() {
        val queue = listOf(
            item(1, 100, error = "HTTP 503"),
            item(2, 100),
            item(3, 200),
            item(4, 100),
            item(5, 100),
        )
        val active = mapOf(2L to 100L)
        assertEquals(
            listOf(3L, 4L),
            selectNextChapters(queue, active = active, limit = 3).map { it.chapterId },
        )
    }

    @Test
    fun keepsQueueOrderWhenSlotsOpenForCappedSource() {
        val queue = listOf(
            item(1, 100),
            item(2, 100),
            item(3, 100),
            item(4, 200),
        )
        val active = mapOf(1L to 100L, 4L to 200L)
        assertEquals(
            listOf(2L),
            selectNextChapters(queue, active = active, limit = 3).map { it.chapterId },
        )
    }

    @Test
    fun unknownSourceItemsStillCountTowardGlobalLimit() {
        val queue = listOf(item(1, 0L), item(2, 0L), item(3, 100L), item(4, 100L))
        assertEquals(
            listOf(1L, 2L, 3L),
            selectNextChapters(queue, active = emptyMap(), limit = 3).map { it.chapterId },
        )
        assertEquals(
            listOf(2L, 3L),
            selectNextChapters(queue, active = mapOf(1L to 0L), limit = 3).map { it.chapterId },
        )
    }

    @Test
    fun nonPositiveLimitCoercesToOne() {
        val queue = listOf(item(1, 100), item(2, 200))
        assertEquals(
            listOf(1L),
            selectNextChapters(queue, active = emptyMap(), limit = 0).map { it.chapterId },
        )
    }

    @Test
    fun legacyQueueJsonWithoutSourceIdDeserializesSafely() {
        val legacy = """[{"chapterId":7,"mangaId":42,"mangaTitle":"One","chapterName":"Ch. 1"}]"""
        val decoded = json.decodeFromString<List<DownloadItem>>(legacy)
        assertEquals(1, decoded.size)
        assertEquals(0L, decoded[0].sourceId)
        assertEquals(7L, decoded[0].chapterId)
    }

    @Test
    fun summarizeActiveHandlesEmptySingleAndMultiple() {
        assertNull(summarizeActive(emptyList()))

        val single = summarizeActive(listOf(item(1, 100, done = 3, total = 12)))!!
        assertEquals(1, single.activeCount)
        assertEquals("Series 100", single.singleTitle)
        assertEquals("Ch. 1", single.singleChapter)
        assertEquals(3, single.singleDone)
        assertEquals(12, single.singleTotal)
        assertEquals(25, single.percent)

        val multiKnown = summarizeActive(
            listOf(
                item(1, 100, done = 10, total = 20),
                item(2, 200, done = 0, total = 0),
            ),
        )!!
        assertEquals(2, multiKnown.activeCount)
        assertEquals(25, multiKnown.percent)

        val multiPending = summarizeActive(
            listOf(
                item(1, 100, done = 0, total = 0),
                item(2, 200, done = 0, total = 0),
            ),
        )!!
        assertEquals(2, multiPending.activeCount)
        assertNull(multiPending.percent)
    }
}
