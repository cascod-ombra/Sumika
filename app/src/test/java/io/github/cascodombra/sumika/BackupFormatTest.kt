package io.github.cascodombra.sumika

import io.github.cascodombra.sumika.backup.BAnime
import io.github.cascodombra.sumika.backup.BCategory
import io.github.cascodombra.sumika.backup.BChapter
import io.github.cascodombra.sumika.backup.BManga
import io.github.cascodombra.sumika.backup.BScanlator
import io.github.cascodombra.sumika.backup.Backups
import io.github.cascodombra.sumika.backup.OCategory
import io.github.cascodombra.sumika.backup.OChapter
import io.github.cascodombra.sumika.backup.OHistory
import io.github.cascodombra.sumika.backup.OManga
import io.github.cascodombra.sumika.backup.OtherAppBackup
import io.github.cascodombra.sumika.backup.SumikaBackup
import io.github.cascodombra.sumika.ui.common.FilterPreset
import io.github.cascodombra.sumika.ui.common.SavedFilterEntry
import io.github.cascodombra.sumika.ui.common.SourceFilterPresets
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

@OptIn(ExperimentalSerializationApi::class)
class BackupFormatTest {
    private fun gzip(b: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    @Test fun `own backup reads back, compressed or not`() {
        val b = SumikaBackup(
            createdAt = 5,
            manga = listOf(BManga(1, "/m", "Title", favorite = true, chapters = listOf(BChapter("/c1", "Ch 1", read = true, lastPage = 3)))),
        )
        val text = Json { encodeDefaults = false }.encodeToString(SumikaBackup.serializer(), b).toByteArray()
        for (bytes in listOf(gzip(text), text)) {
            val (back, other) = Backups.read(ByteArrayInputStream(bytes))
            assertFalse(other)
            assertEquals(b, back)
        }
    }

    @Test fun `other app backup maps series, chapters, history and categories`() {
        val o = OtherAppBackup(
            manga = listOf(
                OManga(
                    source = 77, url = "/one", title = "One", genre = listOf("Action", "Comedy"), dateAdded = 10,
                    chapters = listOf(OChapter("/c1", "Chapter 1", read = true), OChapter("/c2", "Chapter 2", lastPageRead = 4)),
                    categories = listOf(2), history = listOf(OHistory("/c2", lastRead = 900, readDuration = 60_000)),
                ),
            ),
            categories = listOf(OCategory("Reading", 2), OCategory("Done", 3)),
        )
        val (b, other) = Backups.read(ByteArrayInputStream(gzip(ProtoBuf.encodeToByteArray(OtherAppBackup.serializer(), o))))
        assertTrue(other)
        val m = b.manga.single()
        assertEquals(77L, m.source)
        assertEquals("Action\nComedy", m.genres)
        assertTrue(m.favorite)
        assertEquals(listOf("Reading"), m.categories)
        assertEquals(900L, m.lastReadAt)
        assertEquals(60_000L, m.readMillis)
        assertEquals(4, m.chapters[1].lastPage)
        assertEquals(900L, m.chapters[1].lastReadAt)
        assertTrue(m.chapters[0].read)
        assertEquals(listOf("Reading", "Done"), b.categories.map { it.name })
    }

    @Test fun `other JSON files are refused`() {
        val r = runCatching { Backups.read(ByteArrayInputStream("{\"manga\":[]}".toByteArray())) }
        assertTrue(r.isFailure)
    }

    @Test fun `sign-in values never go in a backup`() {
        assertTrue(Backups.isPrivateSetting("anilist_token"))
        assertTrue(Backups.isPrivateSetting("mal_auth_state"))
        assertFalse(Backups.isPrivateSetting("favorite_sources"))
        assertTrue(Backups.isExcludedSetting(io.github.cascodombra.sumika.reader.KEY_MIGRATION_TAP_ZONES_OFF_V3))
        assertTrue(Backups.isExcludedSetting("sync_last_at"))
        assertTrue(Backups.isExcludedSetting("auto_backup_enabled"))
        assertFalse(Backups.isExcludedSetting("reader_settings"))
    }

    @Test fun `older backup without new fields still decodes`() {
        val raw = """
            {
              "format": "sumika-backup",
              "createdAt": 123,
              "manga": [{"source": 1, "url": "/m", "title": "Manga"}],
              "anime": [{"source": 2, "url": "/a", "title": "Anime"}],
              "categories": [{"name": "Reading", "order": 0}],
              "animeCategories": [{"name": "Watching", "order": 0}]
            }
        """.trimIndent().toByteArray()
        val (b, other) = Backups.read(ByteArrayInputStream(raw))
        assertFalse(other)
        val m = b.manga.single()
        assertNull(m.note)
        assertNull(m.readerOrientation)
        assertNull(m.readerBackground)
        assertTrue(m.scanlators.isEmpty())
        assertNull(b.anime.single().note)
        assertFalse(b.categories.single().hidden)
        assertFalse(b.animeCategories.single().hidden)
        assertTrue(b.filterPresets.isEmpty())
    }

    @Test fun `new fields round-trip in backup JSON`() {
        val b = SumikaBackup(
            createdAt = 999,
            manga = listOf(
                BManga(
                    source = 1,
                    url = "/m",
                    title = "Manga",
                    note = "Great series",
                    sourceInfo = """{"at":5,"fields":{"TITLE":"Site"}}""",
                    readerOrientation = "PORTRAIT",
                    readerBackground = "BLACK",
                    scanlators = listOf(BScanlator("Group A", 0), BScanlator("Group B", 1)),
                ),
            ),
            anime = listOf(BAnime(source = 2, url = "/a", title = "Anime", note = "Rewatch", author = "Studio", sourceInfo = """{"at":5,"fields":{"AUTHOR":null}}""")),
            categories = listOf(BCategory("Secret", 1, hidden = true)),
            animeCategories = listOf(BCategory("Hidden Anime", 2, hidden = true)),
        )
        val encoded = Json { encodeDefaults = false }.encodeToString(SumikaBackup.serializer(), b).toByteArray()
        val (back, other) = Backups.read(ByteArrayInputStream(encoded))
        assertFalse(other)
        assertEquals(b, back)
    }

    @Test fun `filter presets round-trip in backup JSON`() {
        val b = SumikaBackup(
            createdAt = 1000,
            filterPresets = listOf(
                SourceFilterPresets(
                    source = 42L,
                    anime = false,
                    presets = listOf(
                        FilterPreset(
                            name = "Top Completed",
                            isDefault = true,
                            filters = listOf(
                                SavedFilterEntry("checkbox", "Completed", 0, bool = true),
                                SavedFilterEntry("sort", "Sort", 1, num = 2, asc = false),
                            ),
                        ),
                    ),
                ),
                SourceFilterPresets(
                    source = 42L,
                    anime = true,
                    presets = listOf(
                        FilterPreset(
                            name = "Subbed Only",
                            filters = listOf(SavedFilterEntry("select", "Language", 0, num = 1)),
                        ),
                    ),
                ),
            ),
        )
        val encoded = Json { encodeDefaults = false }.encodeToString(SumikaBackup.serializer(), b).toByteArray()
        val (back, other) = Backups.read(ByteArrayInputStream(encoded))
        assertFalse(other)
        assertEquals(b, back)
    }
}
