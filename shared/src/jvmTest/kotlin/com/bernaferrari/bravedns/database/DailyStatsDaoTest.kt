package com.bernaferrari.bravedns.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DailyStatsDaoTest {
    @Test
    fun weeklyConnectionTotalsCountsAllowedRowsWithoutSubtractingBlockedRows() =
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execute("CREATE TABLE daily_app_stats (date INTEGER, connectionCount INTEGER, blockedCount INTEGER)")
            db.execute("INSERT INTO daily_app_stats VALUES (10, 3, 5)")
            db.execute("INSERT INTO daily_app_stats VALUES (11, 0, 2)")
            db.execute("INSERT INTO daily_app_stats VALUES (12, 9, 0)")

            db.prepare(WEEKLY_CONNECTION_TOTALS_SQL).use { statement ->
                statement.bindLong(1, 10)
                statement.bindLong(2, 12)
                assertTrue(statement.step())
                assertEquals(3L, statement.getLong(0))
                assertEquals(7L, statement.getLong(1))
            }
        }

    private fun SQLiteConnection.execute(sql: String) {
        prepare(sql).use { it.step() }
    }
}
