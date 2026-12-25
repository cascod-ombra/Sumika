package io.github.cascodombra.sumika.download

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadPauseTest {
    @get:Rule val folder = TemporaryFolder()

    private fun chapter(id: Long) = DownloadItem(id, 12, "Series", "Ch. $id")

    @Test fun legacyAndFailedChaptersSurvivePauseAllAndReload() {
        val old = """[{"chapterId":1,"mangaId":12,"mangaTitle":"Series","chapterName":"Ch. 1","done":2,"total":8}]"""
        val original = Json.decodeFromString<List<DownloadItem>>(old)
        assertTrue(original.single().canRun)
        val control = QueueControl()
        val paused = control.pause(original + chapter(2).copy(error = "timeout"), null, true)
        assertFalse(paused.hasRunnable())
        assertEquals("timeout", paused.last().error)
        assertTrue(paused.retryFailed().first().paused)
        assertTrue(paused.retryFailed().last().canRun)
        val restored = restoreChapters(Json.decodeFromString(Json.encodeToString(paused))) { false }
        assertNull(restored.last().error)
        assertFalse(restored.hasRunnable())
        assertEquals(2, restored.first().done)
        assertTrue(selectNextChapters(restored, emptyMap(), 3).isEmpty())
        val resumed = control.pause(restored, 2, false)
        assertEquals(listOf(2L), selectNextChapters(resumed, emptyMap(), 3).map { it.chapterId })
        assertTrue(control.savedHold(resumed))
        assertTrue(control.pause(resumed, null, false).all { it.canRun })
        assertFalse(control.savedHold(resumed))
    }

    @Test fun holdAppliesOnlyToNewAutomaticItemsAndDropsWithTheLastPause() {
        val control = QueueControl()
        val one = control.pause(listOf(chapter(1), chapter(2)), 1, true)
        assertFalse(control.savedHold(one))
        assertTrue(one.last().canRun)
        assertEquals(one, control.pause(one, 99, false))
        val all = control.pause(one, null, true)
        val restored = QueueControl(control.savedHold(all))
        val auto = restored.enqueue(all, listOf(chapter(3)), emptySet(), automatic = true)
        assertTrue(auto.last().paused)
        val manual = restored.enqueue(auto, listOf(chapter(2), chapter(4)), emptySet(), automatic = false)
        assertEquals(listOf(2L, 4L), manual.filter { it.canRun }.map { it.chapterId })
        assertEquals(manual, restored.enqueue(manual, listOf(chapter(2)), emptySet(), automatic = true))
        assertTrue(restored.savedHold(manual))
        val kept = manual.filter { it.chapterId != 1L && it.chapterId != 3L }
        assertFalse(restored.savedHold(kept))
        assertTrue(restored.enqueue(kept, listOf(chapter(5)), emptySet(), automatic = true).last().canRun)
    }

    @Test fun cancellingAPausedChapterDetachesOnlyUnclaimedPartialFiles() {
        val dir = folder.newFolder("12", "1")
        val page = File(dir, "0").apply { writeText("partial") }
        val marker = File(dir, ".done")
        assertNull(detachPartial(dir, queued = true))
        marker.writeText("1")
        assertNull(detachPartial(dir, queued = false))
        assertTrue(page.exists())
        marker.delete()
        val detached = detachPartial(dir, queued = false)!!
        assertFalse(dir.exists())
        dir.mkdirs()
        page.writeText("new attempt")
        assertTrue(detached.deleteRecursively())
        assertEquals("new attempt", page.readText())
        assertFalse(detached.exists())
    }

    @Test fun leftoverDetachedFoldersAreSweptButPausedAndFinishedOnesAreKept() {
        val root = folder.newFolder("root")
        val paused = File(root, "12/1").apply { mkdirs() }.let { File(it, "0").apply { writeText("page") } }
        val left = File(root, "12/2").apply { mkdirs() }
        File(left, "0").writeText("partial")
        assertNotNull(detachPartial(left, queued = false))
        assertEquals(2, File(root, "12").list()!!.size)
        deleteDetached(root)
        assertEquals(listOf("1"), File(root, "12").list()!!.toList())
        assertTrue(paused.exists())
        deleteDetached(File(root, "missing"))
    }

    @Test fun aCutReadAfterFastResumeNeverRetriesAndOnlyMissingPagesAreFetched() = runBlocking {
        withTimeout(5_000) {
            val dir = folder.newFolder()
            val blocked = CompletableDeferred<Unit>()
            val cut = CompletableDeferred<Unit>()
            val fetched = mutableListOf<Int>()
            val retries = mutableListOf<Long>()
            val control = QueueControl()
            var queue = listOf(chapter(1))
            suspend fun download(interrupt: Boolean) = downloadChapterPages(
                dir, 3, initialImageUrl = { "page-$it" }, resolveImageUrl = { error("unexpected refresh") },
                fetchImage = { index, _, save ->
                    fetched += index
                    if (index == 1 && interrupt) {
                        blocked.complete(Unit)
                        withContext(NonCancellable) { cut.await() }
                        throw IOException("Canceled")
                    }
                    save(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()).inputStream())
                },
                validator = { validateImageFile(it) }, globalLimiter = Semaphore(1), maxPagesPerChapter = 1,
                isCancelled = { !queue.hasRunnable() }, delayFn = { retries += it }, onProgress = { _, _ -> },
            )
            val old = launch { download(true) }
            blocked.await()
            queue = control.pause(queue, 1, true)
            old.cancel()
            assertTrue(File(dir, "0").isFile)
            queue = control.pause(queue, 1, false)
            cut.complete(Unit)
            old.join()
            assertTrue(old.isCancelled)
            assertTrue(retries.isEmpty())
            assertEquals(1, download(false).reusedPages)
            assertEquals(listOf(0, 1, 1, 2), fetched)
        }
    }
}
