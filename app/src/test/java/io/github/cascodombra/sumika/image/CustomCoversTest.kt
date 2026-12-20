package io.github.cascodombra.sumika.image

import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.data.EpisodeUpdateRow
import io.github.cascodombra.sumika.data.MangaEntity
import io.github.cascodombra.sumika.data.SeriesStat
import io.github.cascodombra.sumika.data.UpdateRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CustomCoversTest {

    @Test
    fun effectiveCover_prefersCustomCoverOverThumbnail() {
        assertEquals(
            "/data/files/covers/manga-1.jpg",
            effectiveCover("/data/files/covers/manga-1.jpg", "https://example.com/thumb.jpg"),
        )
    }

    @Test
    fun effectiveCover_fallsBackWhenCustomCoverIsNullOrBlank() {
        assertEquals("https://example.com/thumb.jpg", effectiveCover(null, "https://example.com/thumb.jpg"))
        assertEquals("https://example.com/thumb.jpg", effectiveCover("", "https://example.com/thumb.jpg"))
        assertEquals("https://example.com/thumb.jpg", effectiveCover("   ", "https://example.com/thumb.jpg"))
    }

    @Test
    fun effectiveCover_returnsNullWhenBothMissingOrBlank() {
        assertNull(effectiveCover(null, null))
        assertNull(effectiveCover("", "   "))
    }

    @Test
    fun effectiveCover_withExistenceCheckFallsBackWhenLocalFileMissing() {
        val custom = "/data/files/covers/manga-7.jpg"
        val thumb = "https://example.com/thumb.jpg"
        assertEquals(thumb, effectiveCover(custom, thumb) { false })
        assertEquals(custom, effectiveCover(custom, thumb) { it == custom })
    }

    @Test
    fun effectiveCover_withExistenceCheckDoesNotCheckRemoteUrls() {
        var checked = false
        val custom = "https://cdn.example.com/custom.jpg"
        val result = effectiveCover(custom, "https://example.com/thumb.jpg") {
            checked = true
            false
        }
        assertEquals(custom, result)
        assertFalse(checked)
    }

    @Test
    fun effectiveCover_entityAndRowOverloadsWorkWithExistingFiles() {
        val temp = File.createTempFile("sumika-cover-test", ".jpg").apply { deleteOnExit() }
        try {
            val manga = MangaEntity(id = 1, source = 10, url = "/m/1", title = "M", thumbnailUrl = "https://t/m.jpg", customCover = temp.absolutePath)
            val anime = AnimeEntity(id = 2, source = 20, url = "/a/2", title = "A", thumbnailUrl = "https://t/a.jpg", customCover = temp.absolutePath)
            val update = UpdateRow(ChapterEntity(id = 3, mangaId = 1, url = "/c/3", name = "Ch 1"), "M", "https://t/m.jpg", 10, temp.absolutePath)
            val epUpdate = EpisodeUpdateRow(EpisodeEntity(id = 4, animeId = 2, url = "/e/4", name = "Ep 1"), "A", "https://t/a.jpg", 20, temp.absolutePath)
            val stat = SeriesStat(id = 1, title = "M", thumbnailUrl = "https://t/m.jpg", source = 10, millis = 1000, items = 1, customCover = temp.absolutePath)

            assertEquals(temp.absolutePath, effectiveCover(manga))
            assertEquals(temp.absolutePath, effectiveCover(anime))
            assertEquals(temp.absolutePath, effectiveCover(update))
            assertEquals(temp.absolutePath, effectiveCover(epUpdate))
            assertEquals(temp.absolutePath, effectiveCover(stat))

            temp.delete()
            assertEquals("https://t/m.jpg", effectiveCover(manga))
            assertEquals("https://t/a.jpg", effectiveCover(anime))
            assertEquals("https://t/m.jpg", effectiveCover(update))
            assertEquals("https://t/a.jpg", effectiveCover(epUpdate))
            assertEquals("https://t/m.jpg", effectiveCover(stat))
        } finally {
            temp.delete()
        }
    }

    @Test
    fun customCoverFileName_andPathMatchSpec() {
        assertEquals("manga-42.jpg", customCoverFileName(isAnime = false, id = 42L))
        assertEquals("anime-99.jpg", customCoverFileName(isAnime = true, id = 99L))

        val base = File("/app/files")
        assertEquals(File(base, "covers/manga-42.jpg"), customCoverFile(base, isAnime = false, id = 42L))
        assertEquals(File(base, "covers/anime-99.jpg"), customCoverFile(base, isAnime = true, id = 99L))
    }

    @Test
    fun isLocalCoverPath_distinguishesPathsFromUrls() {
        assertTrue(isLocalCoverPath("/data/user/0/app/files/covers/manga-1.jpg"))
        assertTrue(isLocalCoverPath("file:///data/user/0/app/files/covers/anime-1.jpg"))
        assertTrue(isLocalCoverPath("C:\\app\\files\\covers\\manga-1.jpg"))
        assertFalse(isLocalCoverPath("https://example.com/cover.jpg"))
        assertFalse(isLocalCoverPath("http://example.com/cover.jpg"))
        assertFalse(isLocalCoverPath(null))
        assertFalse(isLocalCoverPath("   "))
    }

    @Test
    fun localCoverCacheKey_changesWhenTimestampChanges() {
        val path = "/app/files/covers/manga-1.jpg"
        assertEquals("$path#1000", localCoverCacheKey(path, 1000L))
        assertEquals("$path#2000", localCoverCacheKey(path, 2000L))
        assertTrue(localCoverCacheKey(path, 1000L) != localCoverCacheKey(path, 2000L))
    }

    @Test
    fun computeScaledSize_preservesSmallerAndCapsLongSide() {
        assertEquals(800 to 600, computeScaledSize(800, 600))
        assertEquals(1200 to 900, computeScaledSize(1200, 900))
        assertEquals(1200 to 800, computeScaledSize(2400, 1600))
        assertEquals(800 to 1200, computeScaledSize(1600, 2400))
        assertEquals(1200 to 1200, computeScaledSize(3000, 3000))
        assertEquals(1 to 1200, computeScaledSize(1, 5000))
        assertEquals(0 to 500, computeScaledSize(0, 500))
    }

    @Test
    fun noteValidation_clampsAndNormalizes() {
        assertNull(normalizeNote(null))
        assertNull(normalizeNote(""))
        assertNull(normalizeNote("   \n\t  "))
        assertEquals("Good read", normalizeNote("Good read"))

        val exact = "a".repeat(NOTE_MAX_LENGTH)
        assertEquals(exact, clampNoteInput(exact))
        assertEquals(exact, normalizeNote(exact))

        val over = "b".repeat(NOTE_MAX_LENGTH + 250)
        assertEquals(NOTE_MAX_LENGTH, clampNoteInput(over).length)
        assertEquals(NOTE_MAX_LENGTH, normalizeNote(over)?.length)
    }
}
