package io.github.cascodombra.sumika.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What can be changed by hand on a series page. [limit] keeps a row small enough to be read back from the database. */
enum class InfoField(val limit: Int) { TITLE(500), AUTHOR(300), ARTIST(300), DESCRIPTION(20_000), GENRES(4_000) }

data class SeriesInfo(
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    /** Separated by "\n", as in the database. */
    val genres: String? = null,
) {
    operator fun get(field: InfoField): String? = when (field) {
        InfoField.TITLE -> title
        InfoField.AUTHOR -> author
        InfoField.ARTIST -> artist
        InfoField.DESCRIPTION -> description
        InfoField.GENRES -> genres
    }

    fun with(values: Map<InfoField, String?>): SeriesInfo {
        fun pick(f: InfoField) = if (f in values) values[f] else this[f]
        return SeriesInfo(
            pick(InfoField.TITLE)?.ifBlank { null } ?: title,
            pick(InfoField.AUTHOR), pick(InfoField.ARTIST), pick(InfoField.DESCRIPTION), pick(InfoField.GENRES),
        )
    }
}

/** The `source_info` column: for every field changed by hand, what the source says. [at] is when it was last changed. */
@Serializable
private data class Kept(val at: Long = 0, val fields: Map<String, String?> = emptyMap())

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

/**
 * The details of a series: [shown] is what every page, search and notification reads; [kept] remembers what
 * the source says in place of the fields changed by hand (null: nothing was ever changed).
 */
data class EditedInfo(val shown: SeriesInfo, val kept: String? = null) {
    private val parsed: Kept by lazy { kept?.let { runCatching { json.decodeFromString(Kept.serializer(), it) }.getOrNull() } ?: Kept() }
    private val at: Long get() = parsed.at.coerceIn(0, 1L shl 50)

    /** The fields changed by hand, with the source's own text. */
    private val fields: Map<InfoField, String?> by lazy {
        InfoField.entries.filter { it.name in parsed.fields }.associateWith { parsed.fields[it.name] }
    }
    val edited: Set<InfoField> get() = fields.keys
    val source: SeriesInfo get() = if (fields.isEmpty()) shown else shown.with(fields)

    private fun build(from: SeriesInfo, changes: Map<InfoField, String?>, at: Long) = EditedInfo(
        from.with(changes),
        if (at == 0L && changes.isEmpty()) null else json.encodeToString(Kept.serializer(), Kept(at, changes.keys.associate { it.name to from[it] })),
    )

    private fun changes(): Map<InfoField, String?> = edited.associateWith { shown[it] }

    /** New details from the source: they replace all but what was changed by hand. */
    fun refreshed(fresh: SeriesInfo): EditedInfo = if (kept == null) EditedInfo(fresh) else build(fresh, changes(), at)

    /**
     * Changes [values] and lets the [restored] fields follow the source again, as does a field written like the
     * source's or a title left empty. The others stay as they are, even if the source now says the same.
     */
    fun edit(values: Map<InfoField, String?>, now: Long, restored: Set<InfoField> = emptySet()): EditedInfo {
        val from = source
        val written = values.mapValues { (f, v) -> clean(f, v, room(f)) }
            .filterNot { (f, v) -> v == clean(f, from[f], room(f)) || (f == InfoField.TITLE && v == null) }
        val wanted = changes() - values.keys - restored + written
        // Always after the previous change, even if the clock went back: the newest one wins between devices.
        return if (wanted == changes()) this else build(from, wanted, maxOf(now, at + 1))
    }

    /** A source's text longer than the limit is not cut when a part of it is changed (tags are shown with one more character each). */
    private fun room(f: InfoField) = maxOf(f.limit, 2 * (source[f]?.length ?: 0))

    /** The changes as text, the same on every device: decides between two made at the same instant. */
    private val tie: String get() = changes().entries.joinToString("\u0000") { (f, v) -> f.name + "=" + clean(f, v) }

    /** The same series on another device or in a backup: the last changes made by hand win, whole. */
    fun merged(other: EditedInfo): EditedInfo {
        if (other.at < at || (other.at == at && other.tie <= tie)) return this
        return build(source, other.changes().mapValues { (f, v) -> clean(f, v, room(f)) }.filterNot { (f, v) -> f == InfoField.TITLE && v == null }, other.at)
    }

    /** Moved to another source, which has its own details: the changes made by hand come along, except where it has its own. */
    fun carriedTo(target: EditedInfo, now: Long): EditedInfo {
        val coming = changes() - target.edited
        // Even where the new source says the same today: it may not tomorrow.
        return if (coming.isEmpty()) target else target.build(target.source, target.changes() + coming, maxOf(now, target.at + 1))
    }

    /** The source's title, which other sites and lists know best, and the one shown if it was changed. */
    val names: List<String> get() = listOf(source.title, shown.title).distinct()
}

internal fun clean(field: InfoField, text: String?, limit: Int = field.limit): String? {
    val cut = text?.take(limit) ?: return null
    return when (field) {
        InfoField.DESCRIPTION -> cut.trim()
        InfoField.GENRES -> cut.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.joinToString("\n")
        else -> cut.replace(Regex("\\s+"), " ").trim()
    }.ifEmpty { null }
}

fun MangaEntity.info() = EditedInfo(SeriesInfo(title, author, artist, description, genres), sourceInfo)
fun AnimeEntity.info() = EditedInfo(SeriesInfo(title, author, artist, description, genres), sourceInfo)

internal fun MangaEntity.with(info: EditedInfo) = info.shown.let {
    copy(title = it.title, author = it.author, artist = it.artist, description = it.description, genres = it.genres, sourceInfo = info.kept)
}

internal fun AnimeEntity.with(info: EditedInfo) = info.shown.let {
    copy(title = it.title, author = it.author, artist = it.artist, description = it.description, genres = it.genres, sourceInfo = info.kept)
}
