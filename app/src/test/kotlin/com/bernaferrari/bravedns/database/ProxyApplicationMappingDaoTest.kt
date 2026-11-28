package com.bernaferrari.bravedns.database

import android.app.Application
import android.content.Context
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.NATIVE)
class ProxyApplicationMappingDaoTest {
    @Test fun `removeAllWgProxies clears numeric wireguard ids only`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
        val db = androidx.room3.Room.databaseBuilder(context, AppDatabase.DATABASE_NAME) {
            AppDatabaseConstructor.initialize()
        }.setDriver(AndroidSQLiteDriver()).build()
        try {
            val dao = db.wgApplicationMappingDao()
            listOf("wg1", "wg42", "wgabc", "wg1x", "wgyrpn", "RPN-WIN4", "WG9", "").forEachIndexed { index, proxyId ->
                dao.insert(ProxyApplicationMapping(1000 + index, "app.$index", "App $index", proxyId, true, proxyId))
            }

            dao.removeAllWgProxies()

            val rows = dao.getWgAppMapping().associateBy { it.packageName }
            assertEquals("", rows.getValue("app.0").proxyId)
            assertEquals("", rows.getValue("app.1").proxyId)
            assertEquals("wgabc", rows.getValue("app.2").proxyId)
            assertEquals("wg1x", rows.getValue("app.3").proxyId)
            assertEquals("wgyrpn", rows.getValue("app.4").proxyId)
            assertEquals("RPN-WIN4", rows.getValue("app.5").proxyId)
            assertEquals("WG9", rows.getValue("app.6").proxyId)
            assertEquals("", rows.getValue("app.7").proxyId)
        } finally {
            db.close()
            context.deleteDatabase(AppDatabase.DATABASE_NAME)
        }
    }

    @Test fun `dedupe scoped to uid and package preserves separate profiles`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
        val db = androidx.room3.Room.databaseBuilder(context, AppDatabase.DATABASE_NAME) {
            AppDatabaseConstructor.initialize()
        }.setDriver(AndroidSQLiteDriver()).build()
        try {
            val dao = db.wgApplicationMappingDao()
            dao.insert(ProxyApplicationMapping(1000, "app.same", "A", "", true, ""))
            dao.insert(ProxyApplicationMapping(1000, "app.same", "A", "wg1", true, "wg1"))
            dao.insert(ProxyApplicationMapping(1001, "app.same", "A", "wg2", true, "wg2"))

            dao.dedupeByUidAndPackage(1000, "app.same")

            val rows = dao.getWgAppMapping()
            assertTrue(rows.any { it.uid == 1000 && it.packageName == "app.same" })
            assertTrue(rows.any { it.uid == 1001 && it.packageName == "app.same" && it.proxyId == "wg2" })
            assertEquals(2, rows.count { it.packageName == "app.same" })
        } finally {
            db.close()
            context.deleteDatabase(AppDatabase.DATABASE_NAME)
        }
    }

    @Test fun `bulk proxy update collapses composite key duplicates and retains other package`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
        val db = androidx.room3.Room.databaseBuilder(context, AppDatabase.DATABASE_NAME) {
            AppDatabaseConstructor.initialize()
        }.setDriver(AndroidSQLiteDriver()).build()
        try {
            val dao = db.wgApplicationMappingDao()
            dao.insert(ProxyApplicationMapping(1000, "app.same", "A", "", true, ""))
            dao.insert(ProxyApplicationMapping(1000, "app.same", "A", "wg1", true, "wg1"))
            dao.insert(ProxyApplicationMapping(1000, "app.other", "B", "wg2", true, "wg2"))

            dao.updateProxyForAllApps("wg9", "wg9")

            val rows = dao.getWgAppMapping()
            assertEquals(1, rows.count { it.uid == 1000 && it.packageName == "app.same" })
            assertEquals("wg9", rows.single { it.packageName == "app.same" }.proxyId)
            assertEquals(1, rows.count { it.uid == 1000 && it.packageName == "app.other" })
            assertEquals("wg9", rows.single { it.packageName == "app.other" }.proxyId)
        } finally {
            db.close()
            context.deleteDatabase(AppDatabase.DATABASE_NAME)
        }
    }

    @Test fun `moving only old uid for same package preserves independent profile id`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
        val db = androidx.room3.Room.databaseBuilder(context, AppDatabase.DATABASE_NAME) {
            AppDatabaseConstructor.initialize()
        }.setDriver(AndroidSQLiteDriver()).build()
        try {
            val dao = db.wgApplicationMappingDao()
            dao.insert(ProxyApplicationMapping(1000, "app.same", "A", "wg1", true, "wg1"))
            dao.insert(ProxyApplicationMapping(1001, "app.same", "A", "wg2", true, "wg2"))

            dao.updateUidForApp(1000, 1001, "app.same")

            val rows = dao.getWgAppMapping().filter { it.packageName == "app.same" }
            assertEquals(setOf("wg1", "wg2"), rows.map { it.proxyId }.toSet())
            assertTrue(rows.all { it.uid == 1001 })
        } finally {
            db.close()
            context.deleteDatabase(AppDatabase.DATABASE_NAME)
        }
    }

    @Test fun `remove specific proxy only affects matching proxy id`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
        val db = androidx.room3.Room.databaseBuilder(context, AppDatabase.DATABASE_NAME) {
            AppDatabaseConstructor.initialize()
        }.setDriver(AndroidSQLiteDriver()).build()
        try {
            val dao = db.wgApplicationMappingDao()
            dao.insert(ProxyApplicationMapping(1000, "app.target", "A", "wg1", true, "wg1"))
            dao.insert(ProxyApplicationMapping(1000, "app.other", "B", "wg2", true, "wg2"))
            dao.insert(ProxyApplicationMapping(1001, "app.other", "B", "wg1", true, "wg1"))

            dao.removeAllAppsForProxy("wg1")

            val rows = dao.getWgAppMapping()
            assertEquals("", rows.single { it.uid == 1000 && it.packageName == "app.target" }.proxyId)
            assertEquals("wg2", rows.single { it.uid == 1000 && it.packageName == "app.other" }.proxyId)
            assertEquals("", rows.single { it.uid == 1001 && it.packageName == "app.other" }.proxyId)
        } finally {
            db.close()
            context.deleteDatabase(AppDatabase.DATABASE_NAME)
        }
    }
}
