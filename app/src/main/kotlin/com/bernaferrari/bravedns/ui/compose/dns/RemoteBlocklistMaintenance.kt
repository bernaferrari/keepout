/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.dns

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bernaferrari.bravedns.download.AppDownloadManager.DownloadManagerStatus
import com.bernaferrari.bravedns.util.Constants.Companion.INIT_TIME_MS


internal enum class RemoteCatalogOutcome { Open, Retry, Incompatible }

internal fun remoteCatalogOutcome(
    status: DownloadManagerStatus,
    available: Boolean,
): RemoteCatalogOutcome = when {
    available -> RemoteCatalogOutcome.Open
    status == DownloadManagerStatus.NOT_AVAILABLE -> RemoteCatalogOutcome.Incompatible
    else -> RemoteCatalogOutcome.Retry
}

internal enum class RemoteBlocklistMaintenanceAction { Check, Download, Redownload }

/** The request-owned state for the remote blocklist update action. */
@Stable
internal class RemoteBlocklistMaintenance {
    var updateAvailable by mutableStateOf(false)
        private set
    var checkUpdateVisible by mutableStateOf(false)
        private set
    var redownloadVisible by mutableStateOf(false)
        private set
    var checkUpdateInProgress by mutableStateOf(false)
        private set
    var updateInProgress by mutableStateOf(false)
        private set

    val busy: Boolean get() = checkUpdateInProgress || updateInProgress

    fun refreshPersisted(currentTimestamp: Long, newestTimestamp: Long) {
        updateAvailable = newestTimestamp != INIT_TIME_MS && newestTimestamp > currentTimestamp
        checkUpdateVisible = !updateAvailable && currentTimestamp != INIT_TIME_MS
        redownloadVisible = false
    }

    fun offerRedownload() {
        updateAvailable = false
        checkUpdateVisible = false
        redownloadVisible = true
    }

    private fun begin(action: RemoteBlocklistMaintenanceAction): Boolean {
        if (busy) return false
        when (action) {
            RemoteBlocklistMaintenanceAction.Check -> checkUpdateInProgress = true
            RemoteBlocklistMaintenanceAction.Download,
            RemoteBlocklistMaintenanceAction.Redownload -> updateInProgress = true
        }
        return true
    }

    private fun end(action: RemoteBlocklistMaintenanceAction) {
        when (action) {
            RemoteBlocklistMaintenanceAction.Check -> checkUpdateInProgress = false
            RemoteBlocklistMaintenanceAction.Download,
            RemoteBlocklistMaintenanceAction.Redownload -> updateInProgress = false
        }
    }

    suspend fun perform(
        action: RemoteBlocklistMaintenanceAction,
        request: suspend () -> Unit,
    ) {
        if (!begin(action)) return
        try {
            request()
        } finally {
            end(action)
        }
    }

    fun applyResult(status: DownloadManagerStatus, current: Long, newest: Long) {
        when (status) {
            DownloadManagerStatus.NOT_REQUIRED -> offerRedownload()
            DownloadManagerStatus.SUCCESS,
            DownloadManagerStatus.NOT_AVAILABLE -> refreshPersisted(current, newest)
            else -> Unit
        }
    }
}
