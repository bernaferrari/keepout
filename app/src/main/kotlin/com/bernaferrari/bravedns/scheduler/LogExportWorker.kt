/*
 * Copyright 2024 RethinkDNS and its authors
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

import Logger
import Logger.LOG_TAG_SCHEDULER
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.bernaferrari.bravedns.database.ConsoleLogDAO
import com.bernaferrari.bravedns.database.writeConsoleRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LogExportWorker(context: Context, workerParameters: WorkerParameters) :
    CoroutineWorker(context, workerParameters), KoinComponent {

    private val consoleLogDao by inject<ConsoleLogDAO>()

    companion object {
        internal fun formatCsvRow(timestamp: Long, message: String): String {
            val escaped = if (requiresCsvQuoting(message)) {
                "\"${message.replace("\"", "\"\"")}\""
            } else {
                message
            }
            return "$timestamp,$escaped"
        }

        private fun requiresCsvQuoting(message: String): Boolean {
            return message.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        }
    }

    @Suppress("InstanceOfCheckForException") // Cancellation must escape; database implementations throw vendor runtime types.
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val filePath = inputData.getString("filePath") ?: return@withContext Result.failure()
        val target = File(filePath)
        var temp: File? = null
        try {
            val parent = target.parentFile ?: throw IOException("Console log export has no parent directory")
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                throw IOException("Cannot create console log export directory")
            }
            val staged = File.createTempFile("console-export-", ".zip", parent)
            temp = staged
            ZipOutputStream(BufferedOutputStream(FileOutputStream(staged))).use { zip ->
                zip.putNextEntry(ZipEntry("console-logs.csv"))
                writeConsoleRows(consoleLogDao) { log ->
                    zip.write(formatCsvRow(log.timestamp, log.message).toByteArray(Charsets.UTF_8))
                    zip.write(10)
                }
                zip.closeEntry()
            }
            coroutineContext.ensureActive()
            if (!staged.renameTo(target)) {
                throw IOException("Cannot commit console log export to ${target.name}")
            }
            Result.success()
        } catch (e: IOException) {
            Logger.e(LOG_TAG_SCHEDULER, "console log export failed", e)
            Result.failure()
        } catch (e: SecurityException) {
            Logger.e(LOG_TAG_SCHEDULER, "console log export denied", e)
            Result.failure()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Logger.e(LOG_TAG_SCHEDULER, "console log export query failed", e)
            Result.failure()
        } finally {
            temp?.delete()
        }
    }

}
