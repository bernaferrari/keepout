/*
 * Copyright 2026 RethinkDNS and its authors
 * Licensed under the Apache License, Version 2.0
 */
package com.bernaferrari.bravedns.ui.compose.rpn

import Logger
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.database.SubscriptionStateHistory
import com.bernaferrari.bravedns.database.SubscriptionStateHistoryDao
import com.bernaferrari.bravedns.database.SubscriptionStatus
import com.bernaferrari.bravedns.database.SubscriptionStatusDao
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager
import com.bernaferrari.bravedns.scheduler.BugReportZipper
import com.bernaferrari.bravedns.scheduler.EnhancedBugReport
import com.bernaferrari.bravedns.ui.deleteDiagnosticShareAllocation
import com.bernaferrari.bravedns.ui.newDiagnosticShareFile
import com.celzero.firestack.backend.RpnEntitlement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Composable
@Suppress("TooGenericExceptionCaught") // UI boundary converts arbitrary diagnostic/database failures into a draft-preserving error.
internal fun RpnSupportDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mailTo = stringResource(R.string.about_mail_to)
    val supportSubject = stringResource(R.string.rpn_support_subject)
    val emailChooser = stringResource(R.string.rpn_support_email_chooser)
    val prepareError = stringResource(R.string.rpn_support_error_prepare)
    val noEmailError = stringResource(R.string.rpn_support_error_no_email)
    var sending by remember { mutableStateOf(false) }

    RethinkRpnSupportSheet(
        strings = RethinkRpnSupportStrings(
            title = stringResource(R.string.rpn_support_title),
            description = stringResource(R.string.rpn_support_description),
            categories = listOf(
                stringResource(R.string.rpn_support_category_payment),
                stringResource(R.string.rpn_support_category_activation),
                stringResource(R.string.rpn_support_category_connectivity),
                stringResource(R.string.rpn_support_category_refund),
                stringResource(R.string.rpn_support_category_other),
            ),
            reportHint = stringResource(R.string.rpn_support_category_label),
            includeSubscription = stringResource(R.string.rpn_support_include_subscription),
            includeHistory = stringResource(R.string.rpn_support_include_history),
            includeDiagnostics = stringResource(R.string.rpn_support_include_diagnostics),
            createEmail = stringResource(R.string.rpn_support_create_email),
            preparing = stringResource(R.string.rpn_support_preparing),
            cancel = stringResource(R.string.lbl_cancel),
        ),
        sending = sending,
        onSubmit = { report, selectedCategory, includeSubscription, includeHistory, includeDiagnostics ->
            if (sending) return@RethinkRpnSupportSheet
            sending = true
            scope.launch {
                try {
                    val attachment = withContext(Dispatchers.IO) {
                        RpnSupportDiagnostics.create(
                            context = context,
                            description = report,
                            category = selectedCategory,
                            includeStatus = includeSubscription,
                            includeHistory = includeHistory,
                            includeStats = includeDiagnostics,
                        )
                    }
                    val opened = RpnSupportDiagnostics.launchEmail(
                        context,
                        report,
                        selectedCategory,
                        attachment,
                        mailTo,
                        supportSubject,
                        emailChooser,
                    )
                    if (opened) {
                        onDismiss()
                    } else {
                        Toast.makeText(context, noEmailError, Toast.LENGTH_LONG).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(Logger.LOG_TAG_UI, "rpn support draft failed")
                    Toast.makeText(context, prepareError, Toast.LENGTH_LONG).show()
                } finally {
                    sending = false
                }
            }
        },
        onDismiss = onDismiss,
    )
}

internal data class RpnEntitlementSummary(
    val status: String,
    val expiry: String,
    val provider: String,
    val test: Boolean,
    val allowRestore: Boolean,
    val hasCid: Boolean,
    val hasDid: Boolean,
)

internal object RpnSupportDiagnostics : KoinComponent {
    private val statusDao by inject<SubscriptionStatusDao>()
    private val historyDao by inject<SubscriptionStateHistoryDao>()

    suspend fun create(
        context: Context,
        description: String,
        category: String?,
        includeStatus: Boolean,
        includeHistory: Boolean,
        includeStats: Boolean,
    ): File? {
        if (!includeStatus && !includeHistory && !includeStats) return null

        val statuses = if (includeStatus) statusDao.getAllSubscriptions() else emptyList()
        val history = if (includeHistory) historyDao.getRecentHistory(50) else emptyList()
        val entitlement = if (includeStats) entitlementSummary(RpnProxyManager.getEntitlementDetails()) else null
        val report = buildReport(
            appVersion = appVersion(context),
            description = description,
            category = category,
            statuses = statuses,
            history = history,
            entitlement = entitlement,
            includeStatus = includeStatus,
            includeHistory = includeHistory,
            includeStats = includeStats,
        )

        val archive = newDiagnosticShareFile(context.cacheDir, "rpn_support_diagnostics.zip")
        var completed = false
        try {
            writeSupportArchive(archive, report, context, includeStats)
            if (!archive.isFile || archive.length() == 0L) throw java.io.IOException("support archive is empty")
            completed = true
            return archive
        } finally {
            if (!completed) deleteDiagnosticShareAllocation(archive)
        }
    }

    private fun writeSupportArchive(archive: File, report: String, context: Context, includeStats: Boolean) {
        ZipOutputStream(archive.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("diagnostic_report.txt"))
            zip.write(report.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            if (includeStats) writeDiagnosticsEntries(zip, context)
        }
    }

