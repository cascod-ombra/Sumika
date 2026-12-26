package io.github.cascodombra.sumika.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Una serie vista almeno una volta (aperta da Esplora o in libreria). Il tempo di lettura totale e
 * l'ultima lettura stanno anche qui, così non si perdono se un capitolo sparisce dalla sorgente.
 */
@Entity(tableName = "manga", indices = [Index(value = ["source", "url"], unique = true), Index("favorite")])
data class MangaEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: Long,
    val url: String,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    /** Generi separati da "\n". */
    val genres: String? = null,
    val status: Int = 0,
    @ColumnInfo(name = "thumbnail_url") val thumbnailUrl: String? = null,
    val initialized: Boolean = false,
    val favorite: Boolean = false,
    @ColumnInfo(name = "date_added") val dateAdded: Long = 0,
    /** Modalità scelta dall'utente per questa serie (nome di [ReaderMode]); null = automatica. */
    @ColumnInfo(name = "reader_mode") val readerMode: String? = null,
    /** Modalità suggerita dalla sorgente (lib 1.7), se c'è. */
    @ColumnInfo(name = "source_reading_mode") val sourceReadingMode: String? = null,
    /** Colore ricavato dalla copertina (ARGB); null = da calcolare o copertina grigia. */
    @ColumnInfo(name = "cover_color") val coverColor: Int? = null,
    @ColumnInfo(name = "cover_color_done") val coverColorDone: Boolean = false,
    @ColumnInfo(name = "last_refresh") val lastRefresh: Long = 0,
    @ColumnInfo(name = "read_millis") val readMillis: Long = 0,
    @ColumnInfo(name = "last_read_at") val lastReadAt: Long = 0,
    @ColumnInfo(name = "anilist_id") val anilistId: Int? = null,
    @ColumnInfo(name = "mal_id") val malId: Int? = null,
    /** Voto medio AniList, 0–100. */
    @ColumnInfo(name = "anilist_score") val anilistScore: Int? = null,
    /** Voto MyAnimeList, 0–10. */
    @ColumnInfo(name = "mal_score") val malScore: Double? = null,
    @ColumnInfo(name = "scores_at") val scoresAt: Long = 0,
    val note: String? = null,
    @ColumnInfo(name = "custom_cover") val customCover: String? = null,
    @ColumnInfo(name = "reader_orientation") val readerOrientation: String? = null,
    @ColumnInfo(name = "reader_background") val readerBackground: String? = null,
    /** New chapters found from this time on download by themselves; 0 = off. */
    @ColumnInfo(name = "auto_download", defaultValue = "0") val autoDownload: Long = 0,
    /** What the source says where the user changed the details by hand; see [EditedInfo]. */
    @ColumnInfo(name = "source_info") val sourceInfo: String? = null,
) {
    val genreList: List<String> get() = genres?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
}

