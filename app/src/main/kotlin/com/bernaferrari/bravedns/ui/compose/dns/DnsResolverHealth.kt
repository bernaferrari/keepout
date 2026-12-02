/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.dns

import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.net.doh.Transaction
import com.bernaferrari.bravedns.service.VpnController
import com.celzero.firestack.backend.Backend

internal fun resolverTransportId(type: AppConfig.DnsType) = when {
    type.isSystemDns() -> Backend.System
    type == AppConfig.DnsType.SMART_DNS -> Backend.Plus
    else -> Backend.Preferred
}

internal suspend fun readDnsResolverStatus(type: AppConfig.DnsType, dnsEnabled: Boolean): DnsResolverStatus {
    if (!dnsEnabled || !VpnController.hasTunnel() || VpnController.isAppPaused()) return DnsResolverStatus.Configured
    if (type.isSystemDns() || VpnController.pinnedState != null) return DnsResolverStatus.InUse
    val status = VpnController.getDnsStatus(resolverTransportId(type))
    if (!VpnController.hasTunnel() || VpnController.isAppPaused()) return DnsResolverStatus.Configured
    return classifyResolverStatus(status)
}

internal fun classifyResolverStatus(status: Int?): DnsResolverStatus {
    // Firestack returns the default transport when the preferred ID is absent.
    if (status == null) return DnsResolverStatus.UsingFallback
    return when (Transaction.Status.fromId(status)) {
        Transaction.Status.START,
        Transaction.Status.COMPLETE,
        Transaction.Status.BAD_QUERY -> DnsResolverStatus.InUse
        Transaction.Status.SEND_FAIL,
        Transaction.Status.TRANSPORT_ERROR,
        Transaction.Status.NO_RESPONSE,
        Transaction.Status.BAD_RESPONSE,
        Transaction.Status.CLIENT_ERROR,
        Transaction.Status.INTERNAL_ERROR -> DnsResolverStatus.Unreachable
    }
}
