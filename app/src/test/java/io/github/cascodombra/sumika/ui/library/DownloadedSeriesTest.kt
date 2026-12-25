package io.github.cascodombra.sumika.ui.library

import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.MangaEntity
import io.github.cascodombra.sumika.download.SeriesFiles
import io.github.cascodombra.sumika.download.chaptersOnDisk
import io.github.cascodombra.sumika.download.deleteDetached
import io.github.cascodombra.sumika.download.detachFinished
import io.github.cascodombra.sumika.download.finishedDirs
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadedSeriesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun chapter(path: String, bytes: Int, done: Boolean = true) = File(folder.root, path).apply {
        mkdirs()
        File(this, "001.jpg").writeBytes(ByteArray(bytes))
        if (done) File(this, ".done").writeText("1")
    }

    @Test fun onlyFinishedChaptersAreFoundOnDisk() {
        chapter("7/1", 100)
        chapter("7/2", 50, done = false)
        chapter("7/3.x.cancelled", 50)
        chapter("8/4", 50, done = false)
        chapter("other/5", 50)
        File(folder.root, "file").writeText("x")
        assertEquals(mapOf(7L to mapOf(1L to 101L)), chaptersOnDisk(folder.root))
        assertTrue(chaptersOnDisk(File(folder.root, "missing")).isEmpty())
    }

    @Test fun onlyTheConfirmedChaptersAreTaken() {
        chapter("7/1", 10); chapter("7/2", 10); chapter("7/3", 10, done = false); chapter("7/4.x.cancelled", 10)
        val series = File(folder.root, "7")
        // 3 is still downloading; 2 finished after the question was asked.
        assertEquals(listOf("1"), finishedDirs(series, setOf(1, 3, 4)).map { it.name })
        assertEquals(setOf("1", "2"), finishedDirs(series, null).map { it.name }.toSet())
        assertTrue(finishedDirs(File(folder.root, "none"), null).isEmpty())
    }

    @Test fun aDetachedFinishedChapterIsGoneAtOnceAndSweptLater() {
        val dir = chapter("7/1", 10)
        val kept = chapter("7/2", 10)
        val moved = detachFinished(dir)!!
        assertFalse(dir.exists())
        assertEquals(setOf(2L), chaptersOnDisk(folder.root).getValue(7).keys)
        deleteDetached(folder.root)
        assertFalse(moved.exists())
        assertTrue(kept.exists())
    }

    @Test fun seriesGoByTitleAndUnlistedChaptersComeLastWithoutAName() {
        val manga = listOf(
            MangaEntity(id = 1, source = 1, url = "a", title = "beta", favorite = true),
            MangaEntity(id = 2, source = 1, url = "b", title = "Alpha"),
        )
        // The source lists the newest first.
        val chapters = listOf(
            ChapterEntity(id = 10, mangaId = 1, url = "10", name = "Ch. 10", number = 10f, sourceOrder = 0),
            ChapterEntity(id = 11, mangaId = 1, url = "2", name = "Ch. 2", number = 2f, sourceOrder = 1),
            ChapterEntity(id = 12, mangaId = 1, url = "x2", name = "Extra B", number = -1f, sourceOrder = 2),
            ChapterEntity(id = 13, mangaId = 1, url = "x1", name = "Extra A", number = -1f, sourceOrder = 3),
        )
        val disk = mapOf(1L to mapOf(99L to 5L, 10L to 1L, 11L to 2L, 12L to 3L, 13L to 4L), 2L to mapOf(20L to 7L), 3L to mapOf(30L to 9L))
        val result = downloadedSeries(disk, manga, chapters)
        assertEquals(listOf("Alpha", "beta", null), result.map { it.title })
        assertEquals(listOf(false, true, false), result.map { it.inLibrary })
        assertEquals(listOf("Extra A", "Extra B", "Ch. 2", "Ch. 10", null), result[1].chapters.map { it.name })
        assertEquals(SeriesFiles(5, 15), result[1].files)
        assertNull(result[0].chapters.single().name)
    }
}
