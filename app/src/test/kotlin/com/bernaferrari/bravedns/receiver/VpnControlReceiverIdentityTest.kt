package com.bernaferrari.bravedns.receiver

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.VpnController
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class VpnControlReceiverIdentityTest {
    @Test
    @Config(sdk = [34])
    fun `identity extras cannot replace missing platform identity on Android 14`() {
        assertForgedExtrasCannotAuthenticate()
    }

    @Test
    fun `unverified identity extras cannot authenticate on older Android`() {
        assertForgedExtrasCannotAuthenticate()
    }

    private fun assertForgedExtrasCannotAuthenticate() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val persistentState = mockk<PersistentState> {
            every { appTriggerPackages } returns context.packageName
        }
        runCatching { stopKoin() }
        startKoin { modules(module { single { persistentState } }) }
        mockkObject(VpnController)
        try {
            val intent = Intent().apply {
                action = "com.bernaferrari.bravedns.intent.action.VPN_STOP"
                putExtra("sender", context.packageName)
                putExtra(Intent.EXTRA_PACKAGE_NAME, context.packageName)
                putExtra(Intent.EXTRA_INTENT, context.packageName)
            }

            VpnControlReceiver().onReceive(context, intent)

            verify(exactly = 0) { VpnController.hasTunnel() }
            verify(exactly = 0) { VpnController.stop(any(), any(), any()) }
        } finally {
            unmockkObject(VpnController)
            stopKoin()
        }
    }
}
