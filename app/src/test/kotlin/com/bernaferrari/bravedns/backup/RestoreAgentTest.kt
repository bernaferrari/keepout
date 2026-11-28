/*
 * Copyright 2026 RethinkDNS and its authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 */
package com.bernaferrari.bravedns.backup

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.work.WorkerParameters
import com.bernaferrari.bravedns.backup.BackupHelper.Companion.CREATED_TIME
import com.bernaferrari.bravedns.backup.BackupHelper.Companion.METADATA_FILENAME
import com.bernaferrari.bravedns.backup.BackupHelper.Companion.PACKAGE_NAME
import com.bernaferrari.bravedns.backup.BackupHelper.Companion.SHARED_PREFS_BACKUP_FILE_NAME
import com.bernaferrari.bravedns.backup.BackupHelper.Companion.VERSION
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.database.AppDatabase
import com.bernaferrari.bravedns.database.LogDatabase
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.Constants.Companion.WIREGUARD_FOLDER_NAME
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.Continuation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.util.UUID
import java.io.IOException
import android.net.Uri

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.NATIVE)
class RestoreAgentTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var persistentState: PersistentState
    private lateinit var agent: RestoreAgent

    companion object {
        private val RESTORE_WORKER_ID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")
    }

    @Before
    fun setUp() {
        context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        persistentState = mockk(relaxed = true)
        every { persistentState.appVersion } returns 30
        every { persistentState.snapshotPreferences() } returns emptyMap()

        startKoin {
            modules(
                module {
                    single { persistentState }
                    single { mockk<AppDatabase>(relaxed = true) }
                    single { mockk<LogDatabase>(relaxed = true) }
                    single { mockk<AppConfig>(relaxed = true) }
                    single<Application> { context.applicationContext as Application }
                    single<Context> { context }
                }
            )
        }
        val workerParameters = mockk<WorkerParameters>(relaxed = true)
        every { workerParameters.id } returns RESTORE_WORKER_ID
        agent = RestoreAgent(context, workerParameters)
    }

    @After
    fun tearDown() {
        stopKoin()
        unmockkAll()
    }

    @Test
    fun `production preference reader accepts the current typed archive`() {
        val values = mapOf("boolean" to false, "integer" to -7, "long" to Long.MAX_VALUE, "string" to "value")
        val directory = prefsDir(values)
        org.junit.Assert.assertEquals(values, invoke("readPreferences", File::class.java, directory))
    }

    @Test
    fun `validateMetadata accepts a backup with a metadata file`() {
        val dir = prefsDir(mapOf(PersistentState.APP_VERSION to 1))
        File(dir, METADATA_FILENAME).writeText(metadata(version = 1))
        assertTrue(validateMetadata(dir))
    }

    @Test
    fun `validateMetadata rejects a backup without a metadata file`() {
        val dir = prefsDir(mapOf(PersistentState.APP_VERSION to 1))
        assertFalse(validateMetadata(dir))
    }

    @Test
    fun `restore rejects app database whose user_version is newer than SCHEMA_VERSION`() {
        val db = sqliteDb(AppDatabase.DATABASE_NAME, AppDatabase.SCHEMA_VERSION + 1)
        assertFalse(validateRestoredSchemaVersions(arrayOf(db)))
    }

    @Test
    fun `restore rejects log database whose user_version is newer than SCHEMA_VERSION`() {
        val db = sqliteDb(LogDatabase.LOGS_DATABASE_NAME, LogDatabase.SCHEMA_VERSION + 1)
        assertFalse(validateRestoredSchemaVersions(arrayOf(db)))
    }

    @Test
    fun `restore accepts app and log databases at current schema versions`() {
        val app = sqliteDb(AppDatabase.DATABASE_NAME, AppDatabase.SCHEMA_VERSION)
        val logs = sqliteDb(LogDatabase.LOGS_DATABASE_NAME, LogDatabase.SCHEMA_VERSION)
        assertTrue(validateRestoredSchemaVersions(arrayOf(app, logs)))
    }

    @Test
    fun `restore rejects older schemas because v0 has no migrations`() {
        val app = sqliteDb(AppDatabase.DATABASE_NAME, AppDatabase.SCHEMA_VERSION - 1)
        val logs = sqliteDb(LogDatabase.LOGS_DATABASE_NAME, LogDatabase.SCHEMA_VERSION - 1)
        assertFalse(validateRestoredSchemaVersions(arrayOf(app, logs)))
    }

    @Test
    fun `sqlite sidecars are ignored by the schema version gate`() {
        val app = sqliteDb(AppDatabase.DATABASE_NAME, AppDatabase.SCHEMA_VERSION)
        val wal = File(tmp.newFolder(), "${AppDatabase.DATABASE_NAME}-wal").apply { writeText("not-sqlite") }
        val shm = File(tmp.newFolder(), "${AppDatabase.DATABASE_NAME}-shm").apply { writeText("not-sqlite") }
        val journal = File(tmp.newFolder(), "${AppDatabase.DATABASE_NAME}-journal").apply { writeText("not-sqlite") }
        val logs = sqliteDb(LogDatabase.LOGS_DATABASE_NAME, LogDatabase.SCHEMA_VERSION)
        assertTrue(validateRestoredSchemaVersions(arrayOf(app, logs, wal, shm, journal)))
    }

    @Test
    fun `unreadable sqlite file is rejected`() {
        val bogus = File(tmp.newFolder(), AppDatabase.DATABASE_NAME).apply { writeText("not a database") }
        assertFalse(validateRestoredSchemaVersions(arrayOf(bogus)))
    }


    @Test
    fun `staged wireguard install agrees with prepared database config path`() {
        val filesDir = tmp.newFolder("files")
        val source = tmp.newFolder("archive")
        File(source, "7.conf").writeText("restored-7")
        val workspace = tmp.newFolder("workspace")
        stageWireguardRestore(filesDir, source, workspace).install()
        val database = restorableSqliteDb(AppDatabase.DATABASE_NAME, AppDatabase.SCHEMA_VERSION)
        SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
            db.execSQL("INSERT INTO WgConfigFiles VALUES (7, '/foreign/wg7.conf')")
        }

        RestoreIdentityPolicy.prepareDatabase(
            database,
            File(filesDir, WIREGUARD_FOLDER_NAME),
            AndroidSQLiteDriver(),
        )

        SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
            db.rawQuery("SELECT configPath FROM WgConfigFiles WHERE id = 7", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                val live = File(filesDir, WIREGUARD_FOLDER_NAME)
                org.junit.Assert.assertEquals(File(live, "wg7.conf").absolutePath, cursor.getString(0))
                assertTrue(File(cursor.getString(0)).isFile)
                org.junit.Assert.assertEquals("restored-7", File(cursor.getString(0)).readText())
            }
        }
    }

    @Test
    fun `restore deletes extracted directory when installation fails after restart marker`() = runTest {
        mockkObject(RestoreIdentityPolicy)
        every { RestoreIdentityPolicy.preferences(any()) } answers { firstArg() }
        every { RestoreIdentityPolicy.prepareDatabase(any(), any(), any()) } returns Unit
        every { RestoreIdentityPolicy.validateWireguardArchive(any(), any(), any()) } returns Unit
        coEvery { persistentState.restorePreferencesAndAwait(any()) } throws IOException("preference restore failed")
        val backup = restorableBackupZip()
        val restoreDirectory = File(context.filesDir, "restore-$RESTORE_WORKER_ID")

        val result = invokeStartRestore(Uri.fromFile(backup))

        assertFalse(result)
        assertFalse(restoreDirectory.exists())
    }

    private suspend fun invokeStartRestore(uri: Uri): Boolean = suspendCancellableCoroutine { continuation ->
        val method = RestoreAgent::class.java.getDeclaredMethod(
            "startRestore",
            Uri::class.java,
            Continuation::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(agent, uri, continuation)
        if (result != COROUTINE_SUSPENDED) continuation.resume(result as Boolean)
    }

    private fun restorableBackupZip(): File {
        val app = restorableSqliteDb(AppDatabase.DATABASE_NAME, AppDatabase.SCHEMA_VERSION)
        val logs = restorableSqliteDb(LogDatabase.LOGS_DATABASE_NAME, LogDatabase.SCHEMA_VERSION)
        installLiveDatabaseCopy(app, AppDatabase.DATABASE_NAME)
        installLiveDatabaseCopy(logs, LogDatabase.LOGS_DATABASE_NAME)
        val preferences = tmp.newFolder()
        PreferenceBackupCodec.write(
            File(preferences, SHARED_PREFS_BACKUP_FILE_NAME),
            mapOf(PersistentState.APP_VERSION to 30),
        )
        val backup = File(tmp.newFolder(), "restore.rbk")
        ZipOutputStream(backup.outputStream().buffered()).use { zip ->
            addZipEntry(zip, METADATA_FILENAME, metadata(version = 30).toByteArray())
            addZipEntry(zip, SHARED_PREFS_BACKUP_FILE_NAME, File(preferences, SHARED_PREFS_BACKUP_FILE_NAME).readBytes())
            addZipEntry(zip, AppDatabase.DATABASE_NAME, app.readBytes())
            addZipEntry(zip, LogDatabase.LOGS_DATABASE_NAME, logs.readBytes())
        }
        return backup
    }

    private fun installLiveDatabaseCopy(source: File, name: String) {
        val live = context.getDatabasePath(name)
        live.parentFile?.mkdirs()
        source.copyTo(live, overwrite = true)
    }

    private fun addZipEntry(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun restorableSqliteDb(name: String, userVersion: Int): File {
        val file = File(tmp.newFolder(), name)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.version = userVersion
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("INSERT INTO room_master_table VALUES (42, '0123456789abcdef0123456789abcdef')")
            db.execSQL("CREATE TABLE SubscriptionStatus (deviceId TEXT, sessionToken TEXT, developerPayload TEXT, status INTEGER)")
            db.execSQL("CREATE TABLE RpnProxy (configPath TEXT, serverResPath TEXT, tunId TEXT, isActive INTEGER)")
            db.execSQL("CREATE TABLE ProxyApplicationMapping (proxyId TEXT, isActive INTEGER)")
            db.execSQL("CREATE TABLE WgConfigFiles (id INTEGER, configPath TEXT)")
        }
        return file
    }

    private fun validateMetadata(dir: File): Boolean {
        return invoke("validateMetadata", String::class.java, dir.path) as Boolean
    }

    private fun validateRestoredSchemaVersions(files: Array<File>): Boolean {
        val method =
            RestoreAgent::class.java.getDeclaredMethod(
                "validateRestoredSchemaVersions",
                Array<File>::class.java,
            )
        method.isAccessible = true
        return method.invoke(agent, files) as Boolean
    }

    private fun invoke(name: String, paramType: Class<*>, arg: Any?): Any? {
        val method = RestoreAgent::class.java.getDeclaredMethod(name, paramType)
        method.isAccessible = true
        return method.invoke(agent, arg)
    }

    private fun prefsDir(prefs: Map<String, Any?>): File {
        val dir = tmp.newFolder()
        PreferenceBackupCodec.write(File(dir, SHARED_PREFS_BACKUP_FILE_NAME), prefs)
        return dir
    }

    private fun metadata(version: Int): String {
        return "$VERSION:$version|$PACKAGE_NAME:com.bernaferrari.bravedns|$CREATED_TIME:1700000000000"
    }

    private fun sqliteDb(name: String, userVersion: Int): File {
        val file = File(tmp.newFolder(), name)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.version = userVersion
            db.execSQL("CREATE TABLE IF NOT EXISTS t (id INTEGER PRIMARY KEY)")
        }
        return file
    }
}
