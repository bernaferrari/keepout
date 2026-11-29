/*
 * Copyright 2021 RethinkDNS and its authors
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
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Utilities
import com.bernaferrari.bravedns.util.Utilities.isAtleastO
import com.celzero.firestack.intra.Intra
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class BugReportCollector(val context: Context, workerParameters: WorkerParameters) :
    CoroutineWorker(context, workerParameters), KoinComponent {

    private val persistentState by inject<PersistentState>()

    companion object {
        private val collectionMutex = Mutex()

        internal fun diagnosticPreferences(state: PersistentState): String {
            return "brave_mode=${state.braveMode}\n" +
                "internet_protocol=${state.internetProtocolType}\n" +
                "prevent_dns_leaks=${state.preventDnsLeaks}\n" +
                "protocol_translation=${state.protocolTranslationType}\n" +
                "local_logs=${state.logsEnabled}\n"
        }

        internal suspend fun publishReport(
            noBackupDir: File,
            report: File,
            watermark: Long,
            persistentState: PersistentState,
            archive: (File, File, () -> Unit) -> Boolean = { dir, file, checkActive ->
                BugReportZipper.rezipAll(dir, file, checkActive)
            },
        ): Boolean {
            val callerContext = currentCoroutineContext()
            callerContext.ensureActive()
            val published = archive(noBackupDir, report) {
                callerContext.ensureActive()
            }
            if (!published) return false
            if (watermark > persistentState.lastAppExitInfoTimestamp) {
                persistentState.lastAppExitInfoTimestamp = watermark
            }
            return true
        }

        internal fun buildLogcatCommand(): List<String> {
            return listOf(
                "logcat", "-d", "-v", "threadtime", "-v", "printable", "-v", "uid",
                "-v", "year", "-v", "descriptive", "-b", "main,crash,events,system"
            )
        }
    }

    override suspend fun doWork(): Result {
        Logger.d(LOG_TAG_SCHEDULER, "starting app-exit-info job")
        if (!isAtleastO()) return Result.success()

        return try {
            withContext(Dispatchers.IO) {
                collectionMutex.withLock {
                    val noBackupDir = applicationContext.noBackupFilesDir
                    val workspace = File(applicationContext.cacheDir, "bugreport-work-${UUID.randomUUID()}")
                    try {
                        if (!noBackupDir.isDirectory && !noBackupDir.mkdirs()) return@withLock Result.failure()
                        if (!workspace.mkdir()) return@withLock Result.failure()
                        val report = File(workspace, "bugreport.txt")
                        val watermark = writeReport(report)
                        val published = publishReport(noBackupDir, report, watermark, persistentState)
                        if (!published) return@withLock Result.failure()
                        Result.success()
                    } finally {
                        workspace.deleteRecursively()
                    }
                }
            }
        } catch (e: IOException) {
            Logger.e(LOG_TAG_SCHEDULER, "app-exit-info collection failed", e)
            Result.failure()
        } catch (e: SecurityException) {
            Logger.e(LOG_TAG_SCHEDULER, "app-exit-info collection denied", e)
            Result.failure()
        }
    }

    private suspend fun writeReport(file: File): Long {
        var watermark = -1L
        file.outputStream().buffered().use { output ->
            val writer = BudgetedReportWriter(output, BugReportZipper.MAX_BYTES)
            writer.append(diagnosticPreferences(persistentState))
            writer.append("native_build=${Intra.build(true)}\n")

            val canReadExits = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            val exitResult = if (canReadExits) {
                appendExitSummaries(writer)
            } else {
                -1L to emptyList()
            }
            if (canReadExits) appendExitTraces(exitResult.second, writer)
            appendLogcat(writer)
            writer.finish()
            watermark = exitResult.first
        }
        return watermark
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun appendExitSummaries(writer: BudgetedReportWriter): Pair<Long, List<ApplicationExitInfo>> {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return -1L to emptyList()
        val previousWatermark = persistentState.lastAppExitInfoTimestamp
        val exits = activityManager.getHistoricalProcessExitReasons(null, 0, 0).orEmpty()
            .filter { it.timestamp > previousWatermark }
            .sortedBy { it.timestamp }
        var lastComplete = previousWatermark
        val written = mutableListOf<ApplicationExitInfo>()
        exits.forEach { exit ->
            currentCoroutineContext().ensureActive()
            val text = formatExit(exit)
            if (!writer.append(text)) {
                writer.appendTruncationMarker()
                return lastComplete to written
            }
            lastComplete = exit.timestamp
            written += exit
        }
        return lastComplete to written
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun appendExitTraces(exits: List<ApplicationExitInfo>, writer: BudgetedReportWriter) {
        exits.forEach { exit ->
            currentCoroutineContext().ensureActive()
            if (!hasOptionalTrace(exit)) return@forEach
            if (!writer.append("\n[trace for ${exit.processName} at ${exit.timestamp}]\n")) {
                writer.appendTruncationMarker()
                return
            }
            val trace = try {
                exit.traceInputStream
            } catch (e: IOException) {
                Logger.w(LOG_TAG_SCHEDULER, "cannot open app exit trace", e)
                null
            }
            trace?.use { input -> copyBounded(input, writer) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun hasOptionalTrace(exit: ApplicationExitInfo): Boolean {
        if (exit.reason == ApplicationExitInfo.REASON_ANR) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun formatExit(exit: ApplicationExitInfo): String {
        return "\nprocess: ${exit.processName}\nreason: ${exit.reason}\nimportance: ${exit.importance}\n" +
            "timestamp: ${Utilities.convertLongToTime(exit.timestamp, Constants.TIME_FORMAT_2)}\n"
    }

    private suspend fun appendLogcat(writer: BudgetedReportWriter) {
        if (writer.remainingBytes <= 0L) return
        if (!writer.append("\n[logcat]\n")) {
            writer.appendTruncationMarker()
            return
        }
        var process: Process? = null
        try {
            val started = try {
                ProcessBuilder(buildLogcatCommand()).redirectErrorStream(true).start()
            } catch (e: IOException) {
                Logger.e(LOG_TAG_SCHEDULER, "err starting logcat", e)
                return
            }
            process = started
            copyBounded(started.inputStream, writer, drainAfterBudget = true)
            val exitCode = started.waitFor()
            if (exitCode != 0) Logger.e(LOG_TAG_SCHEDULER, "logcat process exited with $exitCode")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            currentCoroutineContext().ensureActive()
            Logger.e(LOG_TAG_SCHEDULER, "interrupted while dumping logs", e)
        } finally {
            process?.destroy()
        }
    }

    private suspend fun copyBounded(input: InputStream, writer: BudgetedReportWriter, drainAfterBudget: Boolean = false) {
        val buffer = ByteArray(16 * 1024)
        input.use {
            var exhausted = false
            while (!exhausted) {
                currentCoroutineContext().ensureActive()
                val read = it.read(buffer)
                if (read < 0) return
                if (!writer.appendBulk(buffer, read)) {
                    writer.appendTruncationMarker()
                    exhausted = true
                }
            }
            if (!drainAfterBudget) return
            // Keep draining the finite `logcat -d` stream so the process cannot block on a full pipe.
            while (true) {
                currentCoroutineContext().ensureActive()
                if (it.read(buffer) < 0) return
            }
        }
    }

    internal class BudgetedReportWriter(private val output: OutputStream, private val maxBytes: Long) {
        private val truncationMarker = "\n[truncated: byte budget exhausted]\n".toByteArray(Charsets.UTF_8)
        private var bytes = 0L
        val remainingBytes: Long get() = maxBytes - bytes

        fun append(text: String): Boolean {
            val data = text.toByteArray(Charsets.UTF_8)
            return append(data, data.size)
        }

        fun appendTruncationMarker() {
            val allowed = truncationMarker.size.toLong().coerceAtMost(remainingBytes.coerceAtLeast(0L)).toInt()
            if (allowed > 0) {
                output.write(truncationMarker, 0, allowed)
                bytes += allowed
            }
        }

        fun appendBulk(data: ByteArray, length: Int): Boolean {
            val bulkLimit = (maxBytes - truncationMarker.size - bytes).coerceAtLeast(0L)
            val allowed = length.toLong().coerceAtMost(bulkLimit).toInt()
            if (allowed > 0) {
                output.write(data, 0, allowed)
                bytes += allowed
            }
            return length <= allowed
        }

        fun append(data: ByteArray, length: Int): Boolean {
            val contentLimit = (maxBytes - truncationMarker.size - bytes).coerceAtLeast(0L)
            if (length.toLong() > contentLimit) return false
            output.write(data, 0, length)
            bytes += length
            return true
        }

        fun finish() {
            if (bytes > maxBytes) throw IOException("bug report exceeded byte budget")
        }
    }
}
