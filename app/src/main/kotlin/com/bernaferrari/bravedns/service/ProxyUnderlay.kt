package com.bernaferrari.bravedns.service

import android.net.NetworkCapabilities

/** Only cached underlay capabilities establish Wi-Fi; neither an absent SSID nor noncellular implies it. */
internal fun ConnectionMonitor.UnderlyingNetworks?.isKnownWifi(ipv6: Boolean? = null): Boolean {
    val networks = this ?: return false
    val preferred = when (ipv6) {
        null -> networks.ipv4Net.firstOrNull() ?: networks.ipv6Net.firstOrNull()
        true -> networks.ipv6Net.firstOrNull()
        false -> networks.ipv4Net.firstOrNull()
    }
    val capabilities = preferred?.capabilities ?: networks.ipv4Net.firstOrNull()?.capabilities
        ?: networks.ipv6Net.firstOrNull()?.capabilities
    return capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
}

/**
 * With one default network Android chooses the transport. With explicit binding, any network
 * for the destination family may carry the socket if the preferred bind fails.
 */
internal fun ConnectionMonitor.UnderlyingNetworks?.canUseTransport(dst: String, transport: AppNetworkTransport): Boolean {
    val networks = this ?: return true
    val type = when (transport) {
        AppNetworkTransport.Wifi -> NetworkCapabilities.TRANSPORT_WIFI
        AppNetworkTransport.Mobile -> NetworkCapabilities.TRANSPORT_CELLULAR
    }
    val candidates = if (':' in dst || dst == "0.0.0.0") networks.ipv6Net else networks.ipv4Net
    if (networks.useActive || candidates.isEmpty()) {
        return networks.activeCapabilities.mayCarry(type)
    }
    return candidates.any { it.capabilities.mayCarry(type) } || networks.activeCapabilities?.mayCarry(type) == true
}

// A VPN-only or missing snapshot cannot yet rule out either restricted transport.
private fun NetworkCapabilities?.mayCarry(type: Int): Boolean =
    this == null || hasTransport(type) || (hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
        !hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
        !hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
