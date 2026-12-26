package io.github.cascodombra.sumika.data

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** The database of an older version, migrated, must be the one Room expects: otherwise the app does not open. */
class SchemaMigrationTest {
    private fun create(db: Connection, version: Int): List<String> {
        val file = File("schemas").walk().first { it.name == "$version.json" }
        val entities = Json.parseToJsonElement(file.readText()).jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray
        return entities.map { e ->
            val table = e.jsonObject.getValue("tableName").jsonPrimitive.content
            db.createStatement().use { it.execute(e.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            table
        }
    }

    private fun columns(db: Connection, table: String): Set<List<String?>> = buildSet {
        db.createStatement().use { s ->
            s.executeQuery("PRAGMA table_info(`$table`)").use { while (it.next()) add(listOf("name", "type", "notnull", "dflt_value", "pk").map(it::getString)) }
        }
    }

    @Test fun `version 8 becomes version 9 and keeps its rows`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { old ->
            DriverManager.getConnection("jdbc:sqlite::memory:").use { new ->
                create(old, 8)
                old.createStatement().use { it.execute("INSERT INTO track VALUES(42,'manga','MAL',1,7,'Example','reading',3,8.5,12)") }
                MIGRATION_8_9_SQL.forEach { sql -> old.createStatement().use { it.execute(sql) } }
                for (table in create(new, 9)) assertEquals(table, columns(new, table), columns(old, table))
                old.createStatement().use { s ->
                    s.executeQuery("SELECT progress, pulled FROM track").use { it.next(); assertEquals(3, it.getInt(1)); assertEquals(-1, it.getInt(2)) }
                }
            }
        }
    }

    @Test fun `version 9 becomes version 10 and keeps its rows`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { old ->
            DriverManager.getConnection("jdbc:sqlite::memory:").use { new ->
                create(old, 9)
                old.createStatement().use { it.execute("INSERT INTO category(name, sort, hidden) VALUES('Kept', 1, 0)") }
                MIGRATION_9_10_SQL.forEach { sql -> old.createStatement().use { it.execute(sql) } }
                for (table in create(new, 10)) assertEquals(table, columns(new, table), columns(old, table))
                old.createStatement().use { s -> s.executeQuery("SELECT name FROM category").use { it.next(); assertEquals("Kept", it.getString(1)) } }
            }
        }
    }
}