@Entity(
    tableName = "chapter",
    foreignKeys = [ForeignKey(entity = MangaEntity::class, parentColumns = ["id"], childColumns = ["manga_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["manga_id", "url"], unique = true), Index("last_read_at")],
)
data class ChapterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "manga_id") val mangaId: Long,
    val url: String,
    val name: String,
    val number: Float = -1f,
    val scanlator: String? = null,
    @ColumnInfo(name = "date_upload") val dateUpload: Long = 0,
    /** Posizione nell'elenco della sorgente: 0 = il primo che la sorgente mostra (di solito il più nuovo). */
    @ColumnInfo(name = "source_order") val sourceOrder: Int = 0,
    @ColumnInfo(name = "date_fetch") val dateFetch: Long = 0,
    val read: Boolean = false,
    val bookmark: Boolean = false,
    @ColumnInfo(name = "last_page") val lastPage: Int = 0,
    @ColumnInfo(name = "page_count") val pageCount: Int = 0,
    @ColumnInfo(name = "last_read_at") val lastReadAt: Long = 0,
    @ColumnInfo(name = "read_millis") val readMillis: Long = 0,
    /** Already seen to by the automatic download: deleted or cancelled, it does not come back by itself. */
    @ColumnInfo(name = "auto_queued", defaultValue = "0") val autoQueued: Boolean = false,
)

@Dao
interface MangaDao {
    // A caught-up ongoing series is still eligible. Empty catalogues are not completions.
    @Query("""SELECT anilist_id AS anilistId, mal_id AS malId, title, genres,
        (status = 2 AND EXISTS(SELECT 1 FROM chapter WHERE manga_id = manga.id)
         AND NOT EXISTS(SELECT 1 FROM chapter WHERE manga_id = manga.id AND read = 0)) AS finished,
        last_read_at AS recent, 0 AS score FROM manga
        WHERE last_read_at > 0 OR favorite = 1 OR status = 2 ORDER BY last_read_at DESC""")
    fun interests(): Flow<List<Interest>>

    @Query("SELECT * FROM manga WHERE id = :id")
    fun observe(id: Long): Flow<MangaEntity?>

    @Query("SELECT * FROM manga WHERE id = :id")
    suspend fun get(id: Long): MangaEntity?

    @Query("SELECT * FROM manga WHERE source = :source AND url = :url")
    suspend fun find(source: Long, url: String): MangaEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(manga: MangaEntity): Long

    @Update
    suspend fun update(manga: MangaEntity)

    @Query("UPDATE manga SET last_refresh = :now WHERE id = :id")
    suspend fun setLastRefresh(id: Long, now: Long)

    /** Out of the library, the automatic download goes off too: it must not start again when the series comes back. */
    @Query("UPDATE manga SET favorite = :favorite, date_added = :now, auto_download = CASE WHEN :favorite THEN auto_download ELSE 0 END WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean, now: Long)

    @Query("UPDATE manga SET auto_download = :since WHERE id = :id")
    suspend fun setAutoDownload(id: Long, since: Long)

    @Query("SELECT * FROM manga WHERE favorite = 1 AND auto_download > 0 ORDER BY title COLLATE NOCASE")
    fun autoDownloads(): Flow<List<MangaEntity>>

    @Query("SELECT * FROM manga WHERE favorite = 1 AND auto_download > 0")
    suspend fun autoDownloadsOnce(): List<MangaEntity>

    @Query("UPDATE manga SET reader_mode = :mode WHERE id = :id")
    suspend fun setReaderMode(id: Long, mode: String?)

    @Query("UPDATE manga SET note = :note WHERE id = :id")
    suspend fun setNote(id: Long, note: String?)

    @Query("UPDATE manga SET custom_cover = :path WHERE id = :id")
    suspend fun setCustomCover(id: Long, path: String?)

    @Query("UPDATE manga SET cover_color_done = 0 WHERE id = :id")
    suspend fun clearCoverColorDone(id: Long)

    @Query("SELECT source, url, custom_cover FROM manga WHERE custom_cover IS NOT NULL AND custom_cover != ''")
    fun customCovers(): Flow<List<CustomCoverRow>>

    @Query("UPDATE manga SET reader_orientation = :orientation WHERE id = :id")
    suspend fun setReaderOrientation(id: Long, orientation: String?)

    @Query("UPDATE manga SET reader_background = :background WHERE id = :id")
    suspend fun setReaderBackground(id: Long, background: String?)

    @Query("UPDATE manga SET cover_color = :color, cover_color_done = 1 WHERE id = :id")
    suspend fun setCoverColor(id: Long, color: Int?)

    @Query("UPDATE manga SET read_millis = read_millis + :ms, last_read_at = :now WHERE id = :id")
    suspend fun addReadTime(id: Long, ms: Long, now: Long)

    @Query(
        "UPDATE manga SET anilist_id = :anilistId, mal_id = :malId, anilist_score = :anilistScore, " +
            "mal_score = CASE WHEN mal_id = :malId THEN COALESCE(:malScore, mal_score) ELSE :malScore END, scores_at = :now WHERE id = :id",
    )
    suspend fun setScores(id: Long, anilistId: Int?, malId: Int?, anilistScore: Int?, malScore: Double?, now: Long)

    @Query("SELECT * FROM manga WHERE favorite = 1 ORDER BY title COLLATE NOCASE")
    fun favorites(): Flow<List<MangaEntity>>

    @Query("SELECT * FROM manga WHERE favorite = 1")
    suspend fun favoritesOnce(): List<MangaEntity>

    /** Series worth keeping in a backup: in the library, read at least once or changed by hand. */
    @Query("SELECT * FROM manga WHERE favorite = 1 OR last_read_at > 0 OR read_millis > 0 OR source_info IS NOT NULL")
    suspend fun keptOnce(): List<MangaEntity>

    /** Library rows with chapter counts, for the grid, its filters and sorting. */
    @Query(
        """SELECT manga.*,
            (SELECT COUNT(*) FROM chapter c WHERE c.manga_id = manga.id) AS total,
            (SELECT COUNT(*) FROM chapter c WHERE c.manga_id = manga.id AND c.read = 0) AS unread,
            (SELECT COUNT(*) FROM chapter c WHERE c.manga_id = manga.id AND c.read = 0 AND c.date_fetch > manga.date_added) AS fresh,
            (SELECT MAX(c.date_upload) FROM chapter c WHERE c.manga_id = manga.id) AS latest_upload
        FROM manga WHERE favorite = 1""",
    )
    fun library(): Flow<List<LibraryRow>>

    /** The same rows as if nothing had ever been read, for an incognito session. */
    @Query(
        """SELECT manga.*,
            (SELECT COUNT(*) FROM chapter c WHERE c.manga_id = manga.id) AS total,
            (SELECT COUNT(*) FROM chapter c WHERE c.manga_id = manga.id) AS unread,
            (SELECT COUNT(*) FROM chapter c WHERE c.manga_id = manga.id AND c.date_fetch > manga.date_added) AS fresh,
            (SELECT MAX(c.date_upload) FROM chapter c WHERE c.manga_id = manga.id) AS latest_upload
        FROM manga WHERE favorite = 1""",
    )
    fun libraryUnread(): Flow<List<LibraryRow>>

    @Query("SELECT * FROM manga WHERE id IN (:ids)")
    fun byIds(ids: List<Long>): Flow<List<MangaEntity>>

    /** Colours chosen by an older version are worked out again when the series is next shown. */
    @Query("UPDATE manga SET cover_color = NULL, cover_color_done = 0")
    suspend fun forgetCoverColors()

    /** Series read at least once, newest first, with the chapter read last. */
    @Query(
        """SELECT manga.*, c.id AS chapter_id, c.name AS chapter_name, c.last_page AS chapter_page,
            c.page_count AS chapter_pages, c.read AS chapter_read
        FROM manga LEFT JOIN chapter c ON c.id = (
            SELECT id FROM chapter WHERE manga_id = manga.id AND last_read_at > 0 ORDER BY last_read_at DESC LIMIT 1)
        WHERE manga.last_read_at > 0 ORDER BY manga.last_read_at DESC LIMIT :limit""",
    )
    fun history(limit: Int): Flow<List<HistoryRow>>

    @Query("UPDATE manga SET last_read_at = 0, read_millis = 0 WHERE id = :id")
    suspend fun clearHistory(id: Long)
}

@Dao
interface ChapterDao {
    @Query("SELECT * FROM chapter WHERE manga_id = :mangaId ORDER BY source_order")
    fun observe(mangaId: Long): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapter WHERE manga_id = :mangaId ORDER BY source_order")
    suspend fun list(mangaId: Long): List<ChapterEntity>

    @Query("SELECT * FROM chapter WHERE id = :id")
    suspend fun get(id: Long): ChapterEntity?

    @Query("SELECT * FROM chapter WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<ChapterEntity>

    @Query("SELECT * FROM chapter WHERE id IN (:ids)")
    fun observeByIds(ids: List<Long>): Flow<List<ChapterEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(chapters: List<ChapterEntity>)

    @Update
    suspend fun update(chapters: List<ChapterEntity>)

    @Query("DELETE FROM chapter WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)

    @Query("UPDATE chapter SET last_page = :page, page_count = :count, read = read OR :read, last_read_at = :now WHERE id = :id")
    suspend fun saveProgress(id: Long, page: Int, count: Int, read: Boolean, now: Long)

    @Query("UPDATE chapter SET auto_queued = 1 WHERE id IN (:ids)")
    suspend fun setAutoQueued(ids: List<Long>)

    @Query("UPDATE chapter SET bookmark = :on WHERE id IN (:ids)")
    suspend fun setBookmark(ids: List<Long>, on: Boolean)

    @Query("SELECT bookmark FROM chapter WHERE id = :id")
    fun bookmarked(id: Long): Flow<Boolean?>

    @Query("UPDATE chapter SET read = :read, last_page = CASE WHEN :read THEN last_page ELSE 0 END WHERE id IN (:ids)")
    suspend fun setRead(ids: List<Long>, read: Boolean)

    @Query("UPDATE chapter SET read_millis = read_millis + :ms, last_read_at = :now WHERE id = :id")
    suspend fun addReadTime(id: Long, ms: Long, now: Long)

    /** New chapters of library series: found by a refresh after the series was added. */
    @Query(
        """SELECT c.*, m.title AS manga_title, m.thumbnail_url AS manga_cover, m.custom_cover AS manga_custom_cover, m.source AS manga_source
        FROM chapter c JOIN manga m ON m.id = c.manga_id
        WHERE m.favorite = 1 AND c.date_fetch > 0 AND c.date_fetch > m.date_added
        ORDER BY c.date_fetch DESC, c.date_upload DESC LIMIT :limit""",
    )
    fun updates(limit: Int): Flow<List<UpdateRow>>

    /** Chapters found since [since] in library series (for the update summary and notification). */
    @Query(
        """SELECT c.*, m.title AS manga_title, m.thumbnail_url AS manga_cover, m.custom_cover AS manga_custom_cover, m.source AS manga_source
        FROM chapter c JOIN manga m ON m.id = c.manga_id
        WHERE m.favorite = 1 AND c.date_fetch >= :since AND c.date_fetch > m.date_added
        ORDER BY c.date_upload DESC""",
    )
    suspend fun foundSince(since: Long): List<UpdateRow>

    /** When something last came out for each library series, to check quiet ones less often. */
    @Query(
        """SELECT c.manga_id AS id,
            MAX(CASE WHEN c.date_upload > 0 AND c.date_upload <= :now THEN c.date_upload ELSE 0 END) AS released,
            MAX(CASE WHEN c.date_fetch > s.date_added THEN c.date_fetch ELSE 0 END) AS found,
            MAX(c.date_fetch) AS fetched
        FROM chapter c JOIN manga s ON s.id = c.manga_id WHERE s.favorite = 1 GROUP BY c.manga_id""",
    )
    suspend fun newestReleases(now: Long): List<NewestRelease>

    @Query("UPDATE chapter SET last_read_at = 0, read_millis = 0 WHERE manga_id = :mangaId")
    suspend fun clearHistory(mangaId: Long)

    @Query("UPDATE chapter SET last_read_at = 0, read_millis = 0, read = 0, last_page = 0 WHERE manga_id = :mangaId")
    suspend fun clearHistoryAndUnread(mangaId: Long)

    /**
     * Sostituisce l'elenco dei capitoli conservando lo stato di lettura. Un capitolo sparito dalla
     * sorgente ma con lo stesso numero di uno nuovo (ricaricato dal gruppo) passa lo stato al nuovo.
     */
    @Transaction
    /** [readUpTo]: what the user's account says was read already, elsewhere; a chapter that arrives now and is among those is not news. */
    suspend fun sync(mangaId: Long, fresh: List<ChapterEntity>, readUpTo: Int = 0) {
        val old = list(mangaId)
        if (fresh.isEmpty() && old.isNotEmpty()) throw EmptySourceList()
        val byUrl = old.associateBy { it.url }
        val freshUrls = fresh.mapTo(HashSet()) { it.url }
        // Only real releases are news: see isNewRelease.
        val known = fresh.count { it.url in byUrl }
        val maxKnown = old.maxOfOrNull { it.number } ?: -1f
        val gone = old.filter { it.url !in freshUrls }
        val goneByNumber = gone.filter { it.number >= 0 }.associateBy { it.number }
        val updates = ArrayList<ChapterEntity>()
        val inserts = ArrayList<ChapterEntity>()
        for (c in fresh) {
            val prev = byUrl[c.url]
            if (prev != null) {
                updates += prev.copy(
                    name = c.name, number = c.number, scanlator = c.scanlator,
                    dateUpload = c.dateUpload, sourceOrder = c.sourceOrder,
                )
            } else {
                val moved = goneByNumber[c.number]?.takeIf { c.number >= 0 }
                inserts += if (moved != null) {
                    c.copy(dateFetch = moved.dateFetch, read = moved.read, bookmark = moved.bookmark, lastPage = moved.lastPage, pageCount = moved.pageCount, lastReadAt = moved.lastReadAt, readMillis = moved.readMillis, autoQueued = moved.autoQueued)
                } else if (readUpTo > 0 && c.number >= 0 && c.number <= readUpTo) {
                    c.copy(read = true, dateFetch = 0)
                } else {
                    if (isNewRelease(known, c.number, maxKnown)) c else c.copy(dateFetch = 0)
                }
            }
        }
        // In chunks: Android 8-11 allow at most 999 values in one query.
        gone.map { it.id }.chunked(500).forEach { delete(it) }
        if (updates.isNotEmpty()) update(updates)
        if (inserts.isNotEmpty()) insert(inserts)
    }
}

data class LibraryRow(
    @Embedded val manga: MangaEntity,
    val total: Int,
    val unread: Int,
    val fresh: Int,
    @ColumnInfo(name = "latest_upload") val latestUpload: Long?,
)

data class HistoryRow(
    @Embedded val manga: MangaEntity,
    @ColumnInfo(name = "chapter_id") val chapterId: Long?,
    @ColumnInfo(name = "chapter_name") val chapterName: String?,
    @ColumnInfo(name = "chapter_page") val chapterPage: Int?,
    @ColumnInfo(name = "chapter_pages") val chapterPages: Int?,
    @ColumnInfo(name = "chapter_read") val chapterRead: Boolean?,
)

data class UpdateRow(
    @Embedded val chapter: ChapterEntity,
    @ColumnInfo(name = "manga_title") val mangaTitle: String,
    @ColumnInfo(name = "manga_cover") val mangaCover: String?,
    @ColumnInfo(name = "manga_source") val mangaSource: Long,
    @ColumnInfo(name = "manga_custom_cover") val mangaCustomCover: String? = null,
)

data class CustomCoverRow(
    val source: Long,
    val url: String,
    @ColumnInfo(name = "custom_cover") val customCover: String,
)

@Entity(tableName = "category")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "sort") val order: Int = 0,
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
)

@Entity(
    tableName = "manga_category",
    primaryKeys = ["manga_id", "category_id"],
    foreignKeys = [
        ForeignKey(MangaEntity::class, ["id"], ["manga_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(CategoryEntity::class, ["id"], ["category_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("category_id")],
)
data class MangaCategory(
    @ColumnInfo(name = "manga_id") val mangaId: Long,
    @ColumnInfo(name = "category_id") val categoryId: Long,
)

@Dao
interface CategoryDao {
    @Query("SELECT * FROM category ORDER BY sort, name COLLATE NOCASE")
    fun all(): Flow<List<CategoryEntity>>

    @Insert
    suspend fun insert(category: CategoryEntity): Long

    @Query("UPDATE category SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("UPDATE category SET hidden = :hidden WHERE id = :id")
    suspend fun setHidden(id: Long, hidden: Boolean)

    @Query("DELETE FROM category WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM manga_category")
    fun links(): Flow<List<MangaCategory>>

    @Query("SELECT * FROM manga_category")
    suspend fun linksOnce(): List<MangaCategory>

    @Query("SELECT * FROM category ORDER BY sort")
    suspend fun allOnce(): List<CategoryEntity>

    @Query("SELECT category_id FROM manga_category WHERE manga_id = :mangaId")
    suspend fun categoriesOf(mangaId: Long): List<Long>

    @Query("DELETE FROM manga_category WHERE manga_id = :mangaId")
    suspend fun clear(mangaId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(links: List<MangaCategory>)

    @Transaction
    suspend fun setCategories(mangaId: Long, ids: List<Long>) {
        clear(mangaId)
        link(ids.map { MangaCategory(mangaId, it) })
    }

    /** The series [to] takes the categories of [from] (see [carriedCategories]). */
    @Transaction
    suspend fun carry(from: Long, to: Long) =
        setCategories(to, carriedCategories(categoriesOf(from), categoriesOf(to), allOnce().filter { it.hidden }.mapTo(HashSet()) { it.id }))
}

/** Anime categories: kept apart from the manga ones, so each mode has its own list. */
@Entity(tableName = "anime_category")
data class AnimeCategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "sort") val order: Int = 0,
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
)

@Entity(
    tableName = "anime_category_link",
    primaryKeys = ["anime_id", "category_id"],
    foreignKeys = [
        ForeignKey(AnimeEntity::class, ["id"], ["anime_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(AnimeCategoryEntity::class, ["id"], ["category_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("category_id")],
)
data class AnimeCategoryLink(
    @ColumnInfo(name = "anime_id") val animeId: Long,
    @ColumnInfo(name = "category_id") val categoryId: Long,
)

@Dao
interface AnimeCategoryDao {
    @Query("SELECT * FROM anime_category ORDER BY sort, name COLLATE NOCASE")
    fun all(): Flow<List<AnimeCategoryEntity>>

    @Query("SELECT * FROM anime_category ORDER BY sort")
    suspend fun allOnce(): List<AnimeCategoryEntity>

    @Insert
    suspend fun insert(category: AnimeCategoryEntity): Long

    @Query("UPDATE anime_category SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("UPDATE anime_category SET hidden = :hidden WHERE id = :id")
    suspend fun setHidden(id: Long, hidden: Boolean)

    @Query("DELETE FROM anime_category WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM anime_category_link")
    fun links(): Flow<List<AnimeCategoryLink>>

    @Query("SELECT * FROM anime_category_link")
    suspend fun linksOnce(): List<AnimeCategoryLink>

    @Query("SELECT category_id FROM anime_category_link WHERE anime_id = :animeId")
    suspend fun categoriesOf(animeId: Long): List<Long>

    @Query("DELETE FROM anime_category_link WHERE anime_id = :animeId")
    suspend fun clear(animeId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(links: List<AnimeCategoryLink>)

    @Transaction
    suspend fun setCategories(animeId: Long, ids: List<Long>) {
        clear(animeId)
        link(ids.map { AnimeCategoryLink(animeId, it) })
    }

    /** The series [to] takes the categories of [from] (see [carriedCategories]). */
    @Transaction
    suspend fun carry(from: Long, to: Long) =
        setCategories(to, carriedCategories(categoriesOf(from), categoriesOf(to), allOnce().filter { it.hidden }.mapTo(HashSet()) { it.id }))
}

/** Ranked scanlator priority per manga series. Lower rank is preferred. */
@Entity(
    tableName = "scanlator_priority",
    primaryKeys = ["manga_id", "scanlator"],
    foreignKeys = [ForeignKey(entity = MangaEntity::class, parentColumns = ["id"], childColumns = ["manga_id"], onDelete = ForeignKey.CASCADE)],
)
data class ScanlatorPriority(
    @ColumnInfo(name = "manga_id") val mangaId: Long,
    val scanlator: String,
    val rank: Int,
)

@Dao
interface ScanlatorPriorityDao {
    @Query("SELECT * FROM scanlator_priority WHERE manga_id = :mangaId ORDER BY rank")
    fun observe(mangaId: Long): Flow<List<ScanlatorPriority>>

    @Query("SELECT * FROM scanlator_priority WHERE manga_id = :mangaId ORDER BY rank")
    suspend fun list(mangaId: Long): List<ScanlatorPriority>

    @Query("DELETE FROM scanlator_priority WHERE manga_id = :mangaId")
    suspend fun clear(mangaId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(items: List<ScanlatorPriority>)

    @Transaction
    suspend fun replace(mangaId: Long, items: List<ScanlatorPriority>) {
        clear(mangaId)
        if (items.isNotEmpty()) insert(items)
    }
}

/** Version 9 -> 10: title, author, description and tags can be changed by hand. */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_9_10_SQL.forEach(db::execSQL)
    }
}

internal val MIGRATION_9_10_SQL = listOf(
    "ALTER TABLE `manga` ADD COLUMN `source_info` TEXT",
    "ALTER TABLE `anime` ADD COLUMN `source_info` TEXT",
)

/** Version 8 -> 9: automatic downloads, and how much of a tracker's progress was already brought here. */
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_8_9_SQL.forEach(db::execSQL)
    }
}

internal val MIGRATION_8_9_SQL = listOf(
    "ALTER TABLE `manga` ADD COLUMN `auto_download` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `chapter` ADD COLUMN `auto_queued` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `anime` ADD COLUMN `auto_download` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `episode` ADD COLUMN `auto_queued` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `track` ADD COLUMN `pulled` INTEGER NOT NULL DEFAULT -1",
)

/** Version 7 -> 8: per-title notes, custom covers, reader options, hidden categories and scanlator priority. */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_7_8_SQL.forEach(db::execSQL)
    }
}

internal val MIGRATION_7_8_SQL = listOf(
    "ALTER TABLE `manga` ADD COLUMN `note` TEXT",
    "ALTER TABLE `manga` ADD COLUMN `custom_cover` TEXT",
    "ALTER TABLE `manga` ADD COLUMN `reader_orientation` TEXT",
    "ALTER TABLE `manga` ADD COLUMN `reader_background` TEXT",
    "ALTER TABLE `anime` ADD COLUMN `note` TEXT",
    "ALTER TABLE `anime` ADD COLUMN `custom_cover` TEXT",
    "ALTER TABLE `category` ADD COLUMN `hidden` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `anime_category` ADD COLUMN `hidden` INTEGER NOT NULL DEFAULT 0",
    "CREATE TABLE IF NOT EXISTS `scanlator_priority` (`manga_id` INTEGER NOT NULL, `scanlator` TEXT NOT NULL, `rank` INTEGER NOT NULL, PRIMARY KEY(`manga_id`, `scanlator`), FOREIGN KEY(`manga_id`) REFERENCES `manga`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
)

/** Version 6 -> 7: anime categories. Nothing existing changes. */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `anime_category` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `sort` INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `anime_category_link` (`anime_id` INTEGER NOT NULL, `category_id` INTEGER NOT NULL, " +
                "PRIMARY KEY(`anime_id`, `category_id`), " +
                "FOREIGN KEY(`anime_id`) REFERENCES `anime`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`category_id`) REFERENCES `anime_category`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_category_link_category_id` ON `anime_category_link` (`category_id`)")
    }
}

/** Version 1 -> 2: categories. Existing series and progress are untouched. */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `category` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `sort` INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `manga_category` (`manga_id` INTEGER NOT NULL, `category_id` INTEGER NOT NULL, " +
                "PRIMARY KEY(`manga_id`, `category_id`), " +
                "FOREIGN KEY(`manga_id`) REFERENCES `manga`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, " +
                "FOREIGN KEY(`category_id`) REFERENCES `category`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_category_category_id` ON `manga_category` (`category_id`)")
    }
}

