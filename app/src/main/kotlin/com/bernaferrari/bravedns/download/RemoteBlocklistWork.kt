/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.download

import Logger
import Logger.LOG_TAG_DOWNLOAD
import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.await
import com.bernaferrari.bravedns.customdownloader.RemoteBlocklistCoordinator
import com.bernaferrari.bravedns.download.AppDownloadManager.DownloadManagerStatus
import com.bernaferrari.bravedns.download.BlocklistDownloadHelper.Companion.checkBlocklistUpdate
import com.bernaferrari.bravedns.service.PersistentState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

internal fun activeUniqueWorkId(infos: List<WorkInfo>): UUID? =
    infos.firstOrNull { !it.state.isFinished }?.id

internal fun retainedUniqueWorkId(
    requestId: UUID,
    previousIds: Set<UUID>,
    infos: List<WorkInfo>,
): UUID? =
    infos.firstOrNull { it.id == requestId }?.id
        ?: activeUniqueWorkId(infos)
        ?: infos.singleOrNull { it.id !in previousIds }?.id

internal fun remoteWorkStatus(info: WorkInfo?): DownloadManagerStatus =
    if (info?.state == WorkInfo.State.SUCCEEDED) DownloadManagerStatus.SUCCESS else DownloadManagerStatus.FAILURE

private suspend fun awaitUniqueWorkResult(manager: WorkManager, id: UUID): DownloadManagerStatus {
    val info = manager.getWorkInfoByIdFlow(id).first { it == null || it.state.isFinished }
    return remoteWorkStatus(info)
}

internal suspend fun downloadRemoteBlocklistWithUniqueWork(
    context: Context,
    persistentState: PersistentState,
    currentTs: Long,
    isRedownload: Boolean,
): DownloadManagerStatus {
    return downloadRemoteBlocklistInUniqueWork(
        manager = WorkManager.getInstance(context),
        persistentState = persistentState,
        currentTs = currentTs,
        isRedownload = isRedownload,
    )
}

private suspend fun defaultRemoteBlocklistUpdate(
    timestamp: Long,
    version: Int,
    rinR: Boolean,
) = checkBlocklistUpdate(timestamp, version, retryCount = 0, rinR)

internal suspend fun downloadRemoteBlocklistInUniqueWork(
    manager: WorkManager,
    persistentState: PersistentState,
    currentTs: Long,
    isRedownload: Boolean,
    checkUpdate: suspend (Long, Int, Boolean) -> BlocklistDownloadHelper.BlocklistUpdateServerResponse? =
        ::defaultRemoteBlocklistUpdate,
): DownloadManagerStatus {
    val name = RemoteBlocklistCoordinator.REMOTE_DOWNLOAD_WORKER
    return try {
        val before = manager.getWorkInfosForUniqueWorkFlow(name).first()
        val existingId = activeUniqueWorkId(before)
        if (existingId != null) {
            return awaitUniqueWorkResult(manager, existingId)
        }

        val response = checkUpdate(
            currentTs,
            persistentState.appVersion,
            persistentState.routeRethinkInRethink,
        )
        response.offeredTimestamp(currentTs)?.let {
            persistentState.newestRemoteBlocklistTimestamp = it
        }
        val status = response.downloadStatus(currentTs, isRedownload)
        if (status != DownloadManagerStatus.SUCCESS) return status
        val timestamp = response?.timestamp ?: return DownloadManagerStatus.FAILURE

        val data = Data.Builder()
            .putLong("workerStartTime", System.currentTimeMillis())
            .putLong("blocklistTimestamp", timestamp)
            .build()
        val request = OneTimeWorkRequestBuilder<RemoteBlocklistCoordinator>()
            .setInputData(data)
            .setBackoffCriteria(BackoffPolicy.LINEAR, WorkRequest.MIN_BACKOFF_MILLIS, TimeUnit.MILLISECONDS)
            .addTag(name)
            .build()

        manager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).await()
        val infos = manager.getWorkInfosForUniqueWorkFlow(name).first()
        val previousIds = before.map { it.id }.toSet()
        val id = retainedUniqueWorkId(request.id, previousIds, infos) ?: return DownloadManagerStatus.FAILURE
        awaitUniqueWorkResult(manager, id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        Logger.w(LOG_TAG_DOWNLOAD, "remote blocklist download failed: ${e.message}", e)
        DownloadManagerStatus.FAILURE
    } catch (e: IllegalStateException) {
        Logger.w(LOG_TAG_DOWNLOAD, "remote blocklist download failed: ${e.message}", e)
        DownloadManagerStatus.FAILURE
    } catch (e: ExecutionException) {
        Logger.w(LOG_TAG_DOWNLOAD, "remote blocklist download failed: ${e.message}", e)
        DownloadManagerStatus.FAILURE
    }
}
