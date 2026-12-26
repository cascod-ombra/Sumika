package io.github.cascodombra.sumika.data

import androidx.room.withTransaction
import io.github.cascodombra.sumika.tracking.recordCompletion
import android.content.Context
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.extension.ExtensionManager
import io.github.cascodombra.sumika.image.deleteCustomCoverFile
import io.github.cascodombra.sumika.image.evictCoverCache
import io.github.cascodombra.sumika.image.localCoverFile
import io.github.cascodombra.sumika.image.normalizeNote
import io.github.cascodombra.sumika.image.saveCustomCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Modalità di lettura. */
enum class ReaderMode { RIGHT_TO_LEFT, LEFT_TO_RIGHT, VERTICAL, LONG_STRIP }

/** Serie, capitoli e avanzamento: il ponte tra il database e le sorgenti delle estensioni. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class Library(private val context: Context, private val extensions: ExtensionManager) {

    /** Built-in source for files on the device. */
    val local: io.github.cascodombra.sumika.local.LocalSource by lazy { io.github.cascodombra.sumika.local.LocalSource(context) }

    /** Shared with the anime engine: one Room instance per database file. */
    internal val db = SumikaDatabase.build(context)
    private val mangaDao = db.manga()
    private val chapterDao = db.chapters()
    private val categoryDao = db.categories()
    private val activityDao = db.activity()
    private val scanlatorDao = db.scanlatorPriorities()

    fun source(id: Long): Source? =
        if (id == io.github.cascodombra.sumika.local.LocalSource.ID) local else extensions.source(id)

    // During an incognito session everything the pages read shows the session's progress instead of the real one (see Incognito).
    private val shelf get() = Incognito.session.value?.manga

    fun manga(id: Long): Flow<MangaEntity?> = combine(mangaDao.observe(id), Incognito.manga) { m, s -> m?.seenIn(s) }
    fun chapters(mangaId: Long): Flow<List<ChapterEntity>> =
        combine(chapterDao.observe(mangaId), Incognito.manga) { list, s -> if (s == null) list else list.map { it.seenIn(s) } }
    fun favorites(): Flow<List<MangaEntity>> = mangaDao.favorites()
    fun library(): Flow<List<LibraryRow>> = Incognito.manga.map { it != null }.distinctUntilChanged().flatMapLatest { private ->
        if (!private) mangaDao.library()
        else combine(mangaDao.libraryUnread(), Incognito.manga) { rows, s -> rows.map { it.seenIn(s ?: Shelf()) } }
    }
    fun history(limit: Int = 200): Flow<List<HistoryRow>> = Incognito.manga.flatMapLatest { s ->
        if (s == null) return@flatMapLatest mangaDao.history(limit)
        val order = s.recent(limit)
        mangaDao.byIds(order).map { found ->
            val byId = found.associateBy { it.id }
            order.mapNotNull { id ->
                val last = s.lastItem(id)?.let { chapterDao.get(it.key) }?.seenIn(s)
                byId[id]?.let { HistoryRow(it.seenIn(s), last?.id, last?.name, last?.lastPage, last?.pageCount, last?.read) }
            }
        }
    }
    fun updates(limit: Int = 300): Flow<List<UpdateRow>> =
        combine(chapterDao.updates(limit), Incognito.manga) { rows, s -> if (s == null) rows else rows.map { it.copy(chapter = it.chapter.seenIn(s)) } }
    fun customCovers(): Flow<Map<Pair<Long, String>, String>> =
        mangaDao.customCovers().map { list -> list.associate { (it.source to it.url) to it.customCover } }
    /** Series by id, in the library or not. */
    fun mangaByIds(ids: Collection<Long>): Flow<List<MangaEntity>> = inChunks(ids, mangaDao::byIds)
    fun chaptersByIds(ids: Collection<Long>): Flow<List<ChapterEntity>> = inChunks(ids, chapterDao::observeByIds)

    /** Android 8-11 allow at most 999 values in one query. */
    private inline fun <reified T> inChunks(ids: Collection<Long>, query: (List<Long>) -> Flow<List<T>>): Flow<List<T>> =
        if (ids.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyList())
        else kotlinx.coroutines.flow.combine(ids.chunked(500).map(query)) { parts -> parts.flatMap { it } }

    fun categories(): Flow<List<CategoryEntity>> = categoryDao.all()
    fun categoryLinks(): Flow<List<MangaCategory>> = categoryDao.links()

    /** Series to keep unnamed until the hidden categories are shown. */
    fun hiddenSeries(): Flow<Set<Long>> = combine(categories(), categoryLinks()) { categories, links ->
        hiddenOnlySeries(links, categories.filter { it.hidden }.mapTo(HashSet()) { it.id }, { it.mangaId }, { it.categoryId })
    }

    suspend fun favoritesOnce(): List<MangaEntity> = mangaDao.favoritesOnce()
    suspend fun foundSince(since: Long): List<UpdateRow> = chapterDao.foundSince(since)
    suspend fun newestReleases(now: Long): Map<Long, NewestRelease> = chapterDao.newestReleases(now).associateBy { it.id }

    suspend fun addCategory(name: String) = categoryDao.insert(CategoryEntity(name = name.trim()))
    suspend fun renameCategory(id: Long, name: String) = categoryDao.rename(id, name.trim())
    suspend fun setCategoryHidden(id: Long, hidden: Boolean) = categoryDao.setHidden(id, hidden)
    suspend fun deleteCategory(id: Long) = categoryDao.delete(id)
    suspend fun categoriesOf(mangaId: Long): List<Long> = categoryDao.categoriesOf(mangaId)
    suspend fun setCategories(mangaId: Long, ids: List<Long>) = categoryDao.setCategories(mangaId, ids)

    fun scanlatorPriority(mangaId: Long): Flow<List<ScanlatorPriority>> = scanlatorDao.observe(mangaId)
    suspend fun scanlatorPriorityOnce(mangaId: Long): List<ScanlatorPriority> = scanlatorDao.list(mangaId)
    suspend fun setScanlatorPriority(mangaId: Long, scanlators: List<String>) =
        scanlatorDao.replace(mangaId, scanlators.map(::normalizeScanlator).distinct().mapIndexed { i, name -> ScanlatorPriority(mangaId, name, i) })

    /** Chapters of a series with duplicate chapter numbers filtered out when "Skip duplicates" is enabled. */
    fun visibleChapters(mangaId: Long): Flow<List<ChapterEntity>> = combine(
        chapters(mangaId),
        scanlatorDao.observe(mangaId),
        AppPrefs.skipDuplicatesFlow(context, mangaId),
    ) { chapters, priorities, skip ->
        dedupeChapters(chapters, priorityRankMap(priorities), skip)
    }

    /** Removes a series from the history: its read time and last-read dates go back to zero. */
    suspend fun clearHistory(mangaId: Long, markUnread: Boolean = false) {
        if (Incognito.on) Incognito.updateManga { it.clear(mangaId, markUnread) } else clearRealHistory(mangaId, markUnread)
    }

    private suspend fun clearRealHistory(mangaId: Long, markUnread: Boolean = false) = db.withTransaction {
        mangaDao.clearHistory(mangaId)
        if (markUnread) chapterDao.clearHistoryAndUnread(mangaId) else chapterDao.clearHistory(mangaId)
    }

    suspend fun mangaOnce(id: Long): MangaEntity? = mangaDao.get(id)?.seenIn(shelf)
    suspend fun chapter(id: Long): ChapterEntity? = chapterDao.get(id)?.seenIn(shelf)
    suspend fun chaptersOnce(mangaId: Long): List<ChapterEntity> = chapterDao.list(mangaId).map { it.seenIn(shelf) }

    /** La serie toccata in un catalogo: la crea nel database se è nuova e ne restituisce l'id. */
    suspend fun open(source: Source, manga: SManga): Long = withContext(Dispatchers.IO) {
        mangaDao.find(source.id, manga.url)?.let { return@withContext it.id }
        val id = mangaDao.insert(
            MangaEntity(
                source = source.id,
                url = manga.url,
                title = manga.title,
                thumbnailUrl = manga.thumbnail_url,
                author = manga.author,
                artist = manga.artist,
                description = manga.description,
                genres = manga.genreNames().joinToString("\n").ifEmpty { null },
                status = manga.status,
            ),
        )
        if (id > 0) id else mangaDao.find(source.id, manga.url)!!.id
    }

    /**
     * Scarica dalla sorgente dettagli e capitoli e li salva. Gli errori arrivano al chiamante, che
     * li mostra: una serie che non si aggiorna non deve sembrare vuota senza spiegazione.
     * Without [withDetails] only the chapter list is asked for, which for most sources is one request instead of two.
     */
    suspend fun refresh(mangaId: Long, withDetails: Boolean = true) = withContext(Dispatchers.IO) {
        val entity = mangaDao.get(mangaId) ?: error("Series not found")
        val source = source(entity.source) ?: throw MissingSourceException()
        val sManga = entity.toSManga()
        val existing = chapterDao.list(mangaId).map { it.toSChapter() }
        val askDetails = withDetails || !entity.initialized
        val update = source.getMangaUpdate(sManga, existing, fetchDetails = askDetails, fetchChapters = true)
        val details = if (askDetails) update.manga() else sManga
        val chapters = update.chapters()
        if (chapters.isEmpty() && existing.isNotEmpty()) throw EmptySourceList()
        val now = System.currentTimeMillis()
        // Read again: a heart, a note or a switch changed while the site was answering must stay.
        if (askDetails) db.withTransaction {
            val entity = mangaDao.get(mangaId) ?: return@withTransaction
            val info = entity.info()
            val old = info.source
            val fresh = SeriesInfo(
                title = details.title.ifBlank { old.title },
                author = details.author ?: old.author,
                artist = details.artist ?: old.artist,
                description = details.description ?: old.description,
                genres = details.genreNames().joinToString("\n").ifEmpty { old.genres },
            )
            mangaDao.update(
                entity.with(info.refreshed(fresh)).copy(
                    status = details.status,
                    thumbnailUrl = details.thumbnail_url ?: entity.thumbnailUrl,
                    initialized = true,
                    sourceReadingMode = runCatching { details.readingMode?.name }.getOrNull() ?: entity.sourceReadingMode,
                    // Copertina cambiata: il colore va ricalcolato.
                    coverColorDone = entity.coverColorDone && (details.thumbnail_url == null || details.thumbnail_url == entity.thumbnailUrl),
                ),
            )
        }
        val http = source as? HttpSource
        val fresh = chapters.mapIndexed { i, c ->
            runCatching { http?.prepareNewChapter(c, details) }
            ChapterEntity(
                mangaId = mangaId,
                url = c.url,
                name = c.name.ifBlank { "Chapter" },
                number = c.chapter_number.takeIf { it >= 0 } ?: guessNumber(c.name),
                scanlator = c.scanlator?.takeIf { it.isNotBlank() },
                dateUpload = c.date_upload,
                sourceOrder = i,
                dateFetch = now,
            )
        }.distinctBy { it.url }
        chapterDao.sync(mangaId, fresh, io.github.cascodombra.sumika.tracking.TrackPull.reached(context, db, mangaId, "manga"))
        // Last: a check cut short before this point has not been done.
        mangaDao.setLastRefresh(mangaId, now)
    }

    /**
     * Moves a series to another source: the new entry joins the library with the read chapters,
     * reading time and (optionally) categories of the old one. Returns the new id.
     */
    suspend fun migrate(fromId: Long, source: Source, target: SManga, options: MigrationOptions): Long = withContext(Dispatchers.IO) {
        val old = mangaDao.get(fromId) ?: error("Series not found")
        val toId = open(source, target)
        if (toId == fromId) return@withContext toId
        refresh(toId)
        // All or nothing, and seen by the pages at once: a series of a hidden category must never show up there on the way.
        db.withTransaction {
            val oldChapters = chapterDao.list(fromId)
            val newChapters = chapterDao.list(toId)
            // Never swap a series for an empty one: the library entry and its progress would look lost.
            if (newChapters.isEmpty() && oldChapters.isNotEmpty()) throw EmptySourceList()
            if (options.categories) categoryDao.carry(fromId, toId)
            if (options.chapters) {
                val moved = transferProgress(
                    oldChapters.map { Progress(it.number, it.read, it.lastPage.toLong(), it.readMillis, it.lastReadAt) },
                    newChapters.map { it.number },
                )
                val marked = oldChapters.filter { it.bookmark && it.number >= 0 }.mapTo(HashSet()) { it.number }
                val changed = newChapters.zip(moved).mapNotNull { (c, p) ->
                    val kept = if (c.number in marked) c.copy(bookmark = true) else c
                    if (p == null) kept.takeIf { it != c }
                    else p.let { kept.copy(read = c.read || it.done, lastPage = if (it.done) c.lastPage else it.position.toInt(), readMillis = c.readMillis + it.millis, lastReadAt = maxOf(c.lastReadAt, it.lastAt)) }
                }
                if (changed.isNotEmpty()) chapterDao.update(changed)
            }
            // Both read again: they may have changed while the new source was answering.
            val old = mangaDao.get(fromId) ?: old
            val fresh = mangaDao.get(toId)!!
            mangaDao.update(
                fresh.with(old.info().carriedTo(fresh.info(), System.currentTimeMillis())).copy(
                    favorite = true,
                    dateAdded = if (old.favorite && old.dateAdded > 0) old.dateAdded else System.currentTimeMillis(),
                    readerMode = fresh.readerMode ?: old.readerMode,
                    readMillis = fresh.readMillis + if (options.chapters) old.readMillis else 0,
                    lastReadAt = maxOf(fresh.lastReadAt, if (options.chapters) old.lastReadAt else 0),
                    autoDownload = if (fresh.autoDownload == 0L && old.autoDownload > 0) System.currentTimeMillis() else fresh.autoDownload,
                ),
            )
            // Time is moved, not copied: counted once in stats even if the original stays or comes back later.
            if (options.chapters) {
                clearRealHistory(fromId)
                activityDao.moveSeries(ActivityEntity.KIND_MANGA, fromId, toId)
            }
            if (!options.keepOriginal) mangaDao.setFavorite(fromId, false, old.dateAdded)
        }
        toId
    }

    suspend fun setFavorite(mangaId: Long, favorite: Boolean) =
        mangaDao.setFavorite(mangaId, favorite, System.currentTimeMillis())

    /** New chapters found from now on download by themselves, or no longer do. */
    suspend fun setAutoDownload(mangaId: Long, on: Boolean) = mangaDao.setAutoDownload(mangaId, if (on) System.currentTimeMillis() else 0)
    suspend fun setReaderMode(mangaId: Long, mode: ReaderMode?) = mangaDao.setReaderMode(mangaId, mode?.name)
    suspend fun setNote(mangaId: Long, note: String?) = mangaDao.setNote(mangaId, normalizeNote(note))

    /** Changes the details by hand: they stay as written when the source is asked again. */
    suspend fun editInfo(mangaId: Long, values: Map<InfoField, String?>, restored: Set<InfoField>) = db.withTransaction {
        val entity = mangaDao.get(mangaId) ?: return@withTransaction
        val edited = entity.with(entity.info().edit(values, System.currentTimeMillis(), restored))
        // The list page was found by title: the new one may lead to a better match.
        mangaDao.update(if (edited.title != entity.title) edited.copy(scoresAt = 0) else edited)
    }

    suspend fun setCustomCover(mangaId: Long, path: String?) = mangaDao.setCustomCover(mangaId, path)

    /** Copies the picked image into app storage, updates the DB, and triggers accent color recomputation. */
    suspend fun updateCustomCover(mangaId: Long, uri: android.net.Uri): Result<String> = runCatching {
        val path = saveCustomCover(context, uri, isAnime = false, id = mangaId)
        db.withTransaction {
            mangaDao.setCustomCover(mangaId, path)
            mangaDao.clearCoverColorDone(mangaId)
        }
        path
    }.onFailure { android.util.Log.w("Sumika", "Failed to update custom cover for manga $mangaId", it) }

    /** Deletes any custom cover file for [mangaId], clears the DB path, and triggers accent color recomputation. */
    suspend fun resetCustomCover(mangaId: Long) = withContext(Dispatchers.IO) {
        val stored = mangaDao.get(mangaId)?.customCover
        if (!stored.isNullOrBlank()) {
            val file = localCoverFile(stored)
            evictCoverCache(context, file.absolutePath, file.lastModified())
        }
        deleteCustomCoverFile(context.filesDir, isAnime = false, id = mangaId, storedPath = stored)
        db.withTransaction {
            mangaDao.setCustomCover(mangaId, null)
            mangaDao.clearCoverColorDone(mangaId)
        }
    }
    suspend fun setReaderOrientation(mangaId: Long, orientation: String?) = mangaDao.setReaderOrientation(mangaId, orientation)
    suspend fun setReaderBackground(mangaId: Long, background: String?) = mangaDao.setReaderBackground(mangaId, background)
    suspend fun setCoverColor(mangaId: Long, color: Int?) = mangaDao.setCoverColor(mangaId, color)
    // In chunks: Android 8-11 allow at most 999 values in one query, and long series have more chapters.
    suspend fun setRead(ids: List<Long>, read: Boolean) {
        if (Incognito.on) {
            val blanks = ids.chunked(500).flatMap { chapterDao.byIds(it) }.associate { it.id to it.blank() }
            return Incognito.updateManga { it.setDone(blanks, read) }
        }
        ids.chunked(500).forEach { batch ->
            recordCompletion(context, db, "manga", batch, read) {
                chapterDao.setRead(batch, read)
            }
        }
    }

    /** Kept in incognito too, like adding a series to the library: it is asked for, not a trace of what was read. */
    suspend fun setBookmark(ids: List<Long>, on: Boolean) = ids.chunked(500).forEach { chapterDao.setBookmark(it, on) }
    fun bookmarked(chapterId: Long): Flow<Boolean> = chapterDao.bookmarked(chapterId).map { it == true }.distinctUntilChanged()

    /** [session]: the incognito session the page was opened in. Then it never reaches the database, even if the session has just ended. */
    suspend fun saveProgress(chapterId: Long, page: Int, count: Int, session: Int?) {
        // Ultima pagina vista = capitolo letto.
        val read = count > 0 && page >= count - 1
        val now = System.currentTimeMillis()
        if (session != null) {
            val blank = chapterDao.get(chapterId)?.blank() ?: return
            return Incognito.updateManga(session) { it.progress(chapterId, blank, page.toLong(), count.toLong(), read, now) }
        }
        recordCompletion(context, db, "manga", listOf(chapterId), read) {
            chapterDao.saveProgress(chapterId, page, count, read = read, now = now)
        }
    }

    /** All-time statistics; null when nothing was read yet. */
    suspend fun stats(): io.github.cascodombra.sumika.data.Stats? = if (Incognito.on) null else withContext(Dispatchers.IO) {
        io.github.cascodombra.sumika.data.computeStats(activityDao.manga(Int.MIN_VALUE, Int.MAX_VALUE), ActivityEntity.KIND_MANGA)
    }

    suspend fun addReadTime(chapterId: Long, mangaId: Long, ms: Long, session: Int?) {
        if (ms <= 0) return
        val now = System.currentTimeMillis()
        if (session != null) {
            val blank = chapterDao.get(chapterId)?.blank() ?: return
            return Incognito.updateManga(session) { it.addTime(chapterId, blank, ms, now) }
        }
        chapterDao.addReadTime(chapterId, ms, now)
        mangaDao.addReadTime(mangaId, ms, now)
        val local = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault())
        activityDao.record(ActivityEntity.KIND_MANGA, chapterId, mangaId, local.toLocalDate().toEpochDay().toInt(), local.hour, ms, now)
    }

    /**
     * Salva i voti. [checkedAt] è quando sono stati letti; se il voto MAL non si è potuto leggere la
     * data viene anticipata, così il controllo settimanale si ripete dopo [retryAfterMs].
     */
    suspend fun saveScores(mangaId: Long, scores: Scores?, weekMs: Long, retryAfterMs: Long) {
        val now = System.currentTimeMillis()
        val at = if (scores?.malFailed == true) now - weekMs + retryAfterMs else now
        mangaDao.setScores(mangaId, scores?.anilistId, scores?.malId, scores?.anilistScore, scores?.malScore, at)
    }

    /** Pagine di un capitolo, nell'ordine della sorgente. */
    suspend fun pages(chapter: ChapterEntity, manga: MangaEntity, session: java.io.File? = null): List<Page> = withContext(Dispatchers.IO) {
        val source = source(manga.source) ?: throw MissingSourceException()
        if (source is io.github.cascodombra.sumika.local.LocalSource) source.getPageList(chapter.toSChapter(), session)
        else source.getPageList(chapter.toSChapter())
    }

    /** Capitolo seguente e precedente nell'ordine di lettura (il contrario dell'elenco della sorgente). */
    suspend fun neighbours(chapter: ChapterEntity): Pair<ChapterEntity?, ChapterEntity?> {
        val list = chaptersOnce(chapter.mangaId)
        val skip = AppPrefs.skipDuplicates(context, chapter.mangaId)
        if (!skip) return chapterNeighbours(list, chapter.id, emptyMap(), false)
        val ranks = priorityRankMap(scanlatorDao.list(chapter.mangaId))
        return chapterNeighbours(list, chapter.id, ranks, true)
    }

    /**
     * Modalità per una serie: quella scelta dall'utente, poi quella suggerita dalla sorgente, poi i
     * generi (webtoon, manhwa, manhua, a colori = striscia continua), infine la predefinita.
     */
    fun readerModeFor(manga: MangaEntity, default: ReaderMode): ReaderMode {
        manga.readerMode?.let { m -> ReaderMode.entries.firstOrNull { it.name == m } }?.let { return it }
        when (manga.sourceReadingMode) {
            "RightToLeft" -> return ReaderMode.RIGHT_TO_LEFT
            "LeftToRight" -> return ReaderMode.LEFT_TO_RIGHT
            "LongStrip" -> return ReaderMode.LONG_STRIP
        }
        val g = manga.genreList.map { it.lowercase() }
        if (g.any { it.contains("webtoon") || it.contains("manhwa") || it.contains("manhua") || it.contains("long strip") || it.contains("full color") }) {
            return ReaderMode.LONG_STRIP
        }
        return default
    }
}

