package io.github.cascodombra.sumika.work

import io.github.cascodombra.sumika.download.DownloadItem
import io.github.cascodombra.sumika.download.summarizeActive
import org.junit.Assert.*
import org.junit.Test

class DownloadActionsTest {
    @Test fun onlyTheDrawnItemCanBePausedIndividually() {
        val item = DownloadItem(42, 3, "Private", "Chapter", discreet = true)
        val single = summarizeActive(listOf(item))!!
        assertNull(single.singleTitle)
        assertNull(single.singleChapter)
        assertEquals(PauseActions(42, false), single.actions)
        assertEquals(PauseActions(42, true), summarizeActive(listOf(item), runnable = 2)!!.actions)
        assertEquals(PauseActions(null, true), summarizeActive(listOf(item, item.copy(chapterId = 43)))!!.actions)
        assertEquals(PauseActions(), pauseActions(emptyList(), 3))
    }

    @Test fun hiddenAndDiscreetNamesAreSuppressedTogether() {
        assertNull(visibleDownloadName(false, 7, setOf(7), "Series", "Episode"))
        assertNull(visibleDownloadName(true, 7, emptySet(), "Series", "Episode"))
        assertEquals("Series · Episode", visibleDownloadName(false, 7, setOf(8), "Series", "Episode"))
    }

    @Test fun aResumeTapCountsForItsQueueOnlyAndForAFewSeconds() {
        var now = 5L
        val manga = NotificationTap { now }
        val anime = NotificationTap { now }
        assertFalse(manga.justHappened())
        manga.happened()
        assertTrue(manga.justHappened())
        assertFalse(anime.justHappened())
        now += 7_999
        assertTrue(manga.justHappened())
        now += 1
        assertFalse(manga.justHappened())
        assertNotSame(DownloadKind.MANGA.resumeTap, DownloadKind.ANIME.resumeTap)
    }

    @Test fun intentIdentityIncludesQueueOperationAndFullId() {
        val commands = DownloadKind.entries.flatMap { kind ->
            listOf(true, false).flatMap { resume ->
                listOf(null, 1L, 1L shl 32, Long.MAX_VALUE).map { DownloadCommand(kind, resume, it) }
            }
        }
        assertEquals(commands.size, commands.map { it.action }.toSet().size)
        for (command in commands) assertEquals(command, DownloadCommand.parse(command.action))
        assertNull(DownloadCommand.parse("MANGA/pause/bad"))
        assertNull(DownloadCommand.parse("ANIME/pause/"))
        assertNull(DownloadCommand.parse("OTHER/pause/all"))
        assertNull(DownloadCommand.parse(null))
    }
}