/** Version 2 -> 3: anime and episodes. Manga tables are not touched. */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_2_3_SQL.forEach(db::execSQL)
    }
}

internal val MIGRATION_2_3_SQL = listOf<String>(
    "CREATE TABLE IF NOT EXISTS `anime` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `source` INTEGER NOT NULL, `url` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT, `artist` TEXT, `description` TEXT, `genres` TEXT, `status` INTEGER NOT NULL, `thumbnail_url` TEXT, `background_url` TEXT, `initialized` INTEGER NOT NULL, `favorite` INTEGER NOT NULL, `date_added` INTEGER NOT NULL, `cover_color` INTEGER, `cover_color_done` INTEGER NOT NULL, `last_refresh` INTEGER NOT NULL, `watch_millis` INTEGER NOT NULL, `last_watched_at` INTEGER NOT NULL, `anilist_id` INTEGER, `mal_id` INTEGER, `anilist_score` INTEGER, `mal_score` REAL, `scores_at` INTEGER NOT NULL)",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_anime_source_url` ON `anime` (`source`, `url`)",
    "CREATE INDEX IF NOT EXISTS `index_anime_favorite` ON `anime` (`favorite`)",
    "CREATE TABLE IF NOT EXISTS `episode` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `anime_id` INTEGER NOT NULL, `url` TEXT NOT NULL, `name` TEXT NOT NULL, `number` REAL NOT NULL, `scanlator` TEXT, `summary` TEXT, `filler` INTEGER NOT NULL, `date_upload` INTEGER NOT NULL, `source_order` INTEGER NOT NULL, `date_fetch` INTEGER NOT NULL, `seen` INTEGER NOT NULL, `bookmark` INTEGER NOT NULL, `position_ms` INTEGER NOT NULL, `duration_ms` INTEGER NOT NULL, `last_watched_at` INTEGER NOT NULL, `watch_millis` INTEGER NOT NULL, FOREIGN KEY(`anime_id`) REFERENCES `anime`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_episode_anime_id_url` ON `episode` (`anime_id`, `url`)",
    "CREATE INDEX IF NOT EXISTS `index_episode_last_watched_at` ON `episode` (`last_watched_at`)",
)

