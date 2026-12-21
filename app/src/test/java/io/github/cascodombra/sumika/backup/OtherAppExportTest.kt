package io.github.cascodombra.sumika.backup

import io.github.cascodombra.sumika.data.CategoryEntity
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.MangaEntity
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@OptIn(ExperimentalSerializationApi::class)
class OtherAppExportTest {

    private data class ProtoField(val number: Int, val wireType: Int, val varint: Long = 0L, val bytes: ByteArray = ByteArray(0), val fixed32: Int = 0)

    private fun parseProto(data: ByteArray): List<ProtoField> {
        val out = mutableListOf<ProtoField>()
        var pos = 0
        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(pos < data.size) { "Truncated varint" }
                val b = data[pos++].toInt() and 0xff
                result = result or ((b.toLong() and 0x7fL) shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
                require(shift < 70) { "Varint too long" }
            }
        }
        while (pos < data.size) {
            val tag = readVarint()
            val number = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when (wireType) {
                0 -> out += ProtoField(number, wireType, varint = readVarint())
                1 -> {
                    require(pos + 8 <= data.size) { "Truncated fixed64" }
                    pos += 8
                    out += ProtoField(number, wireType)
                }
                2 -> {
                    val len = readVarint().toInt()
                    require(pos + len <= data.size) { "Truncated length-delimited field" }
                    val slice = data.copyOfRange(pos, pos + len)
                    pos += len
                    out += ProtoField(number, wireType, bytes = slice)
                }
                5 -> {
                    require(pos + 4 <= data.size) { "Truncated fixed32" }
                    val value = (data[pos].toInt() and 0xff) or
                        ((data[pos + 1].toInt() and 0xff) shl 8) or
                        ((data[pos + 2].toInt() and 0xff) shl 16) or
                        ((data[pos + 3].toInt() and 0xff) shl 24)
                    pos += 4
                    out += ProtoField(number, wireType, fixed32 = value)
                }
                else -> error("Unsupported wire type: $wireType")
            }
        }
        return out
    }

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun gunzip(bytes: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }

    private fun sampleData(): Triple<List<MangaEntity>, Map<Long, List<ChapterEntity>>, List<CategoryEntity>> {
        val manga = listOf(
            MangaEntity(
                id = 1L,
                source = 123456789L,
                url = "/manga/one",
                title = "One Piece",
                author = "Oda",
                artist = "Eiichiro Oda",
                description = "Pirates and treasure",
                genres = "Action\nAdventure",
                status = 1,
                thumbnailUrl = "https://example.com/one.jpg",
                favorite = true,
                dateAdded = 1_700_000_000_000L,
                anilistId = 30013,
                malId = 13,
                note = "SECRET_SUMIKA_NOTE",
            ),
            MangaEntity(
                id = 2L,
                source = 0L,
                url = "/local/two",
                title = "Local Manga",
                favorite = true,
                dateAdded = 1_700_000_100_000L,
            ),
            MangaEntity(
                id = 3L,
                source = 999L,
                url = "/manga/not-fav",
                title = "Not In Library",
                favorite = false,
                lastReadAt = 500L,
            ),
        )
        val chapters = mapOf(
            1L to listOf(
                ChapterEntity(
                    id = 10L,
                    mangaId = 1L,
                    url = "/c/1",
                    name = "Chapter 1",
                    number = 1.0f,
                    scanlator = "Scan A",
                    dateUpload = 1_699_000_000_000L,
                    sourceOrder = 1,
                    read = true,
                    bookmark = true,
                    lastPage = 12,
                    lastReadAt = 1_700_500_000_000L,
                    readMillis = 120_000L,
                ),
                ChapterEntity(
                    id = 11L,
                    mangaId = 1L,
                    url = "/c/2",
                    name = "Chapter 2",
                    number = 2.0f,
                    scanlator = "Scan B",
                    dateUpload = 1_699_100_000_000L,
                    sourceOrder = 0,
                    read = false,
                    bookmark = false,
                    lastPage = 4,
                    lastReadAt = 1_700_600_000_000L,
                    readMillis = 30_000L,
                ),
                ChapterEntity(
                    id = 12L,
                    mangaId = 1L,
                    url = "/c/3",
                    name = "Chapter 3",
                    number = 3.0f,
                    dateUpload = 1_699_200_000_000L,
                    sourceOrder = 2,
                    read = false,
                    bookmark = false,
                    lastPage = 0,
                ),
            ),
            2L to listOf(
                ChapterEntity(
                    id = 20L,
                    mangaId = 2L,
                    url = "/local/c1",
                    name = "Vol 1",
                    number = 1f,
                    sourceOrder = 0,
                ),
            ),
        )
        // Both categories have sort=0 (Sumika default) to test unique sequential re-indexing.
        val categories = listOf(
            CategoryEntity(id = 10L, name = "Reading", order = 0),
            CategoryEntity(id = 20L, name = "Favorites", order = 0),
        )
        return Triple(manga, chapters, categories)
    }

    @Test fun `round trip preserves library, chapters, categories, history, sources and tracking`() {
        val (manga, chapters, categories) = sampleData()
        val links = mapOf(1L to listOf(10L, 20L), 2L to listOf(20L))
        val sources = mapOf(
            123456789L to ("Sample Source" to "en"),
            0L to ("Local files" to "other"),
        )
        val exported = Backups.buildOtherApp(manga, chapters, categories, links) { sources[it] }
        assertEquals(2, exported.manga.size)
        assertEquals(listOf("Favorites", "Reading"), exported.categories.map { it.name })
        assertEquals(listOf(0L, 1L), exported.categories.map { it.order })
        assertEquals(listOf(0L, 123456789L), exported.sources.map { it.sourceId })
        assertEquals(listOf("Local files", "Sample Source"), exported.sources.map { it.name })

        val gz = gzip(Backups.encodeOtherApp(exported))
        val (back, fromOtherApp) = Backups.read(ByteArrayInputStream(gz))
        assertTrue(fromOtherApp)
        assertEquals(2, back.manga.size)
        assertEquals(listOf("Favorites", "Reading"), back.categories.map { it.name })
        assertEquals(listOf(0, 1), back.categories.map { it.order })

        val one = back.manga.single { it.url == "/manga/one" }
        assertEquals(123456789L, one.source)
        assertEquals("One Piece", one.title)
        assertEquals("Oda", one.author)
        assertEquals("Eiichiro Oda", one.artist)
        assertEquals("Pirates and treasure", one.description)
        assertEquals("Action\nAdventure", one.genres)
        assertEquals(1, one.status)
        assertEquals("https://example.com/one.jpg", one.thumbnailUrl)
        assertEquals(1_700_000_000_000L, one.dateAdded)
        assertTrue(one.favorite)
        assertNull(one.note)
        assertEquals(listOf("Favorites", "Reading"), one.categories)
        assertEquals(30013, one.anilistId)
        assertEquals(13, one.malId)
        assertEquals(150_000L, one.readMillis)
        assertEquals(1_700_600_000_000L, one.lastReadAt)

        // All 3 chapters exported, not only read ones.
        assertEquals(3, one.chapters.size)
        val c1 = one.chapters.single { it.url == "/c/1" }
        assertEquals("Chapter 1", c1.name)
        assertEquals("Scan A", c1.scanlator)
        assertTrue(c1.read)
        assertTrue(c1.bookmark)
        assertEquals(12, c1.lastPage)
        assertEquals(1_699_000_000_000L, c1.dateUpload)
        assertEquals(1.0f, c1.number, 0.001f)
        assertEquals(1, c1.sourceOrder)
        assertEquals(1_700_500_000_000L, c1.lastReadAt)
        assertEquals(120_000L, c1.readMillis)

        val c2 = one.chapters.single { it.url == "/c/2" }
        assertFalse(c2.read)
        assertFalse(c2.bookmark)
        assertEquals(4, c2.lastPage)
        assertEquals(1_700_600_000_000L, c2.lastReadAt)
        assertEquals(30_000L, c2.readMillis)

        val c3 = one.chapters.single { it.url == "/c/3" }
        assertFalse(c3.read)
        assertEquals(0, c3.lastPage)
        assertEquals(0L, c3.lastReadAt)
        assertEquals(0L, c3.readMillis)

        val local = back.manga.single { it.url == "/local/two" }
        assertEquals(0L, local.source)
        assertEquals(listOf("Favorites"), local.categories)
    }

    @Test fun `wire format uses verified Mihon protobuf field numbers`() {
        val (manga, chapters, categories) = sampleData()
        val links = mapOf(1L to listOf(10L, 20L), 2L to listOf(20L))
        val sources = mapOf(
            123456789L to ("Sample Source" to "en"),
            0L to ("Local files" to "other"),
        )
        val exported = Backups.buildOtherApp(manga, chapters, categories, links) { sources[it] }
        val bytes = Backups.encodeOtherApp(exported)

        // Notes must never be written to .tachibk.
        assertFalse(bytes.decodeToString().contains("SECRET_SUMIKA_NOTE"))

        val root = parseProto(bytes)
        val mangaEntries = root.filter { it.number == 1 }
        val catEntries = root.filter { it.number == 2 }
        val sourceEntries = root.filter { it.number == 101 }
        assertEquals(2, mangaEntries.size)
        assertEquals(2, catEntries.size)
        assertEquals(2, sourceEntries.size)

        // Check first manga (source 123456789) field tags.
        val mFields = parseProto(mangaEntries[0].bytes)
        val mTags = mFields.map { it.number }.toSet()
        assertTrue(mTags.containsAll(setOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 13, 16, 17, 18, 100, 104)))
        assertEquals(123456789L, mFields.first { it.number == 1 }.varint)
        assertEquals("/manga/one", mFields.first { it.number == 2 }.bytes.decodeToString())
        assertEquals("One Piece", mFields.first { it.number == 3 }.bytes.decodeToString())
        assertEquals("Eiichiro Oda", mFields.first { it.number == 4 }.bytes.decodeToString())
        assertEquals("Oda", mFields.first { it.number == 5 }.bytes.decodeToString())
        assertEquals("Pirates and treasure", mFields.first { it.number == 6 }.bytes.decodeToString())
        assertEquals(listOf("Action", "Adventure"), mFields.filter { it.number == 7 }.map { it.bytes.decodeToString() })
        assertEquals(1L, mFields.first { it.number == 8 }.varint)
        assertEquals("https://example.com/one.jpg", mFields.first { it.number == 9 }.bytes.decodeToString())
        assertEquals(1_700_000_000_000L, mFields.first { it.number == 13 }.varint)
        assertEquals(3, mFields.count { it.number == 16 })
        assertEquals(listOf(0L, 1L), mFields.filter { it.number == 17 }.map { it.varint })
        assertEquals(2, mFields.count { it.number == 18 })
        assertEquals(1L, mFields.first { it.number == 100 }.varint)
        assertEquals(2, mFields.count { it.number == 104 })

        // Check second manga (LocalSource id = 0) explicitly encodes required field 1 = 0.
        val localFields = parseProto(mangaEntries[1].bytes)
        assertEquals(0L, localFields.first { it.number == 1 }.varint)
        assertEquals(1L, localFields.first { it.number == 100 }.varint)

        // Check chapter 1 field tags: 1, 2, 3, 4, 5, 6, 8, 9, 10.
        val chFields = parseProto(mFields.filter { it.number == 16 }[0].bytes)
        assertEquals("/c/1", chFields.first { it.number == 1 }.bytes.decodeToString())
        assertEquals("Chapter 1", chFields.first { it.number == 2 }.bytes.decodeToString())
        assertEquals("Scan A", chFields.first { it.number == 3 }.bytes.decodeToString())
        assertEquals(1L, chFields.first { it.number == 4 }.varint)
        assertEquals(1L, chFields.first { it.number == 5 }.varint)
        assertEquals(12L, chFields.first { it.number == 6 }.varint)
        assertEquals(1_699_000_000_000L, chFields.first { it.number == 8 }.varint)
        assertEquals(1.0f, Float.fromBits(chFields.first { it.number == 9 }.fixed32), 0.001f)
        assertEquals(1L, chFields.first { it.number == 10 }.varint)

        // Check history entry field tags: 1, 2, 3.
        val hFields = parseProto(mFields.filter { it.number == 104 }[0].bytes)
        assertEquals("/c/1", hFields.first { it.number == 1 }.bytes.decodeToString())
        assertEquals(1_700_500_000_000L, hFields.first { it.number == 2 }.varint)
        assertEquals(120_000L, hFields.first { it.number == 3 }.varint)

        // Check category field tags: 1, 2.
        val cat0 = parseProto(catEntries[0].bytes)
        assertEquals("Favorites", cat0.first { it.number == 1 }.bytes.decodeToString())
        assertTrue(cat0.none { it.number == 3 }) // id is not exported
        val cat1 = parseProto(catEntries[1].bytes)
        assertEquals("Reading", cat1.first { it.number == 1 }.bytes.decodeToString())
        assertEquals(1L, cat1.first { it.number == 2 }.varint)

        // Check source field tags: 1, 2, 3 (LocalSource id = 0 must be explicitly present).
        val src0 = parseProto(sourceEntries[0].bytes)
        assertEquals("Local files", src0.first { it.number == 1 }.bytes.decodeToString())
        assertEquals(0L, src0.first { it.number == 2 }.varint)
        assertEquals("other", src0.first { it.number == 3 }.bytes.decodeToString())

        val src1 = parseProto(sourceEntries[1].bytes)
        assertEquals("Sample Source", src1.first { it.number == 1 }.bytes.decodeToString())
        assertEquals(123456789L, src1.first { it.number == 2 }.varint)
        assertEquals("en", src1.first { it.number == 3 }.bytes.decodeToString())

        // Check tracking entries: required fields 1 (syncId) and 2 (libraryId) explicitly present, 100 (mediaId).
        val trackEntries = mFields.filter { it.number == 18 }.map { parseProto(it.bytes) }
        val mal = trackEntries.single { it.first { f -> f.number == 1 }.varint == 1L }
        assertEquals(0L, mal.first { it.number == 2 }.varint)
        assertEquals("https://myanimelist.net/manga/13", mal.first { it.number == 4 }.bytes.decodeToString())
        assertEquals("One Piece", mal.first { it.number == 5 }.bytes.decodeToString())
        assertEquals(13L, mal.first { it.number == 100 }.varint)

        val al = trackEntries.single { it.first { f -> f.number == 1 }.varint == 2L }
        assertEquals(0L, al.first { it.number == 2 }.varint)
        assertEquals("https://anilist.co/manga/30013", al.first { it.number == 4 }.bytes.decodeToString())
        assertEquals("One Piece", al.first { it.number == 5 }.bytes.decodeToString())
        assertEquals(30013L, al.first { it.number == 100 }.varint)
    }

    @Test fun `empty library exports a valid gzip protobuf file`() {
        val exported = Backups.buildOtherApp(emptyList(), emptyMap(), emptyList(), emptyMap())
        val gz = gzip(Backups.encodeOtherApp(exported))
        assertTrue(gz.size >= 2 && gz[0] == 0x1f.toByte() && gz[1] == 0x8b.toByte())
        val decoded = ProtoBuf.decodeFromByteArray(OtherAppBackup.serializer(), gunzip(gz))
        assertTrue(decoded.manga.isEmpty())
        assertTrue(decoded.categories.isEmpty())
        assertTrue(decoded.sources.isEmpty())
    }

    @Test fun `deprecated tracking mediaIdInt still decodes on import`() {
        val o = OtherAppBackup(
            manga = listOf(
                OManga(
                    source = 1L,
                    url = "/old",
                    title = "Old Backup",
                    tracking = listOf(
                        OTracking(syncId = TRACKER_MAL, libraryId = 0L, mediaIdInt = 42),
                        OTracking(syncId = TRACKER_ANILIST, libraryId = 0L, mediaIdInt = 999),
                    ),
                ),
            ),
        )
        val (back, fromOther) = Backups.read(ByteArrayInputStream(gzip(Backups.encodeOtherApp(o))))
        assertTrue(fromOther)
        assertEquals(42, back.manga.single().malId)
        assertEquals(999, back.manga.single().anilistId)
    }
}
