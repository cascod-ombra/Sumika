package io.github.cascodombra.sumika.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.cascodombra.sumika.tracking.Service
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "track", primaryKeys = ["localId", "kind", "service", "owner"])
data class Track(
    val localId: Long,
    val kind: String,
    val service: Service,
    val owner: Long,
    val remoteId: Int,
    val title: String,
    val status: String,
    val progress: Int,
    val score: Double,
    val total: Int,
)

@Dao
interface TrackDao {
    @Query("SELECT * FROM track WHERE localId = :id AND kind = :kind")
    fun observe(id: Long, kind: String): Flow<List<Track>>

    @Query("SELECT DISTINCT manga_id FROM chapter WHERE id IN (:ids) AND read = 0 AND EXISTS (SELECT 1 FROM track WHERE kind='manga' AND localId=manga_id)")
    suspend fun newChapters(ids: List<Long>): List<Long>

    @Query("SELECT DISTINCT anime_id FROM episode WHERE id IN (:ids) AND seen = 0 AND EXISTS (SELECT 1 FROM track WHERE kind='anime' AND localId=anime_id)")
    suspend fun newEpisodes(ids: List<Long>): List<Long>

    @Query("SELECT MAX(number) FROM chapter WHERE manga_id=:id AND read=1")
    suspend fun lastChapter(id: Long): Float?

    @Query("SELECT MAX(number) FROM episode WHERE anime_id=:id AND seen=1")
    suspend fun lastEpisode(id: Long): Float?

    @Query("UPDATE track SET progress=:progress, status=:status, total=:total WHERE localId=:id AND kind=:kind AND service=:service AND owner=:owner AND remoteId=:remote AND progress<=:progress")
    suspend fun synced(id: Long, kind: String, service: Service, owner: Long, remote: Int, progress: Int, status: String, total: Int)

    @Upsert
    suspend fun link(track: Track)

    @androidx.room.Delete
    suspend fun unlink(track: Track)
}

internal const val CREATE_TRACK = """CREATE TABLE IF NOT EXISTS track (
    localId INTEGER NOT NULL, kind TEXT NOT NULL, service TEXT NOT NULL, owner INTEGER NOT NULL,
    remoteId INTEGER NOT NULL, title TEXT NOT NULL, status TEXT NOT NULL, progress INTEGER NOT NULL,
    score REAL NOT NULL, total INTEGER NOT NULL, PRIMARY KEY(localId, kind, service, owner))"""

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) = db.execSQL(CREATE_TRACK)
}
