package com.bernaferrari.bravedns.backup

import android.app.Application
import android.content.Context
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.database.AppDatabase
import com.bernaferrari.bravedns.database.SubscriptionStatus
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.PcapMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.NATIVE)
class RestoreIdentityPolicyTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun `restore preserves settings but not device keys or enabled proxy state`() {
        val values = RestoreIdentityPolicy.preferences(mapOf(
            "ordinary" to true, "ANDROIDX.SECURITY.keyset" to "old", "master_key" to "old",
            PersistentState.USE_RPN to 1
        ))
        assertTrue(values["ordinary"] == true)
        assertFalse(values.containsKey("ANDROIDX.SECURITY.keyset"))
        assertFalse(values.containsKey("master_key"))
        assertEquals(0, values[PersistentState.USE_RPN])
    }

    @Test fun `active LOGCAT backup requires explicit capture reactivation`() {
        assertRestoredCaptureIsDisabled(PcapMode.LOGCAT, PcapMode.ENABLE_PCAP_LOGCAT)
    }

    @Test fun `active FILE backup requires explicit capture reactivation`() {
        assertRestoredCaptureIsDisabled(PcapMode.EXTERNAL_FILE, "/private/old-capture.pcap")
    }

    private fun assertRestoredCaptureIsDisabled(mode: PcapMode, path: String) {
        val backup = mapOf(
            PersistentState.PCAP_MODE to mode.id,
            PersistentState.PCAP_FILE_PATH to path,
            "pcap_capture_id" to "old-capture",
            "pcap_started_at" to 1000L,
            "pcap_notice_dismissed" to true,
            "ordinary" to "preserved",
        )
        val restored = RestoreIdentityPolicy.preferences(backup)
        assertEquals(PcapMode.NONE.id, restored[PersistentState.PCAP_MODE])
        assertEquals("", restored[PersistentState.PCAP_FILE_PATH])
        assertEquals("", restored["pcap_capture_id"])
        assertEquals(0L, restored["pcap_started_at"])
        assertEquals(true, restored["pcap_notice_dismissed"])
        assertEquals("preserved", restored["ordinary"])
        assertEquals(mode.id, backup[PersistentState.PCAP_MODE])
    }

    @Test fun `actual Room purchase retains recovery token without imported authorization`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
        fun openDb() = androidx.room3.Room.databaseBuilder(context, AppDatabase.DATABASE_NAME) {
            com.bernaferrari.bravedns.database.AppDatabaseConstructor.initialize()
        }.setDriver(AndroidSQLiteDriver()).build()
        val db = openDb()
        val purchase = SubscriptionStatus().apply {
            purchaseToken = "recoverable-token"; accountId = "account"; productId = "onetime.tier"
            developerPayload = "old-authorization"; sessionToken = "old-session"; deviceId = "old-device"
            status = 1; billingExpiry = Long.MAX_VALUE
        }
        db.subscriptionStatusDao().insert(purchase)
        val proxy = com.bernaferrari.bravedns.database.RpnProxy(
            4, "WIN", "old-state", "old-entitlement", true, false, 1, 1, "", "old-tunnel", 0, 1
        )
        db.rpnProxyDao().insert(proxy)
        listOf("wgyrpn", "Auto", "RPN-WIN4", "WG1", "S51").forEachIndexed { index, id ->
            db.wgApplicationMappingDao().insert(com.bernaferrari.bravedns.database.ProxyApplicationMapping(
                index, "app.$index", "App $index", id, true, id
            ))
        }
        db.wgConfigFilesDAO().insert(com.bernaferrari.bravedns.database.WgConfigFiles(
            id = 7, name = "Work", configPath = "/data/user/10/other.app/files/wireguard/wg7.conf", serverResponse = "",
            isActive = true, isCatchAll = false, oneWireGuard = false, useOnlyOnMetered = false,
        ))
        db.close()
        val file = context.getDatabasePath(AppDatabase.DATABASE_NAME)
        RestoreIdentityPolicy.prepareDatabase(file, File(ApplicationProvider.getApplicationContext<Context>().filesDir, "wireguard"), AndroidSQLiteDriver())
        val restored = openDb()
        try {
            val row = requireNotNull(restored.subscriptionStatusDao().getSubscriptionByToken("recoverable-token"))
            assertEquals("account", row.accountId)
            assertEquals("onetime.tier", row.productId)
            assertEquals(0, row.status)
            assertEquals("", row.deviceId)
            assertEquals("", row.sessionToken)
            assertEquals("", row.developerPayload)
            val wireguard = requireNotNull(restored.wgConfigFilesDAO().isConfigAdded(7))
            assertEquals(File(context.filesDir, "wireguard/wg7.conf").absolutePath, wireguard.configPath)
            assertEquals("Work", wireguard.name)
            assertTrue(wireguard.isActive)
            val importedProxy = requireNotNull(restored.rpnProxyDao().getProxyById(4))
            assertFalse(importedProxy.isActive)
            assertEquals("", importedProxy.configPath)
            assertEquals("", importedProxy.serverResPath)
            assertEquals("", importedProxy.tunId)
            val mappings = restored.wgApplicationMappingDao().getWgAppMapping().associateBy { it.proxyId }
            listOf("wgyrpn", "Auto", "RPN-WIN4").forEach { assertFalse(requireNotNull(mappings[it]).isActive) }
            listOf("WG1", "S51").forEach { assertTrue(requireNotNull(mappings[it]).isActive) }
        } finally { restored.close(); context.deleteDatabase(AppDatabase.DATABASE_NAME) }
    }

    @Test fun `cleanup failure rolls back earlier changes in staged database`() {
        val file = File(directory.root, "incomplete.db")
        AndroidSQLiteDriver().open(file.path).use { db ->
            db.prepare("CREATE TABLE SubscriptionStatus(deviceId TEXT, sessionToken TEXT, developerPayload TEXT, status INTEGER)").use { it.step() }
            db.prepare("INSERT INTO SubscriptionStatus VALUES('old','old','old',1)").use { it.step() }
        }
        assertThrows(Exception::class.java) { RestoreIdentityPolicy.prepareDatabase(file, File(ApplicationProvider.getApplicationContext<Context>().filesDir, "wireguard"), AndroidSQLiteDriver()) }
        AndroidSQLiteDriver().open(file.path).use { db ->
            db.prepare("SELECT status, deviceId FROM SubscriptionStatus").use {
                assertTrue(it.step()); assertEquals(1L, it.getLong(0)); assertEquals("old", it.getText(1))
            }
        }
    }
    @Test fun `biometric session and app lock trigger packages are not portable`() {
        val restored = RestoreIdentityPolicy.preferences(mapOf(
            PersistentState.BIOMETRIC_AUTH to true,
            PersistentState.BIOMETRIC_AUTH_TIME to 123456L,
            PersistentState.APP_TRIGGER_PACKAGES to "com.example.one,com.example.two",
        ))

        assertEquals(true, restored[PersistentState.BIOMETRIC_AUTH])
        assertEquals(0L, restored[PersistentState.BIOMETRIC_AUTH_TIME])
        assertEquals("", restored[PersistentState.APP_TRIGGER_PACKAGES])
    }

    @Test fun `wireguard archive validation accepts exact nonempty configs`() {
        val database = wireguardDatabaseWithIds(1, 7)
        val configs = directory.newFolder("wg-valid")
        File(configs, "1.conf").writeText("[Interface]")
        File(configs, "7.conf").writeText("[Interface]")

        RestoreIdentityPolicy.validateWireguardArchive(database, configs, AndroidSQLiteDriver())
    }

    @Test fun `wireguard archive validation rejects missing config`() {
        val database = wireguardDatabaseWithIds(1, 7)
        val configs = directory.newFolder("wg-missing")
        File(configs, "1.conf").writeText("[Interface]")

        assertThrows(IllegalStateException::class.java) {
            RestoreIdentityPolicy.validateWireguardArchive(database, configs, AndroidSQLiteDriver())
        }
    }

    @Test fun `wireguard archive validation rejects orphan config`() {
        val database = wireguardDatabaseWithIds(1)
        val configs = directory.newFolder("wg-orphan")
        File(configs, "1.conf").writeText("[Interface]")
        File(configs, "9.conf").writeText("[Interface]")

        assertThrows(IllegalStateException::class.java) {
            RestoreIdentityPolicy.validateWireguardArchive(database, configs, AndroidSQLiteDriver())
        }
    }

    @Test fun `wireguard archive validation rejects empty config`() {
        val database = wireguardDatabaseWithIds(1)
        val configs = directory.newFolder("wg-empty")
        File(configs, "1.conf").writeText("")

        assertThrows(IllegalStateException::class.java) {
            RestoreIdentityPolicy.validateWireguardArchive(database, configs, AndroidSQLiteDriver())
        }
    }

    private fun wireguardDatabaseWithIds(vararg ids: Long): File {
        val database = File(directory.root, "wg-${ids.joinToString("-")}.db")
        AndroidSQLiteDriver().open(database.path).use { db ->
            db.prepare("CREATE TABLE WgConfigFiles(id INTEGER PRIMARY KEY NOT NULL)").use { it.step() }
            ids.forEach { id ->
                db.prepare("INSERT INTO WgConfigFiles(id) VALUES($id)").use { it.step() }
            }
        }
        return database
    }

}
