/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.dns

enum class DnsResolverStatus {
    Configured, InUse, UsingFallback, Unreachable;

    val hasIssue: Boolean get() = this == UsingFallback || this == Unreachable
}
