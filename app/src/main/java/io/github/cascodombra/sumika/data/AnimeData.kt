package io.github.cascodombra.sumika.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * An anime seen at least once (opened from Explore or in the library). Mirrors [MangaEntity]:
 * total watch time and the last watch stay here even if an episode disappears from the source.
 */
@Entity(tableName = "anime", indices = [Index(value = ["source", "url"], unique = true), Index("favorite")])
data class AnimeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: Long,
    val url: String,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    /** Genres separated by "\n". */
    val genres: String? = null,
    val status: Int = 0,
    @ColumnInfo(name = "thumbnail_url") val thumbnailUrl: String? = null,
    @ColumnInfo(name = "background_url") val backgroundUrl: String? = null,
    val initialized: Boolean = false,
    val favorite: Boolean = false,
    @ColumnInfo(name = "date_added") val dateAdded: Long = 0,
    @ColumnInfo(name = "cover_color") val coverColor: Int? = null,
    @ColumnInfo(name = "cover_color_done") val coverColorDone: Boolean = false,
    @ColumnInfo(name = "last_refresh") val lastRefresh: Long = 0,
    @ColumnInfo(name = "watch_millis") val watchMillis: Long = 0,
    @ColumnInfo(name = "last_watched_at") val lastWatchedAt: Long = 0,
    @ColumnInfo(name = "anilist_id") val anilistId: Int? = null,
    @ColumnInfo(name = "mal_id") val malId: Int? = null,
    @ColumnInfo(name = "anilist_score") val anilistScore: Int? = null,
    @ColumnInfo(name = "mal_score") val malScore: Double? = null,
    @ColumnInfo(name = "scores_at") val scoresAt: Long = 0,
    val note: String? = null,
    @ColumnInfo(name = "custom_cover") val customCover: String? = null,
    /** New episodes found from this time on download by themselves; 0 = off. */
    @ColumnInfo(name = "auto_download", defaultValue = "0") val autoDownload: Long = 0,
    /** What the source says where the user changed the details by hand; see [EditedInfo]. */
    @ColumnInfo(name = "source_info") val sourceInfo: String? = null,
) {
    val genreList: List<String> get() = genres?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
}

