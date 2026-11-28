package com.bernaferrari.bravedns.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The exported v1 schemas must be complete SQL that SQLite can execute exactly as exported. */
class RoomSchemaIntegrityTest {
    @Test
    fun appDatabaseSchemaIsCompleteExecutableSql() = assertExecutableSchema(APP_SCHEMA)

    @Test
    fun logDatabaseSchemaIsCompleteExecutableSql() = assertExecutableSchema(LOG_SCHEMA)

    private fun assertExecutableSchema(path: String) {
        val file = File(path)
        assertTrue(file.exists(), "Missing exported schema: $path")

        val root = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals(1, root.getValue("formatVersion").jsonPrimitive.content.toInt())
        val schema = root.getValue("database").jsonObject
        assertEquals(1, schema.getValue("version").jsonPrimitive.content.toInt())
        val identityHash = schema.getValue("identityHash").jsonPrimitive.content
        assertTrue(identityHash.matches(Regex("[0-9a-f]{32}")), "Invalid identity hash: $identityHash")
        val entities = schema.getValue("entities").jsonArray.map { it.jsonObject }
        assertTrue(entities.isNotEmpty())

        BundledSQLiteDriver().open(":memory:").use { db ->
            for (entity in entities) {
                val table = entity.getValue("tableName").jsonPrimitive.content
                db.execute(entity.getValue("createSql").jsonPrimitive.content.replace(TABLE_TOKEN, table))
                for (index in entity["indices"]?.jsonArray.orEmpty()) {
                    db.execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace(TABLE_TOKEN, table))
                }
            }
            for (query in schema.getValue("setupQueries").jsonArray) {
                db.execute(query.jsonPrimitive.content)
            }
        }
    }

    private fun SQLiteConnection.execute(sql: String) {
        prepare(sql).use { it.step() }
    }

    private companion object {
        const val APP_SCHEMA = "schemas/com.bernaferrari.bravedns.database.AppDatabase/1.json"
        const val LOG_SCHEMA = "schemas/com.bernaferrari.bravedns.database.LogDatabase/1.json"
        const val TABLE_TOKEN = "\${TABLE_NAME}"
    }
}
