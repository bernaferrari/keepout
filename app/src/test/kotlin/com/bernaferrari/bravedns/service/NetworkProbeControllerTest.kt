package com.bernaferrari.bravedns.service

import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.RouteInfo
import io.mockk.every
import io.mockk.mockk
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NetworkProbeControllerTest {
    private val controller = NetworkProbeController(
        mockk<ConnectivityManager>(relaxed = true),
        ConnectionMonitor.IpsAndUrlToProbe(emptyList(), emptyList(), emptyList(), emptyList()),
        redrive = {}
    )

    @Test
    fun `detectDefaultRouteProtocols detects ipv4 only`() {
        val routes = listOf(
            route("0.0.0.0", isDefault = true),
            route("2001:db8::1", isDefault = false)
        )

        assertEquals(true to false, controller.detectDefaultRouteProtocols(routes))
    }

    @Test
    fun `detectDefaultRouteProtocols detects ipv6 only`() {
        val routes = listOf(
            route("::", isDefault = true),
            route("192.0.2.1", isDefault = false)
        )

        assertEquals(false to true, controller.detectDefaultRouteProtocols(routes))
    }

    @Test
    fun `detectDefaultRouteProtocols detects dual stack in either order`() {
        val ipv4First = listOf(
            route("0.0.0.0", isDefault = true),
            route("::", isDefault = true),
            route("192.0.2.1", isDefault = false)
        )
        val ipv6First = listOf(
            route("::", isDefault = true),
            route("0.0.0.0", isDefault = true),
            route("2001:db8::1", isDefault = false)
        )

        assertEquals(true to true, controller.detectDefaultRouteProtocols(ipv4First))
        assertEquals(true to true, controller.detectDefaultRouteProtocols(ipv6First))
    }

    @Test
    fun `detectDefaultRouteProtocols ignores non default routes and empty input`() {
        assertEquals(false to false, controller.detectDefaultRouteProtocols(emptyList()))
        assertEquals(
            false to false,
            controller.detectDefaultRouteProtocols(
                listOf(
                    route("192.0.2.1", isDefault = false),
                    route("2001:db8::1", isDefault = false)
                )
            )
        )
    }

    private fun route(address: String, isDefault: Boolean): RouteInfo {
        val inetAddress = InetAddress.getByName(address)
        return mockk<RouteInfo>().also { route ->
            every { route.isDefaultRoute } returns isDefault
            every { route.destination } returns IpPrefix(inetAddress, 0)
        }
    }
}
