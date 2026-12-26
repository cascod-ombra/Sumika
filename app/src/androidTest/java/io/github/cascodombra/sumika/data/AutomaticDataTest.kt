package io.github.cascodombra.sumika.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import io.github.cascodombra.sumika.tracking.Service
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What automatic downloads and the progress from the accounts write, on a database of its own that is thrown away. */
class AutomaticDataTest {
    private val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, SumikaDatabase::class.java).build()

    @After fun close() = db.close()

    private suspend fun manga() = db.manga().insert(MangaEntity(source = 1, url = "/m", title = "M", favorite = true, dateAdded = 10, autoDownload = 20))
    private fun chapter(id: Long, url: String, number: Float, at: Long = 100) =
        ChapterEntity(mangaId = id, url = url, name = url, number = number, scanlator = null, dateUpload = 0, sourceOrder = 0, dateFetch = at)

    @Test fun out_of_the_library_turns_it_off() = runBlocking {
        val id = manga()
        db.manga().setFavorite(id, true, 30)
        assertEquals(20L, db.manga().get(id)!!.autoDownload)
        db.manga().setFavorite(id, false, 40)
        assertEquals(0L, db.manga().get(id)!!.autoDownload)
        assertTrue(db.manga().autoDownloadsOnce().isEmpty())
    }

    @Test fun a_handled_chapter_stays_handled_when_the_site_changes_its_links() = runBlocking {
        val id = manga()
        db.chapters().sync(id, listOf(chapter(id, "/1", 1f), chapter(id, "/2", 2f)))
        db.chapters().setAutoQueued(db.chapters().list(id).map { it.id })
        db.chapters().sync(id, listOf(chapter(id, "/new/1", 1f, 200), chapter(id, "/new/2", 2f, 200)))
        assertEquals(listOf(true, true), db.chapters().list(id).map { it.autoQueued })
    }

    @Test fun progress_only_goes_forward_and_leaves_history_alone() = runBlocking {
        val id = manga()
        db.chapters().sync(id, listOf(-1f, 0f, 1f, 2f, 2.5f, 3f, 4f).mapIndexed { i, n -> chapter(id, "/$i", n) })
        val dao = db.tracks()
        assertEquals(3, dao.markChapters(id, -1, 2))
        val read = db.chapters().list(id).filter { it.read }
        assertEquals(setOf(0f, 1f, 2f), read.map { it.number }.toSet())
        assertTrue(read.all { it.lastReadAt == 0L && it.readMillis == 0L })
    }

    @Test fun what_sumika_sent_does_not_come_back() = runBlocking {
        val dao = db.tracks()
        suspend fun link() = dao.observe(1, "manga").first().single()
        dao.link(Track(1, "manga", Service.MAL, 5, 7, "M", "reading", 3, 0.0, 0))
        // Never brought here: an upload does not count as such.
        dao.synced(1, "manga", Service.MAL, 5, 7, 4, "reading", 0, before = 3)
        assertEquals(-1, link().pulled)
        dao.setPulled(1, "manga", Service.MAL, 5, 7, 4, "reading")
        dao.synced(1, "manga", Service.MAL, 5, 7, 9, "reading", 0, before = 4)
        assertEquals(9, link().pulled)
        // Read elsewhere up to 12 in the meantime: that still has to come.
        dao.synced(1, "manga", Service.MAL, 5, 7, 14, "reading", 0, before = 12)
        assertEquals(9, link().pulled)
        // Lowered on the site: shown as it is, but nothing is marked twice.
        dao.setPulled(1, "manga", Service.MAL, 5, 7, 2, "reading")
        assertEquals(9 to 2, link().let { it.pulled to it.progress })
        assertNull(dao.pulled(1, "manga", Service.MAL, 5, 8))
    }

    @Test fun read_elsewhere_before_the_source_had_it() = runBlocking {
        val id = manga()
        db.chapters().sync(id, listOf(chapter(id, "/1", 1f), chapter(id, "/2", 2f)), readUpTo = 4)
        db.chapters().sync(id, (1..6).map { chapter(id, "/$it", it.toFloat(), 200) } + chapter(id, "/x", -1f, 200), readUpTo = 4)
        val all = db.chapters().list(id)
        assertEquals(setOf(1f, 2f, 3f, 4f), all.filter { it.read }.map { it.number }.toSet())
        // Not news either: neither notified nor downloaded by itself.
        assertTrue(all.filter { it.number in 3f..4f }.all { it.dateFetch == 0L })
        assertEquals(200L, all.single { it.number == 5f }.dateFetch)
        // Put back to unread by hand, it stays unread at the next check.
        db.chapters().sync(id, listOf(chapter(id, "/5", 5f, 300)), readUpTo = 9)
        assertEquals(false, db.chapters().list(id).single().read)
    }

    @Test fun a_series_the_account_did_not_have() = runBlocking {
        val dao = db.tracks()
        dao.link(Track(2, "manga", Service.MAL, 5, 8, "N", "", 0, 0.0, 0))
        dao.setAbsent(2, "manga", Service.MAL, 5, 8)
        dao.synced(2, "manga", Service.MAL, 5, 8, 50, "reading", 0, before = 0)
        // What Sumika sent does not come back as read elsewhere.
        assertEquals(50, dao.of(2, "manga").single().pulled)
    }

    @Test fun a_series_moved_to_another_source_keeps_its_categories() = runBlocking {
        suspend fun anime(url: String) = db.anime().insert(AnimeEntity(source = 1, url = url, title = url))
        val (a, b, bare) = listOf(anime("/a"), anime("/b"), anime("/c"))
        val dao = db.animeCategories()
        val hidden = dao.insert(AnimeCategoryEntity(name = "Hidden", hidden = true))
        val other = dao.insert(AnimeCategoryEntity(name = "Other"))
        dao.setCategories(a, listOf(hidden))
        dao.setCategories(b, listOf(other))
        // Nothing to bring: what the new one has stays.
        dao.carry(bare, b)
        assertEquals(listOf(other), dao.categoriesOf(b))
        // Hidden stays hidden, onto a visible series and from one.
        dao.carry(a, b)
        assertEquals(listOf(hidden), dao.categoriesOf(b))
        dao.setCategories(bare, listOf(other))
        dao.carry(bare, b)
        assertEquals(listOf(hidden), dao.categoriesOf(b))
    }

    @Test fun an_empty_list_from_the_source_deletes_nothing() = runBlocking {
        val id = manga()
        val read = chapter(id, "/1", 1f).copy(read = true, readMillis = 50)
        // Nothing yet: an empty list is fine.
        db.chapters().sync(id, emptyList())
        db.chapters().sync(id, listOf(read))
        assertTrue(runCatching { db.chapters().sync(id, emptyList()) }.exceptionOrNull() is EmptySourceList)
        assertEquals(50L, db.chapters().list(id).single().readMillis)

        val anime = db.anime().insert(AnimeEntity(source = 1, url = "/a", title = "A"))
        db.episodes().sync(anime, emptyList())
        db.episodes().sync(anime, listOf(EpisodeEntity(animeId = anime, url = "/1", name = "1", number = 1f, scanlator = null, dateUpload = 0, sourceOrder = 0, dateFetch = 0, seen = true)))
        assertTrue(runCatching { db.episodes().sync(anime, emptyList()) }.exceptionOrNull() is EmptySourceList)
        assertTrue(db.episodes().list(anime).single().seen)
    }
}