class MissingSourceException : Exception("The extension for this series is not installed")

/** Numero del capitolo dal nome, quando la sorgente non lo dà ("Ch. 12.5", "Capitolo 3"). */
internal fun guessNumber(name: String): Float {
    val m = Regex("""(?i)(?:ch(?:apter|\.)?|cap(?:itolo|\.)?|ep(?:isode|\.)?|#)\s*(\d+(?:[.,]\d+)?)""").find(name)
        ?: Regex("""(\d+(?:[.,]\d+)?)""").find(name)
    return m?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull() ?: -1f
}

@Suppress("DEPRECATION")
private fun SManga.genreNames(): List<String> {
    val list = runCatching { genres }.getOrNull().orEmpty()
    if (list.isNotEmpty()) return list.map { it.trim() }.filter { it.isNotEmpty() }
    return genre?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
}

@Suppress("DEPRECATION")
private fun MangaEntity.toSManga(): SManga = SManga.create().also {
    it.url = url
    // The source gets back its own words, never the ones changed by hand.
    val own = info().source
    it.title = own.title
    it.thumbnail_url = thumbnailUrl
    it.author = own.author
    it.artist = own.artist
    it.description = own.description
    it.genre = own.genres?.split('\n')?.filter { g -> g.isNotBlank() }?.joinToString(", ")?.ifEmpty { null }
    it.status = status
    it.initialized = initialized
}

private fun ChapterEntity.toSChapter(): SChapter = SChapter.create().also {
    it.url = url
    it.name = name
    it.chapter_number = number
    it.scanlator = scanlator
    it.date_upload = dateUpload
}