    private fun writeDiagnosticsEntries(zip: ZipOutputStream, context: Context) {
        readWirelogTail(context)?.let { bytes ->
            zip.putNextEntry(ZipEntry("wirelogs.txt"))
            zip.write(bytes)
            zip.closeEntry()
        }
        EnhancedBugReport.getTombstoneZipFile(context)?.let { addFile(zip, it, "bugreport.zip") }
    }

    internal fun buildReport(
        appVersion: String,
        description: String,
        category: String?,
        statuses: List<SubscriptionStatus>,
        history: List<SubscriptionStateHistory>,
        entitlement: RpnEntitlementSummary?,
        includeStatus: Boolean,
        includeHistory: Boolean,
        includeStats: Boolean,
    ): String = buildString {
        appendLine("RETHINK PLUS SUPPORT DIAGNOSTIC REPORT")
        appendLine("Generated: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())}")
        appendLine("App version: $appVersion")
        appendLine()
        appendLine("USER REPORT")
        category?.let { appendLine("Category: $it") }
        appendLine(description.ifBlank { "(no description provided)" })
        if (includeStatus) {
            appendLine("\nSUBSCRIPTION STATUS (${statuses.size})")
            statuses.forEach { status ->
                appendLine("state=${status.state}, status=${status.status}, product=${status.productId}, plan=${status.planId}")
                appendLine(
                    "hasAccountId=${status.accountId.isNotBlank()}, hasPurchaseToken=${status.purchaseToken.isNotBlank()}, " +
                        "hasSessionToken=${status.sessionToken.isNotBlank()}"
                )
                appendLine("purchase=${status.purchaseTime}, billingExpiry=${status.billingExpiry}, updated=${status.lastUpdatedTs}")
            }
        }
        if (includeHistory) {
            appendLine("\nSTATE HISTORY (${history.size})")
            history.forEach { entry -> appendLine("${entry.timestamp}: ${entry.fromStateName} -> ${entry.toStateName}") }
        }
        if (includeStats) {
            appendLine("\nDEVICE")
            appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            appendLine("Android: ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
            appendLine("\nENTITLEMENT")
            if (entitlement == null) {
                appendLine("unavailable")
            } else {
                appendLine("status=${entitlement.status}, expiry=${entitlement.expiry}, provider=${entitlement.provider}")
                appendLine("test=${entitlement.test}, allowRestore=${entitlement.allowRestore}, hasCid=${entitlement.hasCid}, hasDid=${entitlement.hasDid}")
            }
        }
    }

    internal fun entitlementSummary(entitlement: RpnEntitlement?): RpnEntitlementSummary? {
        if (entitlement == null) return null
        return RpnEntitlementSummary(
            status = entitlement.status().toString(),
            expiry = entitlement.expiry().toString(),
            provider = entitlement.providerID().toString(),
            test = entitlement.test(),
            allowRestore = entitlement.allowRestore(),
            hasCid = !entitlement.cid().isNullOrBlank(),
            hasDid = !entitlement.did().isNullOrBlank(),
        )
    }

    fun launchEmail(
        context: Context,
        description: String,
        category: String?,
        attachment: File?,
        recipient: String,
        subject: String,
        chooserTitle: String,
        hasHandler: (Intent) -> Boolean = {
            context.packageManager.queryIntentActivities(it, 0).isNotEmpty()
        },
        startChooser: (Intent) -> Unit = {
            context.startActivity(Intent.createChooser(it, chooserTitle))
        },
    ): Boolean {
        val body = buildString {
            appendLine("Hello Rethink Support,")
            appendLine()
            category?.let { appendLine("Issue category: $it\n") }
            appendLine(description.ifBlank { "Please see my report." })
            if (attachment != null) {
                appendLine("\nSelected diagnostics are attached.")
            } else {
                appendLine("\nNo diagnostics are attached.")
            }
        }
        val attachmentUri = attachment?.let {
            FileProvider.getUriForFile(context, BugReportZipper.FILE_PROVIDER_NAME, it)
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "message/rfc822"
            putExtra(Intent.EXTRA_EMAIL, arrayOf(recipient))
            putExtra(Intent.EXTRA_SUBJECT, subject + category?.let { ": $it" }.orEmpty())
            putExtra(Intent.EXTRA_TEXT, body)
            attachmentUri?.let { uri ->
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("Support diagnostics", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        return try {
            if (!hasHandler(intent)) return false
            startChooser(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Logger.e(Logger.LOG_TAG_UI, "no email handler for rpn support", e)
            false
        } catch (e: SecurityException) {
            Logger.e(Logger.LOG_TAG_UI, "email handler denied rpn support uri", e)
            false
        }
    }

    private fun addFile(zip: ZipOutputStream, file: File, name: String) {
        if (!file.isFile || file.length() == 0L) return
        zip.putNextEntry(ZipEntry(name))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }

    internal fun readWirelogTail(context: Context): ByteArray? {
        val file = File(context.filesDir, "${Logger.WIRELOG_FOLDER_NAME}/${Logger.WIRELOG_FILE_NAME}")
        if (!file.isFile) return null
        return try {
            RandomAccessFile(file, "r").use { input ->
                val available = input.length()
                val length = minOf(available, 1L * 1024L * 1024L).toInt()
                if (length <= 0) return null
                input.seek((available - length).coerceAtLeast(0L))
                val bytes = ByteArray(length)
                val read = input.read(bytes)
                if (read <= 0) null else if (read == length) bytes else bytes.copyOf(read)
            }
        } catch (_: java.io.EOFException) {
            null
        }
    }

    private fun appVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?" }.getOrDefault("?")
}
