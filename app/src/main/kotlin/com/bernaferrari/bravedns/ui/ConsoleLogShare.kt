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
package com.bernaferrari.bravedns.ui

import Logger
import android.content.Intent
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.database.ConsoleLogDAO
import com.bernaferrari.bravedns.database.writeConsoleRows
import com.bernaferrari.bravedns.scheduler.BugReportZipper
import com.bernaferrari.bravedns.util.Utilities.showToastUiCentered
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Suppress("TooGenericExceptionCaught") // UI boundary converts database/IO/provider failures into a user-facing error.
internal suspend fun shareConsoleLogs(activity: FragmentActivity, dao: ConsoleLogDAO) {
    var allocation: File? = null
    var succeeded = false
    try {
        val export = withContext(Dispatchers.IO) {
            val target = newDiagnosticShareFile(activity.cacheDir, "console-logs.txt")
            allocation = target
            val count = target.bufferedWriter(Charsets.UTF_8).use { writer ->
                writeConsoleRows(dao) { log ->
                    writer.append(log.timestamp.toString())
                    writer.append('\t')
                    writer.append(log.message)
                    writer.append('\n')
                }
            }
            if (count == 0) {
                deleteDiagnosticShareAllocation(target)
                allocation = null
                null
            } else {
                target
            }
        }

        if (export == null) {
            showToastUiCentered(activity, activity.getString(R.string.lbl_no_logs), Toast.LENGTH_SHORT)
            succeeded = true
            return
        }

        val uri = FileProvider.getUriForFile(activity, BugReportZipper.FILE_PROVIDER_NAME, export)
        val title = activity.getString(R.string.console_log_title)
        val intent = attachmentShareIntent(uri, title, "text/plain").apply {
            putExtra(Intent.EXTRA_SUBJECT, title)
        }
        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.about_bug_report_desc)))
        succeeded = true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(Logger.LOG_TAG_UI, "console log share failed", e)
        showToastUiCentered(activity, activity.getString(R.string.error_loading_log_file), Toast.LENGTH_SHORT)
    } finally {
        if (!succeeded) allocation?.let(::deleteDiagnosticShareAllocation)
    }
}
