package com.bernaferrari.bravedns.ui

import androidx.fragment.app.FragmentActivity
import com.bernaferrari.bravedns.NonStoreAppUpdater
import com.bernaferrari.bravedns.service.AppUpdater
import com.bernaferrari.bravedns.service.PersistentState
import io.mockk.clearMocks
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeUpdateCoordinatorTest {
    private val activity = mockk<FragmentActivity>(relaxed = true)
    private val persistentState = mockk<PersistentState>(relaxed = true)
    private val appUpdateManager = mockk<AppUpdater>(relaxed = true)
    private val nonStoreAppUpdater = mockk<NonStoreAppUpdater>(relaxed = true)
    private var downloadedCount = 0
    private val coordinator = HomeUpdateCoordinator(
        activity,
        persistentState,
        appUpdateManager,
        nonStoreAppUpdater,
        { _, _, _ -> },
        { downloadedCount++ }
    )

    @Test
    fun `in progress install states do not unregister listener`() {
        listOf(
            AppUpdater.InstallStatus.PENDING,
            AppUpdater.InstallStatus.DOWNLOADING,
            AppUpdater.InstallStatus.INSTALLING,
            AppUpdater.InstallStatus.UNKNOWN
        ).forEach { status ->
            coordinator.installStateUpdatedListener.onStateUpdate(AppUpdater.InstallState(status))
        }

        verify(exactly = 0) { appUpdateManager.unregisterListener(any()) }
        assertEquals(0, downloadedCount)
    }

    @Test
    fun `downloaded install state invokes downloaded callback without unregistering`() {
        coordinator.installStateUpdatedListener.onStateUpdate(
            AppUpdater.InstallState(AppUpdater.InstallStatus.DOWNLOADED)
        )

        assertEquals(1, downloadedCount)
        verify(exactly = 0) { appUpdateManager.unregisterListener(any()) }
    }

    @Test
    fun `terminal install states unregister listener`() {
        listOf(
            AppUpdater.InstallStatus.FAILED,
            AppUpdater.InstallStatus.CANCELED,
            AppUpdater.InstallStatus.INSTALLED
        ).forEach { status ->
            clearMocks(appUpdateManager)
            coordinator.installStateUpdatedListener.onStateUpdate(AppUpdater.InstallState(status))
            verify(exactly = 1) { appUpdateManager.unregisterListener(coordinator.installStateUpdatedListener) }
        }
    }
}
