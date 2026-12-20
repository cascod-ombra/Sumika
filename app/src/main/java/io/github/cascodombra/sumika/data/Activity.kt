package io.github.cascodombra.sumika.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/**
 * Time spent reading or watching, per item, day and hour. It is what Analytics is built
 * from: the series tables only keep running totals. One row per item and hour, so a long session
 * does not add thousands of rows.
 */
@Entity(
    tableName = "activity",
    primaryKeys = ["kind", "item_id", "day", "hour"],
    indices = [Index("day")],
)
data class ActivityEntity(
    /** [KIND_MANGA] or [KIND_ANIME]. */
    val kind: Int,
    /** Chapter or episode id. */
    @ColumnInfo(name = "item_id") val itemId: Long,
    /** Manga or anime id. */
    @ColumnInfo(name = "series_id") val seriesId: Long,
    /** Local day, as days since 1970-01-01. */
    val day: Int,
    /** Local hour, 0-23. */
    val hour: Int,
    val millis: Long,
    /** Last time this row was updated (epoch ms). */
    val at: Long,
) {
    companion object {
        const val KIND_MANGA = 0
        const val KIND_ANIME = 1
    }
}

/** A row joined with its series, for Analytics. */
data class ActivityRow(
    val kind: Int,
    @ColumnInfo(name = "item_id") val itemId: Long,
    @ColumnInfo(name = "series_id") val seriesId: Long,
    val day: Int,
    val hour: Int,
    val millis: Long,
    val title: String?,
    val genres: String?,
    @ColumnInfo(name = "thumbnail_url") val thumbnailUrl: String?,
    val source: Long?,
    @ColumnInfo(name = "custom_cover") val customCover: String? = null,
)

@Dao
interface ActivityDao {
    @Query("UPDATE activity SET millis = millis + :ms, at = :now WHERE kind = :kind AND item_id = :item AND day = :day AND hour = :hour")
    suspend fun add(kind: Int, item: Long, day: Int, hour: Int, ms: Long, now: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: ActivityEntity)

    @Query("SELECT * FROM activity")
    suspend fun allOnce(): List<ActivityEntity>

    /** SQLite on Android 8 has no upsert: update the hour's row, or create it. */
    @Transaction
    suspend fun record(kind: Int, item: Long, series: Long, day: Int, hour: Int, ms: Long, now: Long) {
        if (add(kind, item, day, hour, ms, now) == 0) insert(ActivityEntity(kind, item, series, day, hour, ms, now))
    }

    @Query(
        "SELECT a.kind, a.item_id, a.series_id, a.day, a.hour, a.millis, m.title, m.genres, m.thumbnail_url, m.custom_cover, m.source " +
            "FROM activity a LEFT JOIN manga m ON m.id = a.series_id " +
            "WHERE a.kind = 0 AND a.day BETWEEN :from AND :to",
    )
    suspend fun manga(from: Int, to: Int): List<ActivityRow>

    @Query(
        "SELECT a.kind, a.item_id, a.series_id, a.day, a.hour, a.millis, s.title, s.genres, s.thumbnail_url, s.custom_cover, s.source " +
            "FROM activity a LEFT JOIN anime s ON s.id = a.series_id " +
            "WHERE a.kind = 1 AND a.day BETWEEN :from AND :to",
    )
    suspend fun anime(from: Int, to: Int): List<ActivityRow>

    /** After a migration the time belongs to the new entry. */
    @Query("UPDATE OR REPLACE activity SET series_id = :to WHERE kind = :kind AND series_id = :from")
    suspend fun moveSeries(kind: Int, from: Long, to: Long)

    /** Years with any activity, newest first. */
    @Query("SELECT DISTINCT day FROM activity WHERE kind = :kind ORDER BY day DESC")
    suspend fun days(kind: Int): List<Int>
}
