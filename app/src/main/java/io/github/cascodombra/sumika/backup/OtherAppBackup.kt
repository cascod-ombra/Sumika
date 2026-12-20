package io.github.cascodombra.sumika.backup

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/*
 * The parts of a .tachibk backup that Sumika imports: series, categories, chapter progress and history.
 * Field numbers follow the published protobuf layout of that file format; every other field is skipped.
 */

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class OtherAppBackup(
    @ProtoNumber(1) val manga: List<OManga> = emptyList(),
    @ProtoNumber(2) val categories: List<OCategory> = emptyList(),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class OManga(
    @ProtoNumber(1) val source: Long = 0,
    @ProtoNumber(2) val url: String = "",
    @ProtoNumber(3) val title: String = "",
    @ProtoNumber(4) val artist: String? = null,
    @ProtoNumber(5) val author: String? = null,
    @ProtoNumber(6) val description: String? = null,
    @ProtoNumber(7) val genre: List<String> = emptyList(),
    @ProtoNumber(8) val status: Int = 0,
    @ProtoNumber(9) val thumbnailUrl: String? = null,
    @ProtoNumber(13) val dateAdded: Long = 0,
    @ProtoNumber(16) val chapters: List<OChapter> = emptyList(),
    @ProtoNumber(17) val categories: List<Long> = emptyList(),
    @ProtoNumber(100) val favorite: Boolean = true,
    @ProtoNumber(104) val history: List<OHistory> = emptyList(),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class OChapter(
    @ProtoNumber(1) val url: String = "",
    @ProtoNumber(2) val name: String = "",
    @ProtoNumber(3) val scanlator: String? = null,
    @ProtoNumber(4) val read: Boolean = false,
    @ProtoNumber(5) val bookmark: Boolean = false,
    @ProtoNumber(6) val lastPageRead: Long = 0,
    @ProtoNumber(8) val dateUpload: Long = 0,
    @ProtoNumber(9) val chapterNumber: Float = 0f,
    @ProtoNumber(10) val sourceOrder: Long = 0,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class OHistory(
    @ProtoNumber(1) val url: String = "",
    @ProtoNumber(2) val lastRead: Long = 0,
    @ProtoNumber(3) val readDuration: Long = 0,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class OCategory(
    @ProtoNumber(1) val name: String = "",
    @ProtoNumber(2) val order: Long = 0,
)

/** Converts to Sumika's own backup, so one restore path handles both. Categories are matched by their order. */
internal fun OtherAppBackup.toSumika(): SumikaBackup {
    val catByOrder = categories.associateBy { it.order }
    return SumikaBackup(
        manga = manga.filter { it.url.isNotEmpty() }.map { m ->
            val history = m.history.associateBy { it.url }
            BManga(
                source = m.source, url = m.url, title = m.title, author = m.author, artist = m.artist,
                description = m.description, genres = m.genre.joinToString("\n").ifEmpty { null }, status = m.status,
                thumbnailUrl = m.thumbnailUrl, favorite = m.favorite, dateAdded = m.dateAdded,
                readMillis = m.history.sumOf { it.readDuration }, lastReadAt = m.history.maxOfOrNull { it.lastRead } ?: 0,
                categories = m.categories.mapNotNull { catByOrder[it]?.name },
                chapters = m.chapters.map { c ->
                    val h = history[c.url]
                    BChapter(
                        url = c.url, name = c.name, number = c.chapterNumber, scanlator = c.scanlator, dateUpload = c.dateUpload,
                        sourceOrder = c.sourceOrder.toInt(), read = c.read, bookmark = c.bookmark, lastPage = c.lastPageRead.toInt(),
                        lastReadAt = h?.lastRead ?: 0, readMillis = h?.readDuration ?: 0,
                    )
                },
            )
        },
        categories = categories.map { BCategory(it.name, it.order.toInt()) },
    )
}
