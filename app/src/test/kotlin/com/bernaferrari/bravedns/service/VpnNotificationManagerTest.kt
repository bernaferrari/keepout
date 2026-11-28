package com.bernaferrari.bravedns.service

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.data.AppConfig
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VpnNotificationManagerTest {
    @Test
    fun warningNotificationsCreateWarningChannelWithoutVpnFailureFirst() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val persistentState = mockk<PersistentState> {
            every { theme } returns 0
        }
        val manager = VpnNotificationManager(context, persistentState, mockk<AppConfig>(), { false }, { false })

        manager.showMemoryNotification()
        manager.showNwEngineNotification("network engine warning")

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(notificationManager.getNotificationChannel(VpnNotificationManager.WARNING_CHANNEL_ID))
    }
}
