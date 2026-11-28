package com.bernaferrari.bravedns.backup

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.PcapMode
import java.io.File

/** Retain recovery metadata, but require new authorization and capture consent after restore. */
internal object RestoreIdentityPolicy {
    fun preferences(values: Map<String, Any?>): Map<String, Any?> = values.filterKeys { key ->
        !key.contains("androidx.security", ignoreCase = true) &&
            !key.contains("keyset", ignoreCase = true) &&
            !key.contains("master_key", ignoreCase = true)
    } + mapOf(
        PersistentState.USE_RPN to 0,
        // WorkManager capture deadlines are not backed up. Imported logging must never
        // resume without the original stop deadline and renewed user activation.
        PersistentState.PCAP_MODE to PcapMode.NONE.id,
        PersistentState.PCAP_FILE_PATH to "",
        "pcap_capture_id" to "",
        "pcap_started_at" to 0L,
        PersistentState.BIOMETRIC_AUTH_TIME to 0L,
        PersistentState.APP_TRIGGER_PACKAGES to "",
    )

    fun prepareDatabase(database: File, wireguardDirectory: File, driver: SQLiteDriver? = null) {
        (driver ?: BundledSQLiteDriver()).open(database.path).use { db ->
            db.execute("BEGIN IMMEDIATE")
            try {
                // Play and website can reverify their retained purchase token. F-Droid
                // retains recovery metadata for a later channel switch, without access.
                db.execute("""UPDATE SubscriptionStatus SET deviceId = '', sessionToken = '',
                    developerPayload = '', status = 0""")
                db.execute("""UPDATE RpnProxy SET configPath = '', serverResPath = '',
                    tunId = '', isActive = 0""")
                db.execute("UPDATE ProxyApplicationMapping SET isActive = 0 WHERE proxyId LIKE '%rpn' OR proxyId = 'Auto' OR proxyId LIKE 'RPN-WIN%'")
                // Imported absolute paths belong to the source device/profile, never this install.
                db.prepare("UPDATE WgConfigFiles SET configPath = ? || '/wg' || id || '.conf'").use {
                    it.bindText(1, wireguardDirectory.absolutePath)
                    it.step()
                }
                db.execute("COMMIT")
            } catch (error: SQLiteException) {
                db.execute("ROLLBACK")
                throw error
            }
        }
    }


    /** Requires the archive to contain exactly one nonempty file for every mapped config. */
    internal fun validateWireguardArchive(database: File, directory: File, driver: SQLiteDriver? = null) {
        val expected = mutableSetOf<String>()
        (driver ?: BundledSQLiteDriver()).open(database.path).use { db ->
            db.prepare("SELECT id FROM WgConfigFiles").use { stmt ->
                while (stmt.step()) expected += "${stmt.getLong(0)}.conf"
            }
        }
        val actualFiles = directory.listFiles().orEmpty()
            .filter { it.name.endsWith(".conf") }
        val actual = actualFiles.map { it.name }.toSet()
        check(actual == expected) { "WireGuard archive files do not match database mappings" }
        check(actualFiles.all { it.isFile && it.length() > 0L }) { "WireGuard archive contains an empty config" }
    }

    private fun SQLiteConnection.execute(sql: String) { prepare(sql).use { it.step() } }
}
