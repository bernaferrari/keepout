package com.bernaferrari.bravedns.database

import android.app.Application
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The live Room v1 databases must carry the identity hashes exported in the shared schemas. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class RoomSchemaIdentityMatchTest {
    @Test
    fun appDatabaseIdentityHashMatchesTheExportedSchema() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>()) {
            AppDatabaseConstructor.initialize()
        }.setDriver(AndroidSQLiteDriver()).build()
        try {
            db.appInfoDAO().getAppCount()
            assertEquals(exportedIdentityHash(APP_SCHEMA), db.identityHash())
        } finally {
            db.close()
        }
    }

    @Test
    fun logDatabaseIdentityHashMatchesTheExportedSchema() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>()) {
            LogDatabaseConstructor.initialize()
        }.setDriver(AndroidSQLiteDriver()).build()
        try {
            db.eventDao().getCount()
            assertEquals(exportedIdentityHash(LOG_SCHEMA), db.identityHash())
        } finally {
            db.close()
        }
    }

    private suspend fun RoomDatabase.identityHash(): String = useConnection(false) { connection ->
        connection.usePrepared("SELECT identity_hash FROM room_master_table WHERE id = 42") { statement ->
            assertTrue(statement.step())
            statement.getText(0)
        }
    }

    private fun exportedIdentityHash(path: String): String {
        val file = File(path)
        assertTrue("Missing exported schema: $path", file.exists())
        return Json.parseToJsonElement(file.readText()).jsonObject
            .getValue("database").jsonObject
            .getValue("identityHash").jsonPrimitive.content
    }

    private companion object {
        const val APP_SCHEMA = "../shared/schemas/com.bernaferrari.bravedns.database.AppDatabase/1.json"
        const val LOG_SCHEMA = "../shared/schemas/com.bernaferrari.bravedns.database.LogDatabase/1.json"
    }
}
