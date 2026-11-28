package com.bernaferrari.bravedns.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ConnectionTrackerRepositoryTest {
    @Test
    fun closeQueriesChunkLargeListsAndIgnoreEmptyLists() = runBlocking {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val repository = ConnectionTrackerRepository(recordingDao(calls))

        repository.closeConnections(emptyList(), "closed")
        repository.closeConnectionForUids(emptyList(), "closed")
        assertEquals(0, calls.size)

        repository.closeConnections((1..501).map { "conn$it" }, "closed")
        repository.closeConnectionForUids((1..501).toList(), "closed")

        val connCalls = calls.filter { it.first == "closeConnections" }
        val uidCalls = calls.filter { it.first == "closeConnectionForUids" }
        assertEquals(listOf(500, 1), connCalls.map { (it.second.first() as List<*>).size })
        assertEquals(listOf(500, 1), uidCalls.map { (it.second.first() as List<*>).size })
    }

    @Test
    fun wgMeteredUsageOnlyIncludesMatchingTunnel() {
        val sql =
            WG_TOTAL_USAGES_QUERY
                .replace(":meteredTxt", "'Metered'")
                .replace(":to", "0")
                .replace(":wgId", "'wg1'")

        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execute(
                "CREATE TABLE ConnectionTracker (id INTEGER PRIMARY KEY, downloadBytes INTEGER, uploadBytes INTEGER, connType TEXT, timeStamp INTEGER, proxyDetails TEXT)"
            )
            db.execute("INSERT INTO ConnectionTracker VALUES (1, 100, 50, 'Metered', 10, 'wg1')")
            db.execute("INSERT INTO ConnectionTracker VALUES (2, 200, 20, 'Unmetered', 10, 'wg1')")
            db.execute("INSERT INTO ConnectionTracker VALUES (3, 1000, 1000, 'Metered', 10, 'wg2')")
            db.execute("INSERT INTO ConnectionTracker VALUES (4, 700, 70, 'Metered', -1, 'wg1')")

            db.prepare(sql).use { statement ->
                assertTrue(statement.step())
                assertEquals(300L, statement.getLong(0))
                assertEquals(70L, statement.getLong(1))
                assertEquals(2L, statement.getLong(2))
                assertEquals(150L, statement.getLong(3))
            }
        }
    }

    private fun recordingDao(calls: MutableList<Pair<String, List<Any?>>>): ConnectionTrackerDAO =
        Proxy.newProxyInstance(ConnectionTrackerDAO::class.java.classLoader, arrayOf(ConnectionTrackerDAO::class.java)) { _, method, args ->
            calls += method.name to args.orEmpty().dropLast(1)
            Unit
        } as ConnectionTrackerDAO

    private fun SQLiteConnection.execute(sql: String) {
        prepare(sql).use { it.step() }
    }
}
