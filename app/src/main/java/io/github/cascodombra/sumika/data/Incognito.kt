package io.github.cascodombra.sumika.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** What the session knows of one chapter or episode. Positions are pages, or milliseconds for episodes. */
data class Mark(
    val series: Long,
    /** When it was found, to know whether it counts as new. */
    val fetched: Long = 0,
    val done: Boolean = false,
    val position: Long = 0,
    val length: Long = 0,
    val millis: Long = 0,
    val lastAt: Long = 0,
)

/** Time spent on a series in the session and when it was last opened. */
data class SeriesMark(val millis: Long = 0, val lastAt: Long = 0)

/** History and progress of one side of the app (manga or anime) during an incognito session. */
data class Shelf(val items: Map<Long, Mark> = emptyMap(), val series: Map<Long, SeriesMark> = emptyMap()) {

    /** Same rule as the database: once done it stays done until marked otherwise. */
    fun progress(id: Long, blank: Mark, position: Long, length: Long, done: Boolean, now: Long): Shelf {
        val old = items[id] ?: blank
        return copy(items = items + (id to old.copy(position = position, length = length, done = old.done || done, lastAt = now)))
    }

    /** Marks by hand; [blanks] holds one entry for every id to mark. */
    fun setDone(blanks: Map<Long, Mark>, done: Boolean): Shelf =
        copy(items = items + blanks.mapValues { (id, blank) -> (items[id] ?: blank).let { it.copy(done = done, position = if (done) it.position else 0) } })

    fun addTime(id: Long, blank: Mark, ms: Long, now: Long): Shelf {
        val item = items[id] ?: blank
        val whole = series[item.series] ?: SeriesMark()
        return copy(
            items = items + (id to item.copy(millis = item.millis + ms, lastAt = now)),
            series = series + (item.series to SeriesMark(whole.millis + ms, now)),
        )
    }

    /** Takes a series out of the session's history; with [forget] its progress too. */
    fun clear(seriesId: Long, forget: Boolean): Shelf = copy(
        items = if (forget) items.filterValues { it.series != seriesId }
        else items.mapValues { (_, m) -> if (m.series == seriesId) m.copy(millis = 0, lastAt = 0) else m },
        series = series - seriesId,
    )

    /** Series opened in the session, the last one first. */
    fun recent(limit: Int): List<Long> = series.entries.sortedByDescending { it.value.lastAt }.take(limit).map { it.key }

    /** The chapter or episode of a series opened last. */
    fun lastItem(seriesId: Long): Map.Entry<Long, Mark>? = items.entries.filter { it.value.series == seriesId && it.value.lastAt > 0 }.maxByOrNull { it.value.lastAt }

    /** How many of a series are done, and how many of those were found after [since]. */
    fun done(seriesId: Long, since: Long): Pair<Int, Int> {
        val mine = items.values.filter { it.series == seriesId && it.done }
        return mine.size to mine.count { it.fetched > since }
    }
}

/**
 * An incognito session: from when it is turned on until it is turned off or the app is closed.
 *
 * While it is on, every page shows only what was read or watched in the session, as if nothing had been
 * opened before; the real history stays untouched in the database and comes back when it ends. The session
 * is kept in memory only: nothing of it is ever written on the phone, so it also ends with the process.
 */
object Incognito {
    data class Session(val id: Int, val manga: Shelf = Shelf(), val anime: Shelf = Shelf())

    private val state = MutableStateFlow<Session?>(null)
    private var count = 0

    val session: StateFlow<Session?> get() = state
    val on: Boolean get() = state.value != null

    /** The two sides of the session; null while incognito is off. */
    val manga: Flow<Shelf?> = state.map { it?.manga }.distinctUntilChanged()
    val anime: Flow<Shelf?> = state.map { it?.anime }.distinctUntilChanged()

    @Synchronized
    fun set(on: Boolean) {
        if (on == this.on) return
        state.value = if (on) Session(++count) else null
    }

    /**
     * Changes one side of the session. After the session has ended this does nothing: what was left to save is
     * lost, on purpose. With an [id], the same goes for a session that is not that one. */
    fun updateManga(id: Int? = null, change: (Shelf) -> Shelf) = state.update { if (it == null || (id != null && id != it.id)) it else it.copy(manga = change(it.manga)) }
    fun updateAnime(id: Int? = null, change: (Shelf) -> Shelf) = state.update { if (it == null || (id != null && id != it.id)) it else it.copy(anime = change(it.anime)) }
}

// What the pages see: the row from the database with the session's progress in place of the real one.

internal fun ChapterEntity.blank() = Mark(series = mangaId, fetched = dateFetch)
internal fun EpisodeEntity.blank() = Mark(series = animeId, fetched = dateFetch)

internal fun ChapterEntity.seenIn(shelf: Shelf?): ChapterEntity {
    if (shelf == null) return this
    val m = shelf.items[id] ?: blank()
    return copy(read = m.done, lastPage = m.position.toInt(), pageCount = m.length.toInt(), lastReadAt = m.lastAt, readMillis = m.millis)
}

internal fun EpisodeEntity.seenIn(shelf: Shelf?): EpisodeEntity {
    if (shelf == null) return this
    val m = shelf.items[id] ?: blank()
    return copy(seen = m.done, positionMs = m.position, durationMs = m.length, lastWatchedAt = m.lastAt, watchMillis = m.millis)
}

internal fun MangaEntity.seenIn(shelf: Shelf?): MangaEntity {
    if (shelf == null) return this
    val m = shelf.series[id] ?: SeriesMark()
    return copy(readMillis = m.millis, lastReadAt = m.lastAt)
}

internal fun AnimeEntity.seenIn(shelf: Shelf?): AnimeEntity {
    if (shelf == null) return this
    val m = shelf.series[id] ?: SeriesMark()
    return copy(watchMillis = m.millis, lastWatchedAt = m.lastAt)
}

/** [LibraryRow] counted by the query as if nothing had been read, minus what was read in the session. */
internal fun LibraryRow.seenIn(shelf: Shelf): LibraryRow {
    val (done, fresh) = shelf.done(manga.id, manga.dateAdded)
    return copy(manga = manga.seenIn(shelf), unread = (unread - done).coerceAtLeast(0), fresh = (this.fresh - fresh).coerceAtLeast(0))
}

internal fun AnimeLibraryRow.seenIn(shelf: Shelf): AnimeLibraryRow {
    val (done, fresh) = shelf.done(anime.id, anime.dateAdded)
    return copy(anime = anime.seenIn(shelf), unseen = (unseen - done).coerceAtLeast(0), fresh = (this.fresh - fresh).coerceAtLeast(0))
}
