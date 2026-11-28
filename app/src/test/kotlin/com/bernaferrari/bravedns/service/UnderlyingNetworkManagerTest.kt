package com.bernaferrari.bravedns.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnderlyingNetworkManagerTest {
    @Test
    fun onLostResetsNetworkState() {
        val fixture = Fixture()
        val network = mockk<Network>()
        fixture.set("_activeNetwork", network)
        fixture.set("_isNetworkValid", true)
        fixture.set("_hasIpv4", true)
        fixture.set("_hasIpv6", true)
        fixture.set("_networkCapabilities", mockk<NetworkCapabilities>())

        fixture.callback().onLost(network)

        fixture.assertReset()
    }

    @Test
    fun onUnavailableResetsNetworkState() {
        val fixture = Fixture()
        fixture.set("_activeNetwork", mockk<Network>())
        fixture.set("_isNetworkValid", true)
        fixture.set("_hasIpv4", true)
        fixture.set("_hasIpv6", true)
        fixture.set("_networkCapabilities", mockk<NetworkCapabilities>())

        fixture.callback().onUnavailable()

        fixture.assertReset()
    }

    @Test
    fun cleanupResetsNetworkState() {
        val fixture = Fixture()
        fixture.set("_activeNetwork", mockk<Network>())
        fixture.set("_isNetworkValid", true)
        fixture.set("_hasIpv4", true)
        fixture.set("_hasIpv6", true)
        fixture.set("_networkCapabilities", mockk<NetworkCapabilities>())

        fixture.manager.cleanup()

        fixture.assertReset()
    }

    private class Fixture {
        private val connectivityManager = mockk<ConnectivityManager>()
        private var callback: ConnectivityManager.NetworkCallback? = null
        val manager: UnderlyingNetworkManager

        init {
            val context = mockk<Context>()
            every { context.getSystemService(Context.CONNECTIVITY_SERVICE) } returns connectivityManager
            every {
                connectivityManager.registerNetworkCallback(
                    any<NetworkRequest>(),
                    any<ConnectivityManager.NetworkCallback>(),
                )
            } answers {
                callback = secondArg()
            }
            every {
                connectivityManager.unregisterNetworkCallback(any<ConnectivityManager.NetworkCallback>())
            } answers {}
            manager = UnderlyingNetworkManager(context)
            manager.initialize()
        }

        fun callback(): ConnectivityManager.NetworkCallback = requireNotNull(callback)

        fun set(name: String, value: Any?) {
            val field = UnderlyingNetworkManager::class.java.getDeclaredField(name)
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (field.get(manager) as MutableStateFlow<Any?>).value = value
        }

        fun assertReset() {
            assertNull(manager.activeNetwork.value)
            assertFalse(manager.isNetworkValid.value)
            assertFalse(manager.hasIpv4.value)
            assertFalse(manager.hasIpv6.value)
            assertNull(manager.networkCapabilities.value)
        }
    }
}
