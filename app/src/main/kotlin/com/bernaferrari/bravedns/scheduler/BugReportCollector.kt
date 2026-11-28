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
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.Utilities
import com.bernaferrari.bravedns.util.Utilities.isAtleastO
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import java.io.IOException

class BugReportCollector(val context: Context, workerParameters: WorkerParameters) :
    CoroutineWorker(context, workerParameters), KoinComponent {

    private val persistentState by inject<PersistentState>()

    companion object {
        internal fun buildLogcatCommand(): List<String> {
            return listOf(
                "logcat",
                "-d",
                "-v",
                "threadtime",
                "-v",
                "printable",
                "-v",
                "uid",
                "-v",
                "year",
                "-v",
                "descriptive",
                "-b",
                "main,crash,events,system"
            )
        }
    }

    override suspend fun doWork(): Result {
        Logger.d(LOG_TAG_SCHEDULER, "starting app-exit-info job")
        if (!isAtleastO()) {
            // support for zip file creation for devices below Oreo is not straightforward
            // hence, we are not supporting it for now
            return Result.success()
        }

        // prepare the bugreport directory and file
        val fout = prepare()
        storePrefs(fout)
        val ts = dumpLogsAndAppExits(fout)
        addToZip(fout)
        // Store the last exit reason time stamp
        persistentState.lastAppExitInfoTimestamp =
            persistentState.lastAppExitInfoTimestamp.coerceAtLeast(ts)
        return Result.success()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun prepare(): File {
        val path = BugReportZipper.prepare(applicationContext.filesDir)
        Logger.i(LOG_TAG_SCHEDULER, "app-exit-info job path: $path")
        val file = File(path)
        Logger.i(LOG_TAG_SCHEDULER, "app-exit-info job file: ${file.name}, ${file.absolutePath}")
        return file
    }

    private suspend fun storePrefs(file: File) {
        BugReportZipper.dumpPrefs(persistentState.snapshotPreferences(), file)
    }

    private fun dumpLogsAndAppExits(file: File): Long {
        // use the logcat dumper to get the default info
        dumpLogcat(file)

        // app exit info is available only on Android R and above, normal process builder
        // for logcat is used for all the other versions
        if (!Utilities.isAtleastR()) {
            Logger.i(LOG_TAG_SCHEDULER, "app-exit-info job not supported on this device")
            return -1L
        }

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

        // gets all the historical process exit reasons.
        val appExitInfo = am.getHistoricalProcessExitReasons(null, 0, 0)

        if (appExitInfo.isEmpty()) return -1L

        var maxTimestamp = appExitInfo[0].timestamp

        run returnTag@{
            appExitInfo.forEach {
                maxTimestamp = maxTimestamp.coerceAtLeast(it.timestamp)

                // Write exit infos past the previously recorded checkpoint
                if (persistentState.lastAppExitInfoTimestamp >= it.timestamp) return@returnTag

                // appends the exit info to the file
                BugReportZipper.dumpAppExit(it, file)
            }
        }

        return maxTimestamp
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun addToZip(file: File) {
        val dir = applicationContext.filesDir
        BugReportZipper.rezipAll(dir, file)
        BugReportZipper.deleteAll(dir)
    }

    private fun dumpLogcat(file: File) {
        var process: Process? = null
        try {
            val startedProcess = ProcessBuilder(buildLogcatCommand()).redirectErrorStream(true).start()
            process = startedProcess
            startedProcess.inputStream.use { input -> BugReportZipper.fileWrite(input, file) }
            val exitcode = startedProcess.waitFor()
            if (exitcode != 0) {
                Logger.e(LOG_TAG_SCHEDULER, "logcat process exited with $exitcode")
            }
        } catch (e: IOException) {
            Logger.e(LOG_TAG_SCHEDULER, "err while dumping logs", e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Logger.e(LOG_TAG_SCHEDULER, "interrupted while dumping logs", e)
        } finally {
            process?.destroy()
        }
    }
}
