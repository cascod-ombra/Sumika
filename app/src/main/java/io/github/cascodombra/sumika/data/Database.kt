package io.github.cascodombra.sumika.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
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
)

@Dao
interface MangaDao {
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

    @Query("UPDATE manga SET favorite = :favorite, date_added = :now WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean, now: Long)

    @Query("UPDATE manga SET reader_mode = :mode WHERE id = :id")
    suspend fun setReaderMode(id: Long, mode: String?)

    @Query("UPDATE manga SET cover_color = :color, cover_color_done = 1 WHERE id = :id")
    suspend fun setCoverColor(id: Long, color: Int?)

    @Query("UPDATE manga SET read_millis = read_millis + :ms, last_read_at = :now WHERE id = :id")
    suspend fun addReadTime(id: Long, ms: Long, now: Long)

    @Query(
        "UPDATE manga SET anilist_id = :anilistId, mal_id = :malId, anilist_score = :anilistScore, " +
            "mal_score = :malScore, scores_at = :now WHERE id = :id",
    )
    suspend fun setScores(id: Long, anilistId: Int?, malId: Int?, anilistScore: Int?, malScore: Double?, now: Long)

    @Query("SELECT * FROM manga WHERE favorite = 1 ORDER BY title COLLATE NOCASE")
    fun favorites(): Flow<List<MangaEntity>>
}

@Dao
interface ChapterDao {
    @Query("SELECT * FROM chapter WHERE manga_id = :mangaId ORDER BY source_order")
    fun observe(mangaId: Long): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapter WHERE manga_id = :mangaId ORDER BY source_order")
    suspend fun list(mangaId: Long): List<ChapterEntity>

    @Query("SELECT * FROM chapter WHERE id = :id")
    suspend fun get(id: Long): ChapterEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(chapters: List<ChapterEntity>)

    @Update
    suspend fun update(chapters: List<ChapterEntity>)

    @Query("DELETE FROM chapter WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)

    @Query("UPDATE chapter SET last_page = :page, page_count = :count, read = read OR :read, last_read_at = :now WHERE id = :id")
    suspend fun saveProgress(id: Long, page: Int, count: Int, read: Boolean, now: Long)

    @Query("UPDATE chapter SET read = :read, last_page = CASE WHEN :read THEN last_page ELSE 0 END WHERE id IN (:ids)")
    suspend fun setRead(ids: List<Long>, read: Boolean)

    @Query("UPDATE chapter SET read_millis = read_millis + :ms, last_read_at = :now WHERE id = :id")
    suspend fun addReadTime(id: Long, ms: Long, now: Long)

    /**
     * Sostituisce l'elenco dei capitoli conservando lo stato di lettura. Un capitolo sparito dalla
     * sorgente ma con lo stesso numero di uno nuovo (ricaricato dal gruppo) passa lo stato al nuovo.
     */
    @Transaction
    suspend fun sync(mangaId: Long, fresh: List<ChapterEntity>) {
        val old = list(mangaId)
        val byUrl = old.associateBy { it.url }
        val freshUrls = fresh.mapTo(HashSet()) { it.url }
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
                    c.copy(read = moved.read, bookmark = moved.bookmark, lastPage = moved.lastPage, pageCount = moved.pageCount, lastReadAt = moved.lastReadAt, readMillis = moved.readMillis)
                } else {
                    c
                }
            }
        }
        if (gone.isNotEmpty()) delete(gone.map { it.id })
        if (updates.isNotEmpty()) update(updates)
        if (inserts.isNotEmpty()) insert(inserts)
    }
}

@Database(entities = [MangaEntity::class, ChapterEntity::class], version = 1, exportSchema = true)
abstract class SumikaDatabase : RoomDatabase() {
    abstract fun manga(): MangaDao
    abstract fun chapters(): ChapterDao

    companion object {
        fun build(context: Context): SumikaDatabase =
            Room.databaseBuilder(context, SumikaDatabase::class.java, "sumika.db").build()
    }
}