/**
 * Version 3 -> 4: the activity log for Analytics. It is seeded from what the series tables
 * already know (each chapter and episode, on the day it was last read), so Analytics is not
 * empty at first; from now on time is logged by day and hour.
 */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_3_4_SQL.forEach(db::execSQL)
    }
}

private const val LOCAL_DAY = "CAST(julianday(%s / 1000, 'unixepoch', 'localtime') - 2440587.5 AS INTEGER)"
private const val LOCAL_HOUR = "CAST(strftime('%%H', %s / 1000, 'unixepoch', 'localtime') AS INTEGER)"

internal val MIGRATION_3_4_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `activity` (`kind` INTEGER NOT NULL, `item_id` INTEGER NOT NULL, `series_id` INTEGER NOT NULL, `day` INTEGER NOT NULL, `hour` INTEGER NOT NULL, `millis` INTEGER NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`kind`, `item_id`, `day`, `hour`))",
    "CREATE INDEX IF NOT EXISTS `index_activity_day` ON `activity` (`day`)",
    "INSERT OR IGNORE INTO activity SELECT 0, id, manga_id, ${LOCAL_DAY.format("last_read_at")}, ${LOCAL_HOUR.format("last_read_at")}, read_millis, last_read_at FROM chapter WHERE read_millis > 0 AND last_read_at > 0",
    "INSERT OR IGNORE INTO activity SELECT 1, id, anime_id, ${LOCAL_DAY.format("last_watched_at")}, ${LOCAL_HOUR.format("last_watched_at")}, watch_millis, last_watched_at FROM episode WHERE watch_millis > 0 AND last_watched_at > 0",
)

