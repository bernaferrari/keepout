/*
 * Copyright 2026 RethinkDNS and its authors
 * Licensed under the Apache License, Version 2.0
 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.bernaferrari.bravedns.ui

import Logger
import Logger.LOG_TAG_UI
import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.fragment.app.FragmentActivity
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.scheduler.EnhancedBugReport
import com.bernaferrari.bravedns.ui.compose.theme.CardPosition
import com.bernaferrari.bravedns.ui.compose.theme.RethinkConfirmDialog
import com.bernaferrari.bravedns.ui.compose.theme.RethinkFormActionRow
import com.bernaferrari.bravedns.ui.compose.theme.RethinkListGroup
import com.bernaferrari.bravedns.ui.compose.theme.RethinkListItem
import com.bernaferrari.bravedns.ui.compose.theme.RethinkModalBottomSheet
import com.bernaferrari.bravedns.ui.compose.theme.SharedDimensions
import com.bernaferrari.bravedns.ui.compose.theme.cardPositionFor
import com.bernaferrari.bravedns.ui.icons.MaterialSymbols
import com.bernaferrari.bravedns.util.Utilities.showToastUiCentered
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BugReportFilesSheet(activity: FragmentActivity, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val bugReportFiles = remember { mutableStateListOf<BugReportFile>() }
    var isSending by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<BugReportFile?>(null) }
    val fileNotFoundText = stringResource(R.string.bug_report_file_not_found)
    val deselectAllText = stringResource(R.string.bug_report_deselect_all)
    val selectAllText = stringResource(R.string.lbl_select_all).replaceFirstChar(Char::titlecase)
    val noFilesAvailableText = stringResource(R.string.bug_report_no_files_available)

    LaunchedEffect(Unit) {
        try {
            val files = withContext(Dispatchers.IO) { collectAllBugReportFiles(activity) }
            bugReportFiles.clear()
            bugReportFiles.addAll(files)
        } catch (e: SecurityException) {
            Logger.e(LOG_TAG_UI, "err loading bug report: ${e.message}", e)
            showToastUiCentered(
                activity,
                fileNotFoundText,
                Toast.LENGTH_SHORT
            )
            onDismiss()
        }
    }

    val totalSize = bugReportFiles.filter { it.isSelected }.sumOf { it.file.length() }
    val hasSelection = bugReportFiles.any { it.isSelected }
    val allSelected = bugReportFiles.isNotEmpty() && bugReportFiles.all { it.isSelected }

    RethinkModalBottomSheet(
        onDismissRequest = onDismiss,
        contentPadding = PaddingValues(SharedDimensions.spacingNone),
        verticalSpacing = SharedDimensions.spacingNone
    ) {
        Column(modifier = Modifier.padding(SharedDimensions.spacingLg)) {
            BugReportFilePicker(
                bugReportFiles = bugReportFiles,
                totalSize = totalSize,
                allSelected = allSelected,
                emptyText = noFilesAvailableText,
                selectAllText = selectAllText,
                deselectAllText = deselectAllText,
                modifier = Modifier.weight(1f, fill = false),
                onShare = { file -> scope.launch { openBugReportFile(activity, file) } },
                onDelete = { pendingDelete = it },
            )
            Spacer(modifier = Modifier.height(SharedDimensions.spacingMd))
            BugReportSendActions(
                isSending = isSending,
                progressText = progressText,
                confirmEnabled = hasSelection && !isSending,
                onConfirm = {
                    scope.launch {
                        sendBugReport(
                            activity,
                            bugReportFiles = bugReportFiles,
                            onSending = { sending, text ->
                                isSending = sending
                                progressText = text
                            },
                            onDone = onDismiss,
                        )
                    }
                },
                onDismiss = onDismiss,
            )
        }
    }

    BugReportDeleteConfirmation(
        fileItem = pendingDelete,
        onConfirm = { fileItem ->
            pendingDelete = null
            scope.launch {
                deleteBugReportFile(
                    activity,
                    fileItem = fileItem,
                    bugReportFiles = bugReportFiles,
                    onDismiss = onDismiss,
                )
            }
        },
        onDismiss = { pendingDelete = null },
    )

}

@Composable
private fun BugReportFilePicker(
    bugReportFiles: MutableList<BugReportFile>,
    totalSize: Long,
    allSelected: Boolean,
    emptyText: String,
    selectAllText: String,
    deselectAllText: String,
    modifier: Modifier,
    onShare: (File) -> Unit,
    onDelete: (BugReportFile) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = SharedDimensions.spacingMd),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = allSelected,
                onCheckedChange = { checked ->
                    bugReportFiles.indices.forEach { index ->
                        bugReportFiles[index] = bugReportFiles[index].copy(isSelected = checked)
                    }
                },
            )
            Text(
                text = if (allSelected) deselectAllText else selectAllText,
                modifier = Modifier.clickable {
                    val selectAll = !allSelected
                    bugReportFiles.indices.forEach { index ->
                        bugReportFiles[index] = bugReportFiles[index].copy(isSelected = selectAll)
                    }
                },
            )
        }
        Text(
            text = formatFileSize(totalSize),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (bugReportFiles.isEmpty()) {
        Text(text = emptyText)
    } else {
        RethinkListGroup(modifier = Modifier.fillMaxWidth().then(modifier)) {
            bugReportFiles.forEachIndexed { index, item ->
                BugReportFileRow(
                    fileItem = item,
                    position = cardPositionFor(index, bugReportFiles.lastIndex),
                    onToggle = { selected ->
                        val fileIndex = bugReportFiles.indexOfFirst {
                            it.file.absolutePath == item.file.absolutePath
                        }
                        if (fileIndex >= 0) {
                            bugReportFiles[fileIndex] = bugReportFiles[fileIndex].copy(isSelected = selected)
                        }
                    },
                    onShare = { onShare(item.file) },
                    onDelete = { onDelete(item) },
                )
            }
        }
    }
}

@Composable
private fun BugReportSendActions(
    isSending: Boolean,
    progressText: String,
    confirmEnabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (isSending) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = SharedDimensions.spacingSm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LoadingIndicator(modifier = Modifier.size(SharedDimensions.iconSizeMd))
            Spacer(modifier = Modifier.width(SharedDimensions.spacingSm))
            Text(
                text = progressText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    RethinkFormActionRow(
        confirmLabel = stringResource(R.string.about_bug_report_dialog_positive_btn),
        onConfirm = onConfirm,
        dismissLabel = stringResource(R.string.lbl_cancel),
        onDismiss = onDismiss,
        dismissEnabled = !isSending,
        confirmEnabled = confirmEnabled,
    )
}

@Composable
private fun BugReportDeleteConfirmation(
    fileItem: BugReportFile?,
    onConfirm: (BugReportFile) -> Unit,
    onDismiss: () -> Unit,
) {
    if (fileItem == null) return
    val deleteLabel = stringResource(R.string.lbl_delete)
    RethinkConfirmDialog(
        onDismissRequest = onDismiss,
        title = deleteLabel,
        message = stringResource(R.string.bug_report_delete_confirmation, fileItem.name),
        confirmText = deleteLabel,
        dismissText = stringResource(R.string.lbl_cancel),
        isConfirmDestructive = true,
        onConfirm = { onConfirm(fileItem) },
        onDismiss = onDismiss,
    )
}

internal fun formatDate(timestamp: Long): String {
    return SimpleDateFormat("MMM d, yyyy HH:mm", Locale.US).format(Date(timestamp))
}

@Composable
internal fun BugReportFileRow(
    fileItem: BugReportFile,
    position: CardPosition,
    onToggle: (Boolean) -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    RethinkListItem(
        headline = fileItem.name,
        supporting =
            "${formatFileSize(fileItem.file.length())} - ${formatDate(fileItem.file.lastModified())}",
        position = position,
        highlighted = fileItem.isSelected,
        onClick = { onToggle(!fileItem.isSelected) },
        leadingContent = {
            Checkbox(
                checked = fileItem.isSelected,
                onCheckedChange = null
            )
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onShare) {
                    Icon(
                        imageVector = MaterialSymbols.Filled.Share,
                        contentDescription = stringResource(R.string.about_bug_report_desc)
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = MaterialSymbols.Filled.DeleteOutline,
                        contentDescription = stringResource(R.string.lbl_delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    )
}

internal suspend fun sendBugReport(
    activity: FragmentActivity,
    bugReportFiles: List<BugReportFile>,
    onSending: (Boolean, String) -> Unit,
    onDone: () -> Unit
) {
    val selectedFiles = bugReportFiles.filter { it.isSelected }.map { it.file }

    if (selectedFiles.isEmpty()) {
        showToastUiCentered(
            activity,
            activity.getString(R.string.bug_report_no_files_selected),
            Toast.LENGTH_SHORT
        )
        return
    }

    onSending(true, activity.getString(R.string.bug_report_creating_zip))

    try {
        val attachmentUri = createBugReportAttachmentUri(activity, selectedFiles)

        if (attachmentUri != null) {
            val emailIntent = bugReportEmailIntent(activity, attachmentUri, selectedFiles.size == 1, selectedFiles.first())
            activity.startActivity(
                Intent.createChooser(emailIntent, activity.getString(R.string.about_mail_bugreport_share_title))
            )
            onDone()
        } else {
            showToastUiCentered(
                activity,
                activity.getString(R.string.error_loading_log_file),
                Toast.LENGTH_SHORT
            )
        }
    } catch (e: java.io.IOException) {
        Logger.e(LOG_TAG_UI, "err sending bug report: ${e.message}", e)
        showToastUiCentered(activity, activity.getString(R.string.error_loading_log_file), Toast.LENGTH_SHORT)
    } catch (e: ActivityNotFoundException) {
        Logger.e(LOG_TAG_UI, "err sending bug report: ${e.message}", e)
        showToastUiCentered(activity, activity.getString(R.string.error_loading_log_file), Toast.LENGTH_SHORT)
    } catch (e: SecurityException) {
        Logger.e(LOG_TAG_UI, "bug report share permission denied", e)
        showToastUiCentered(activity, activity.getString(R.string.error_loading_log_file), Toast.LENGTH_SHORT)
    } finally {
        onSending(false, "")
    }
}

internal suspend fun deleteBugReportFile(
    activity: FragmentActivity,
    fileItem: BugReportFile,
    bugReportFiles: MutableList<BugReportFile>,
    onDismiss: () -> Unit
) {
    if (EnhancedBugReport.isFileActive(fileItem.name)) {
        showToastUiCentered(
            activity,
            activity.getString(R.string.bug_report_delete_failed, fileItem.name),
            Toast.LENGTH_SHORT
        )
        return
    }
    try {
        val deleted = withContext(Dispatchers.IO) { fileItem.file.delete() }

        if (deleted) {
            bugReportFiles.remove(fileItem)

            showToastUiCentered(
                activity,
                activity.getString(R.string.bug_report_file_deleted, fileItem.name),
                Toast.LENGTH_SHORT
            )

            if (bugReportFiles.isEmpty()) {
                showToastUiCentered(
                    activity,
                    activity.getString(R.string.bug_report_no_files_available),
                    Toast.LENGTH_SHORT
                )
                onDismiss()
            }
        } else {
            showToastUiCentered(
                activity,
                activity.getString(R.string.bug_report_delete_failed, fileItem.name),
                Toast.LENGTH_SHORT
            )
        }
    } catch (e: SecurityException) {
        Logger.e(LOG_TAG_UI, "err deleting file: ${e.message}", e)
        showToastUiCentered(
            activity,
            activity.getString(R.string.bug_report_delete_failed, fileItem.name),
            Toast.LENGTH_SHORT
        )
    }
}

internal suspend fun openBugReportFile(activity: FragmentActivity, file: File) {
    var shareable: File? = null
    try {
        val snapshot = withContext(Dispatchers.IO) {
            copyDiagnosticToShareCache(activity.cacheDir, file)
        } ?: run {
            showToastUiCentered(activity, activity.getString(R.string.bug_report_error_opening_file), Toast.LENGTH_SHORT)
            return
        }
        shareable = snapshot
        val uri = getFileUri(activity, snapshot) ?: run {
            deleteDiagnosticShareAllocation(snapshot)
            showToastUiCentered(activity, activity.getString(R.string.bug_report_error_opening_file), Toast.LENGTH_SHORT)
            return
        }

        val mimeType = mimeTypeFor(file)

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = android.content.ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.about_bug_report)))
    } catch (e: java.io.IOException) {
        Logger.e(LOG_TAG_UI, "err opening file: ${e.message}", e)
        showToastUiCentered(activity, activity.getString(R.string.bug_report_error_opening_file), Toast.LENGTH_SHORT)
    } catch (e: ActivityNotFoundException) {
        Logger.e(LOG_TAG_UI, "err opening file: ${e.message}", e)
        shareable?.let(::deleteDiagnosticShareAllocation)
        showToastUiCentered(activity, activity.getString(R.string.bug_report_error_opening_file), Toast.LENGTH_SHORT)
    } catch (e: SecurityException) {
        Logger.e(LOG_TAG_UI, "bug report viewer permission denied", e)
        shareable?.let(::deleteDiagnosticShareAllocation)
        showToastUiCentered(activity, activity.getString(R.string.bug_report_error_opening_file), Toast.LENGTH_SHORT)
    }
}
