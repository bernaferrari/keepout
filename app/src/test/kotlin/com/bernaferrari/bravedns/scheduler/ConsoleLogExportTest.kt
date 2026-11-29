/*
 * Copyright 2026 RethinkDNS and its authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.bernaferrari.bravedns.scheduler

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.database.ConsoleLog
import com.bernaferrari.bravedns.database.ConsoleLogDAO
import com.bernaferrari.bravedns.database.ConsoleLogDatabase
import com.bernaferrari.bravedns.database.ConsoleLogDatabaseConstructor
import com.bernaferrari.bravedns.database.writeConsoleRows
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ConsoleLogExportTest {
    @Test
    fun `writer uses real paged snapshot and excludes rows inserted after high water`() = runTest {
        val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>()) {
            ConsoleLogDatabaseConstructor.initialize()
        }.setDriver(AndroidSQLiteDriver()).build()
        try {
            val dao = database.consoleLogDAO()
            dao.insertBatch((1..300).map { ConsoleLog(message = "row$it", level = 1L, timestamp = it.toLong()) })

            val snapshotDao = object : ConsoleLogDAO by dao {
                override suspend fun exportHighWater(): Int? {
                    val highWater = dao.exportHighWater()
                    dao.insert(ConsoleLog(message = "late", level = 1L, timestamp = 301L))
                    return highWater
                }
            }

            val out = mutableListOf<Int>()
            val count = writeConsoleRows(snapshotDao) { out.add(it.id) }

            assertEquals(300, count)
            assertEquals((1..300).toList(), out)
            assertEquals(301, dao.exportHighWater())
        } finally {
            database.close()
        }
    }

    @Test
    fun `writer returns zero for empty snapshot`() = runTest {
        val dao: ConsoleLogDAO = mockk()
        coEvery { dao.exportHighWater() } returns null
        var consumed = false

        val count = writeConsoleRows(dao) { consumed = true }

        assertEquals(0, count)
        assertTrue(!consumed)
    }
}
