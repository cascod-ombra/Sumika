package io.github.cascodombra.sumika.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncognitoTest {
    private val manga = MangaEntity(id = 1, source = 9, url = "/a", title = "A", favorite = true, dateAdded = 100, readMillis = 5000, lastReadAt = 900)
    private fun chapter(id: Long, fetched: Long = 0) =
        ChapterEntity(id = id, mangaId = 1, url = "/$id", name = "Ch $id", dateFetch = fetched, read = true, bookmark = true, lastPage = 7, pageCount = 20, lastReadAt = 800, readMillis = 3000)

    @After fun off() = Incognito.set(false)

    @Test fun `off, everything is as saved`() {
        assertEquals(manga, manga.seenIn(null))
        assertEquals(chapter(5), chapter(5).seenIn(null))
    }

    @Test fun `on, a series read before looks new but keeps its bookmarks`() {
        val c = chapter(5).seenIn(Shelf())
        assertFalse(c.read); assertEquals(0, c.lastPage); assertEquals(0, c.pageCount); assertEquals(0L, c.lastReadAt); assertEquals(0L, c.readMillis)
        assertTrue(c.bookmark)
        val m = manga.seenIn(Shelf())
        assertEquals(0L, m.lastReadAt); assertEquals(0L, m.readMillis); assertTrue(m.favorite)
    }

    @Test fun `the session shows its own progress`() {
        val c = chapter(5)
        val shelf = Shelf().progress(5, c.blank(), 3, 20, false, 1000).addTime(5, c.blank(), 4000, 1001)
        val seen = c.seenIn(shelf)
        assertFalse(seen.read); assertEquals(3, seen.lastPage); assertEquals(20, seen.pageCount); assertEquals(4000L, seen.readMillis)
        assertEquals(4000L, manga.seenIn(shelf).readMillis)
        assertEquals(listOf(1L), shelf.recent(10))
        assertEquals(5L, shelf.lastItem(1)!!.key)
    }

    @Test fun `going back a page does not make a finished chapter unread`() {
        val b = chapter(5).blank()
        assertTrue(Shelf().progress(5, b, 19, 20, true, 1).progress(5, b, 2, 20, false, 2).items[5]!!.done)
    }

    @Test fun `marking by hand and undoing it`() {
        val b = listOf(5L, 6L).associateWith { chapter(it).blank() }
        val done = Shelf().setDone(b, true)
        assertEquals(2 to 0, done.done(1, 100))
        val undone = done.progress(5, b[5]!!, 4, 20, false, 1).setDone(mapOf(5L to b[5]!!), false)
        assertEquals(0L, undone.items[5]!!.position)
        assertEquals(1, undone.done(1, 100).first)
        // Marked only: it is not history.
        assertTrue(done.recent(10).isEmpty()); assertNull(done.lastItem(1))
    }

    @Test fun `library counts leave out what the session read`() {
        val row = LibraryRow(manga, total = 10, unread = 10, fresh = 3, latestUpload = null)
        val shelf = Shelf().setDone(mapOf(5L to chapter(5, fetched = 50).blank(), 6L to chapter(6, fetched = 200).blank()), true)
        val seen = row.seenIn(shelf)
        assertEquals(8, seen.unread); assertEquals(2, seen.fresh)
        assertEquals(10, row.seenIn(Shelf()).unread)
    }

    @Test fun `removing a series from the session's history`() {
        val b = chapter(5).blank()
        val shelf = Shelf().progress(5, b, 19, 20, true, 1).addTime(5, b, 1000, 2)
        assertTrue(shelf.clear(1, forget = false).recent(10).isEmpty())
        assertTrue(shelf.clear(1, forget = false).items[5]!!.done)
        assertTrue(shelf.clear(1, forget = true).items.isEmpty())
        assertEquals(shelf, shelf.clear(2, forget = true))
    }

    @Test fun `each session starts empty and nothing is kept after it`() {
        val b = chapter(5).blank()
        Incognito.set(true)
        val first = Incognito.session.value!!.id
        Incognito.updateManga { it.addTime(5, b, 1000, 1) }
        Incognito.set(true) // already on: the same session goes on
        assertEquals(1, Incognito.session.value!!.manga.recent(5).size)
        assertTrue(Incognito.session.value!!.anime.series.isEmpty())
        Incognito.set(false)
        Incognito.updateManga { it.addTime(5, b, 1000, 1) } // saved late, by a reader still closing
        assertNull(Incognito.session.value)
        Incognito.set(true)
        assertTrue(Incognito.session.value!!.manga.series.isEmpty())
        assertTrue(Incognito.session.value!!.id != first)
        Incognito.updateManga(first) { it.addTime(5, b, 1000, 1) } // saved late, when the next session is already on
        assertTrue(Incognito.session.value!!.manga.series.isEmpty())
    }
}
