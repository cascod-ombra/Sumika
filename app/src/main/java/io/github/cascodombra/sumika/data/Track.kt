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
