package com.bernaferrari.bravedns.service

/** Independent effects of connecting an underlay. A Wi-Fi change alone only refreshes proxies. */
internal data class VpnNetworkUpdate(
    val resetDns: Boolean,
    val restartTunnel: Boolean,
    val refreshProxies: Boolean,
)

internal fun BraveVPNService.NetworkChanges.updateForConnection(
    automaticRoutes: Boolean,
    forceRestart: Boolean,
): VpnNetworkUpdate {
    val routes = automaticRoutes && routesChanged
    return VpnNetworkUpdate(
        resetDns = routes || netChanged,
        restartTunnel = forceRestart || mtuChanged || routes,
        refreshProxies = netChanged || ssidChanged,
    )
}