/**
 * Version 4 -> 5: older builds counted whole lists as new (a source that changed every link, a
 * series that came from another device). Those cannot be told apart from real releases, so the
 * new marks are cleared once; from here isNewRelease decides.
 */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("UPDATE chapter SET date_fetch = 0")
        db.execSQL("UPDATE episode SET date_fetch = 0")
    }
}

@Database(
    entities = [
        MangaEntity::class, ChapterEntity::class, CategoryEntity::class, MangaCategory::class,
        AnimeEntity::class, EpisodeEntity::class, ActivityEntity::class, Track::class,
        AnimeCategoryEntity::class, AnimeCategoryLink::class, ScanlatorPriority::class,
    ],
    version = 10,
    exportSchema = true,
)
abstract class SumikaDatabase : RoomDatabase() {
    abstract fun manga(): MangaDao
    abstract fun chapters(): ChapterDao
    abstract fun categories(): CategoryDao
    abstract fun anime(): AnimeDao
    abstract fun episodes(): EpisodeDao
    abstract fun tracks(): TrackDao
    abstract fun activity(): ActivityDao
    abstract fun animeCategories(): AnimeCategoryDao
    abstract fun scanlatorPriorities(): ScanlatorPriorityDao

    companion object {
        fun build(context: Context): SumikaDatabase =
            Room.databaseBuilder(context, SumikaDatabase::class.java, "sumika.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
                .build()
    }
}
