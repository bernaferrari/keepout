/*
 * Copyright 2026 RethinkDNS and its authors
 * Licensed under the Apache License, Version 2.0
 */
package com.bernaferrari.bravedns.ui

import Logger
import Logger.LOG_TAG_APP_UPDATE
import Logger.LOG_TAG_DOWNLOAD
import Logger.LOG_TAG_UI
import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import com.bernaferrari.bravedns.BuildConfig
import com.bernaferrari.bravedns.NonStoreAppUpdater
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.service.AppUpdater
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Constants.Companion.PKG_NAME_PLAY_STORE
import com.bernaferrari.bravedns.util.Utilities
import com.bernaferrari.bravedns.util.Utilities.isPlayStoreFlavour
import com.bernaferrari.bravedns.util.Utilities.isWebsiteFlavour
import com.bernaferrari.bravedns.util.Utilities.showToastUiCentered
import java.util.Calendar
import java.util.concurrent.TimeUnit

/** Store and website update checks, isolated from the Activity's navigation and VPN host duties. */
internal class HomeUpdateCoordinator(
    private val activity: FragmentActivity,
    private val persistentState: PersistentState,
    private val appUpdateManager: AppUpdater,
    private val nonStoreAppUpdater: NonStoreAppUpdater,
    private val showDownloadDialog: (AppUpdater.InstallSource, String, String) -> Unit,
    private val onUpdateDownloaded: () -> Unit,
) {
    fun initUpdateCheck() {
        if (!isUpdateRequired()) return

        val diff = System.currentTimeMillis() - persistentState.lastAppUpdateCheck
        val daysElapsed = TimeUnit.MILLISECONDS.toDays(diff)
        Logger.i(LOG_TAG_UI, "App update check initiated, number of days: $daysElapsed")
        if (daysElapsed <= 1L) return

        checkForUpdate()
    }

    private fun isUpdateRequired(): Boolean {
        val day = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        return (day == Calendar.FRIDAY || day == Calendar.SATURDAY) && persistentState.checkForAppUpdate
    }

    @Suppress("TooGenericExceptionCaught") // Updater implementations throw vendor-specific runtime failures.
    fun checkForUpdate(isInteractive: AppUpdater.UserPresent = AppUpdater.UserPresent.NONINTERACTIVE) {
        if (BuildConfig.DEBUG) return

        if (!isPlayStoreFlavour() && !isWebsiteFlavour()) {
            Logger.i(LOG_TAG_APP_UPDATE, "update check not for ${BuildConfig.FLAVOR}")
            return
        }

        if (isGooglePlayServicesAvailable() && isPlayStoreFlavour()) {
            try {
                appUpdateManager.checkForAppUpdate(isInteractive, activity, installStateUpdatedListener)
            } catch (e: Exception) {
                Logger.crash(LOG_TAG_APP_UPDATE, "err in app update check: ${e.message}", e)
                activity.runOnUiThread {
                    showDownloadDialog(
                        AppUpdater.InstallSource.STORE,
                        activity.getString(R.string.download_update_dialog_failure_title),
                        activity.getString(R.string.download_update_dialog_failure_message),
                    )
                }
            }
        } else {
            try {
                nonStoreAppUpdater.checkForAppUpdate(isInteractive, activity, installStateUpdatedListener)
            } catch (e: Exception) {
                Logger.e(LOG_TAG_APP_UPDATE, "Error in app (web) update check: ${e.message}", e)
                activity.runOnUiThread {
                    showDownloadDialog(
                        AppUpdater.InstallSource.OTHER,
                        activity.getString(R.string.download_update_dialog_failure_title),
                        activity.getString(R.string.download_update_dialog_failure_message),
                    )
                }
            }
        }
    }

    private fun isGooglePlayServicesAvailable(): Boolean {
        return Utilities.getApplicationInfo(activity, PKG_NAME_PLAY_STORE)?.enabled == true
    }

    val installStateUpdatedListener = object : AppUpdater.InstallStateListener {
        override fun onStateUpdate(state: AppUpdater.InstallState) {
            Logger.i(LOG_TAG_UI, "InstallStateUpdatedListener: state: " + state.status)
            when (state.status) {
                AppUpdater.InstallStatus.DOWNLOADED -> onUpdateDownloaded()
                AppUpdater.InstallStatus.FAILED,
                AppUpdater.InstallStatus.CANCELED,
                AppUpdater.InstallStatus.INSTALLED -> appUpdateManager.unregisterListener(this)
                AppUpdater.InstallStatus.PENDING,
                AppUpdater.InstallStatus.DOWNLOADING,
                AppUpdater.InstallStatus.INSTALLING,
                AppUpdater.InstallStatus.UNKNOWN -> Unit
            }
        }

        override fun onUpdateCheckFailed(
            installSource: AppUpdater.InstallSource,
            isInteractive: AppUpdater.UserPresent,
        ) {
            activity.runOnUiThread {
                if (isInteractive == AppUpdater.UserPresent.INTERACTIVE) {
                    showDownloadDialog(
                        installSource,
                        activity.getString(R.string.download_update_dialog_failure_title),
                        activity.getString(R.string.download_update_dialog_failure_message),
                    )
                }
            }
        }

        override fun onUpToDate(
            installSource: AppUpdater.InstallSource,
            isInteractive: AppUpdater.UserPresent,
        ) {
            activity.runOnUiThread {
                if (isInteractive == AppUpdater.UserPresent.INTERACTIVE) {
                    showDownloadDialog(
                        installSource,
                        activity.getString(R.string.download_update_dialog_message_ok_title),
                        activity.getString(R.string.download_update_dialog_message_ok),
                    )
                }
            }
        }

        override fun onUpdateAvailable(installSource: AppUpdater.InstallSource) {
            activity.runOnUiThread {
                showDownloadDialog(
                    installSource,
                    activity.getString(R.string.download_update_dialog_title),
                    activity.getString(R.string.download_update_dialog_message),
                )
            }
        }

        override fun onUpdateQuotaExceeded(installSource: AppUpdater.InstallSource) {
            activity.runOnUiThread {
                showDownloadDialog(
                    installSource,
                    activity.getString(R.string.download_update_dialog_trylater_title),
                    activity.getString(R.string.download_update_dialog_trylater_message),
                )
            }
        }
    }

    fun unregister() {
        try {
            appUpdateManager.unregisterListener(installStateUpdatedListener)
        } catch (e: IllegalArgumentException) {
            Logger.w(LOG_TAG_DOWNLOAD, "Unregister receiver exception", e)
        }
    }

    fun initiateDownload() {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Constants.RETHINK_APP_DOWNLOAD_LINK.toUri()).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            showToastUiCentered(activity, activity.getString(R.string.no_browser_error), Toast.LENGTH_SHORT)
            Logger.w(Logger.LOG_TAG_VPN, "err opening rethink download link: ${e.message}", e)
        }
    }
}
