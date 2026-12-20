package io.github.cascodombra.sumika.tracking

import io.github.cascodombra.sumika.data.CREATE_TRACK
import java.sql.DriverManager
import org.junit.Assert.*
import org.junit.Test

class TrackMigrationTest {
    @Test fun upgradePreservesRowsAndSeparatesKindsServicesAndAccounts() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.createStatement().use { sql ->
                sql.execute("CREATE TABLE manga(id INTEGER PRIMARY KEY)")
                sql.execute("INSERT INTO manga VALUES(42)")
                sql.execute(CREATE_TRACK)
                fun insert(kind: String, service: String, owner: Int) = sql.execute(
                    "INSERT INTO track VALUES(42,'$kind','$service',$owner,1,'Example','CURRENT',3,8.5,12)"
                )
                insert("manga", "MAL", 1)
                insert("anime", "MAL", 1)
                insert("manga", "ANILIST", 1)
                insert("manga", "MAL", 2)
                assertTrue(runCatching { insert("manga", "MAL", 1) }.isFailure)
                sql.execute(CREATE_TRACK)
                sql.executeQuery("SELECT COUNT(*) FROM track JOIN manga ON localId=manga.id").use {
                    assertTrue(it.next())
                    assertEquals(4, it.getInt(1))
                }
            }
        }
    }
}