@Entity(
    tableName = "episode",
    foreignKeys = [ForeignKey(entity = AnimeEntity::class, parentColumns = ["id"], childColumns = ["anime_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["anime_id", "url"], unique = true), Index("last_watched_at")],
)
data class EpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "anime_id") val animeId: Long,
    val url: String,
    val name: String,
    val number: Float = -1f,
    val scanlator: String? = null,
    val summary: String? = null,
    val filler: Boolean = false,
    @ColumnInfo(name = "date_upload") val dateUpload: Long = 0,
    /** Position in the source's list: 0 = the first one the source shows (usually the newest). */
    @ColumnInfo(name = "source_order") val sourceOrder: Int = 0,
    @ColumnInfo(name = "date_fetch") val dateFetch: Long = 0,
    val seen: Boolean = false,
    val bookmark: Boolean = false,
    /** Where playback stopped and the episode length, in milliseconds (0 = unknown). */
    @ColumnInfo(name = "position_ms") val positionMs: Long = 0,
    @ColumnInfo(name = "duration_ms") val durationMs: Long = 0,
    @ColumnInfo(name = "last_watched_at") val lastWatchedAt: Long = 0,
    @ColumnInfo(name = "watch_millis") val watchMillis: Long = 0,
    /** Already seen to by the automatic download: deleted or cancelled, it does not come back by itself. */
    @ColumnInfo(name = "auto_queued", defaultValue = "0") val autoQueued: Boolean = false,
)

data class AnimeLibraryRow(
    @Embedded val anime: AnimeEntity,
    val total: Int,
    val unseen: Int,
    val fresh: Int,
    @ColumnInfo(name = "latest_upload") val latestUpload: Long?,
)

data class AnimeHistoryRow(
    @Embedded val anime: AnimeEntity,
    @ColumnInfo(name = "episode_id") val episodeId: Long?,
    @ColumnInfo(name = "episode_name") val episodeName: String?,
    @ColumnInfo(name = "episode_position") val episodePosition: Long?,
    @ColumnInfo(name = "episode_duration") val episodeDuration: Long?,
    @ColumnInfo(name = "episode_seen") val episodeSeen: Boolean?,
)

data class EpisodeUpdateRow(
    @Embedded val episode: EpisodeEntity,
    @ColumnInfo(name = "anime_title") val animeTitle: String,
    @ColumnInfo(name = "anime_cover") val animeCover: String?,
    @ColumnInfo(name = "anime_source") val animeSource: Long,
    @ColumnInfo(name = "anime_custom_cover") val animeCustomCover: String? = null,
)

@Dao
interface AnimeDao {
    // A caught-up ongoing series is still eligible. Empty catalogues are not completions.
    @Query("""SELECT anilist_id AS anilistId, mal_id AS malId, title, genres,
        (status = 2 AND EXISTS(SELECT 1 FROM episode WHERE anime_id = anime.id)
         AND NOT EXISTS(SELECT 1 FROM episode WHERE anime_id = anime.id AND seen = 0)) AS finished,
        last_watched_at AS recent, 0 AS score FROM anime
        WHERE last_watched_at > 0 OR favorite = 1 OR status = 2 ORDER BY last_watched_at DESC""")
    fun interests(): Flow<List<Interest>>

    @Query("SELECT * FROM anime WHERE id = :id")
    fun observe(id: Long): Flow<AnimeEntity?>

    @Query("SELECT * FROM anime WHERE id = :id")
    suspend fun get(id: Long): AnimeEntity?

    @Query("SELECT * FROM anime WHERE source = :source AND url = :url")
    suspend fun find(source: Long, url: String): AnimeEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(anime: AnimeEntity): Long

    @Update
    suspend fun update(anime: AnimeEntity)

    @Query("UPDATE anime SET last_refresh = :now WHERE id = :id")
    suspend fun setLastRefresh(id: Long, now: Long)

    @Query("UPDATE anime SET favorite = :favorite, date_added = :now, auto_download = CASE WHEN :favorite THEN auto_download ELSE 0 END WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean, now: Long)

    @Query("UPDATE anime SET auto_download = :since WHERE id = :id")
    suspend fun setAutoDownload(id: Long, since: Long)

    @Query("SELECT * FROM anime WHERE favorite = 1 AND auto_download > 0 ORDER BY title COLLATE NOCASE")
    fun autoDownloads(): Flow<List<AnimeEntity>>

    @Query("SELECT * FROM anime WHERE favorite = 1 AND auto_download > 0")
    suspend fun autoDownloadsOnce(): List<AnimeEntity>

    @Query("UPDATE anime SET cover_color = :color, cover_color_done = 1 WHERE id = :id")
    suspend fun setCoverColor(id: Long, color: Int?)

    @Query("UPDATE anime SET note = :note WHERE id = :id")
    suspend fun setNote(id: Long, note: String?)

    @Query("UPDATE anime SET custom_cover = :path WHERE id = :id")
    suspend fun setCustomCover(id: Long, path: String?)

    @Query("UPDATE anime SET cover_color_done = 0 WHERE id = :id")
    suspend fun clearCoverColorDone(id: Long)

    @Query("SELECT source, url, custom_cover FROM anime WHERE custom_cover IS NOT NULL AND custom_cover != ''")
    fun customCovers(): Flow<List<CustomCoverRow>>

    @Query("UPDATE anime SET watch_millis = watch_millis + :ms, last_watched_at = :now WHERE id = :id")
    suspend fun addWatchTime(id: Long, ms: Long, now: Long)

    @Query(
        "UPDATE anime SET anilist_id = :anilistId, mal_id = :malId, anilist_score = :anilistScore, " +
            "mal_score = CASE WHEN mal_id = :malId THEN COALESCE(:malScore, mal_score) ELSE :malScore END, scores_at = :now WHERE id = :id",
    )
    suspend fun setScores(id: Long, anilistId: Int?, malId: Int?, anilistScore: Int?, malScore: Double?, now: Long)

    @Query("UPDATE anime SET anilist_id = :anilistId, mal_id = COALESCE(mal_id, :malId) WHERE id = :id AND anilist_id IS NULL")
    suspend fun setAniListId(id: Long, anilistId: Int, malId: Int?)

    @Query("SELECT * FROM anime WHERE favorite = 1")
    suspend fun favoritesOnce(): List<AnimeEntity>

    @Query("SELECT * FROM anime WHERE favorite = 1 OR last_watched_at > 0 OR watch_millis > 0 OR source_info IS NOT NULL")
    suspend fun keptOnce(): List<AnimeEntity>

    @Query(
        """SELECT anime.*,
            (SELECT COUNT(*) FROM episode e WHERE e.anime_id = anime.id) AS total,
            (SELECT COUNT(*) FROM episode e WHERE e.anime_id = anime.id AND e.seen = 0) AS unseen,
            (SELECT COUNT(*) FROM episode e WHERE e.anime_id = anime.id AND e.seen = 0 AND e.date_fetch > anime.date_added) AS fresh,
            (SELECT MAX(e.date_upload) FROM episode e WHERE e.anime_id = anime.id) AS latest_upload
        FROM anime WHERE favorite = 1""",
    )
    fun library(): Flow<List<AnimeLibraryRow>>

    /** The same rows as if nothing had ever been watched, for an incognito session. */
    @Query(
        """SELECT anime.*,
            (SELECT COUNT(*) FROM episode e WHERE e.anime_id = anime.id) AS total,
            (SELECT COUNT(*) FROM episode e WHERE e.anime_id = anime.id) AS unseen,
            (SELECT COUNT(*) FROM episode e WHERE e.anime_id = anime.id AND e.date_fetch > anime.date_added) AS fresh,
            (SELECT MAX(e.date_upload) FROM episode e WHERE e.anime_id = anime.id) AS latest_upload
        FROM anime WHERE favorite = 1""",
    )
    fun libraryUnseen(): Flow<List<AnimeLibraryRow>>

    @Query("SELECT * FROM anime WHERE id IN (:ids)")
    fun byIds(ids: List<Long>): Flow<List<AnimeEntity>>

    /** Colours chosen by an older version are worked out again when the series is next shown. */
    @Query("UPDATE anime SET cover_color = NULL, cover_color_done = 0")
    suspend fun forgetCoverColors()

    @Query(
        """SELECT anime.*, e.id AS episode_id, e.name AS episode_name, e.position_ms AS episode_position,
            e.duration_ms AS episode_duration, e.seen AS episode_seen
        FROM anime LEFT JOIN episode e ON e.id = (
            SELECT id FROM episode WHERE anime_id = anime.id AND last_watched_at > 0 ORDER BY last_watched_at DESC LIMIT 1)
        WHERE anime.last_watched_at > 0 ORDER BY anime.last_watched_at DESC LIMIT :limit""",
    )
    fun history(limit: Int): Flow<List<AnimeHistoryRow>>

    @Query("UPDATE anime SET last_watched_at = 0, watch_millis = 0 WHERE id = :id")
    suspend fun clearHistory(id: Long)
}

@Dao
interface EpisodeDao {
    @Query("SELECT * FROM episode WHERE anime_id = :animeId ORDER BY source_order")
    fun observe(animeId: Long): Flow<List<EpisodeEntity>>

    @Query("SELECT * FROM episode WHERE anime_id = :animeId ORDER BY source_order")
    suspend fun list(animeId: Long): List<EpisodeEntity>

    @Query("SELECT * FROM episode WHERE id = :id")
    suspend fun get(id: Long): EpisodeEntity?

    @Query("SELECT * FROM episode WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<EpisodeEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(episodes: List<EpisodeEntity>)

    @Update
    suspend fun update(episodes: List<EpisodeEntity>)

    @Query("DELETE FROM episode WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)

    @Query(
        "UPDATE episode SET position_ms = :position, duration_ms = :duration, seen = seen OR :seen, " +
            "last_watched_at = :now WHERE id = :id",
    )
    suspend fun saveProgress(id: Long, position: Long, duration: Long, seen: Boolean, now: Long)

    @Query("UPDATE episode SET auto_queued = 1 WHERE id IN (:ids)")
    suspend fun setAutoQueued(ids: List<Long>)

    @Query("UPDATE episode SET seen = :seen, position_ms = CASE WHEN :seen THEN position_ms ELSE 0 END WHERE id IN (:ids)")
    suspend fun setSeen(ids: List<Long>, seen: Boolean)

    @Query("UPDATE episode SET watch_millis = watch_millis + :ms, last_watched_at = :now WHERE id = :id")
    suspend fun addWatchTime(id: Long, ms: Long, now: Long)

    @Query("UPDATE episode SET last_watched_at = 0, watch_millis = 0 WHERE anime_id = :animeId")
    suspend fun clearHistory(animeId: Long)

    @Query("UPDATE episode SET last_watched_at = 0, watch_millis = 0, seen = 0, position_ms = 0 WHERE anime_id = :animeId")
    suspend fun clearHistoryAndUnseen(animeId: Long)

    @Query(
        """SELECT e.*, a.title AS anime_title, a.thumbnail_url AS anime_cover, a.custom_cover AS anime_custom_cover, a.source AS anime_source
        FROM episode e JOIN anime a ON a.id = e.anime_id
        WHERE a.favorite = 1 AND e.date_fetch > 0 AND e.date_fetch > a.date_added
        ORDER BY e.date_fetch DESC, e.date_upload DESC LIMIT :limit""",
    )
    fun updates(limit: Int): Flow<List<EpisodeUpdateRow>>

    @Query(
        """SELECT e.*, a.title AS anime_title, a.thumbnail_url AS anime_cover, a.custom_cover AS anime_custom_cover, a.source AS anime_source
        FROM episode e JOIN anime a ON a.id = e.anime_id
        WHERE a.favorite = 1 AND e.date_fetch >= :since AND e.date_fetch > a.date_added
        ORDER BY e.date_upload DESC""",
    )
    suspend fun foundSince(since: Long): List<EpisodeUpdateRow>

    /** When something last came out for each library series, to check quiet ones less often. */
    @Query(
        """SELECT e.anime_id AS id,
            MAX(CASE WHEN e.date_upload > 0 AND e.date_upload <= :now THEN e.date_upload ELSE 0 END) AS released,
            MAX(CASE WHEN e.date_fetch > s.date_added THEN e.date_fetch ELSE 0 END) AS found,
            MAX(e.date_fetch) AS fetched
        FROM episode e JOIN anime s ON s.id = e.anime_id WHERE s.favorite = 1 GROUP BY e.anime_id""",
    )
    suspend fun newestReleases(now: Long): List<NewestRelease>

    /** Replaces the episode list keeping watch state (same rules as chapters). */
    @Transaction
    /** [seenUpTo]: what the user's account says was watched already, elsewhere; an episode that arrives now and is among those is not news. */
    suspend fun sync(animeId: Long, fresh: List<EpisodeEntity>, seenUpTo: Int = 0) {
        val old = list(animeId)
        if (fresh.isEmpty() && old.isNotEmpty()) throw EmptySourceList()
        val byUrl = old.associateBy { it.url }
        val freshUrls = fresh.mapTo(HashSet()) { it.url }
        // Only real releases are news: see isNewRelease.
        val known = fresh.count { it.url in byUrl }
        val maxKnown = old.maxOfOrNull { it.number } ?: -1f
        val gone = old.filter { it.url !in freshUrls }
        val goneByNumber = gone.filter { it.number >= 0 }.associateBy { it.number }
        val updates = ArrayList<EpisodeEntity>()
        val inserts = ArrayList<EpisodeEntity>()
        for (e in fresh) {
            val prev = byUrl[e.url]
            if (prev != null) {
                updates += prev.copy(
                    name = e.name, number = e.number, scanlator = e.scanlator, summary = e.summary,
                    filler = e.filler, dateUpload = e.dateUpload, sourceOrder = e.sourceOrder,
                )
            } else {
                val moved = goneByNumber[e.number]?.takeIf { e.number >= 0 }
                inserts += if (moved != null) {
                    e.copy(
                        dateFetch = moved.dateFetch, seen = moved.seen, bookmark = moved.bookmark, positionMs = moved.positionMs,
                        durationMs = moved.durationMs, lastWatchedAt = moved.lastWatchedAt, watchMillis = moved.watchMillis,
                        autoQueued = moved.autoQueued,
                    )
                } else if (seenUpTo > 0 && e.number >= 0 && e.number <= seenUpTo) {
                    e.copy(seen = true, dateFetch = 0)
                } else {
                    if (isNewRelease(known, e.number, maxKnown)) e else e.copy(dateFetch = 0)
                }
            }
        }
        // In chunks: Android 8-11 allow at most 999 values in one query.
        gone.map { it.id }.chunked(500).forEach { delete(it) }
        if (updates.isNotEmpty()) update(updates)
        if (inserts.isNotEmpty()) insert(inserts)
    }
}
