/*
 * Copyright 2024 RethinkDNS and its authors
 *
 * Android state and resources -> the common Home renderer's inputs: the UI state with its labels
 * resolved, and the screen's strings (plurals included).
 */
package com.bernaferrari.bravedns.ui.compose.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.ui.compose.common.AppIcon
import com.bernaferrari.bravedns.ui.compose.dns.DnsResolverStatus
import java.text.NumberFormat

@Composable
internal fun HomeScreenUiState.toCommonUiState() = RethinkHomeUiState(
    isVpnActive = isVpnActive,
    startPending = startPending,
    waiting = protectionStatus == HomeProtectionStatus.Waiting,
    networkLogsCount = networkLogsCount,
    dnsLogsCount = dnsLogsCount,
    protectionStatus = if (dnsDegraded) stringResource(R.string.home_dns_degraded) else protectionStatusLabel(protectionStatus),
    isProtectionFailing = isProtectionFailing || dnsDegraded,
    logsEnabled = logsEnabled,
    allowedToday = allowedToday,
    blockedToday = blockedToday,
    dnsBlockedToday = dnsBlockedToday,
    topBlocked = topBlocked.map { app ->
        RethinkHomeBlockedApp(
            id = app.uid.toString(),
            label = app.appName.ifBlank { app.packageName },
            count = app.count,
            icon = { AppIcon(app.packageName, appName = app.appName, size = Dp.Unspecified) },
        )
    },
    dnsLine = dnsLine(),
    isPaused = isPaused,
    pausedDetail = if (pauseRemainingMillis > 0) {
        stringResource(R.string.home_paused_left, formatPauseRemaining(pauseRemainingMillis))
    } else {
        stringResource(R.string.home_paused_until_resumed)
    },
    pauseTimed = pauseRemainingMillis > 0,
    pauseCanShorten = canShortenPause(pauseRemainingMillis),
)

private val HomeScreenUiState.dnsDegraded: Boolean
    get() = protectionStatus == HomeProtectionStatus.Protected &&
        (health == HomeHealthIssue.DnsFailing || health == HomeHealthIssue.PrivateDnsOverride)

@Composable
private fun HomeScreenUiState.dnsLine(): String {
    if (isPaused || health == HomeHealthIssue.PrivateDnsOverride) return ""
    if (dnsStatus == DnsResolverStatus.UsingFallback && health == HomeHealthIssue.DnsFailing) {
        return stringResource(R.string.dns_hero_using_fallback)
    }
    if (dnsName.isBlank()) return ""
    val presets = mapOf(
        "adult" to stringResource(R.string.home_dns_preset_family),
        "social media" to stringResource(R.string.home_dns_preset_social_media),
        "plus" to stringResource(R.string.home_dns_preset_custom),
    )
    val label = homeDnsLabel(dnsName, dnsIsKeepout, stringResource(R.string.home_dns_keepout), presets)
    return stringResource(R.string.home_dns_line, label)
}

@Composable
private fun protectionStatusLabel(status: HomeProtectionStatus?): String {
    if (status == null) return ""
    return stringResource(
        when (status) {
            HomeProtectionStatus.Protected -> R.string.home_protected
            HomeProtectionStatus.Failing -> R.string.home_reconnecting
            HomeProtectionStatus.Waiting -> R.string.lbl_starting
            HomeProtectionStatus.Exposed -> R.string.status_exposed
            HomeProtectionStatus.NoNetwork -> R.string.status_no_network
            HomeProtectionStatus.Paused -> R.string.home_paused
        }
    )
}

@Composable
internal fun androidHomeStrings() = RethinkHomeStrings(
    productName = stringResource(R.string.app_name),
    protected = stringResource(R.string.home_protected),
    notActive = stringResource(R.string.home_not_active),
    start = stringResource(R.string.lbl_start),
    stop = stringResource(R.string.home_stop_protection),
    protectionOptions = stringResource(R.string.home_protection_options),
    inactiveSubtitle = stringResource(R.string.home_inactive_subtitle),
    connections = stringResource(R.string.home_connections),
    dnsQueries = stringResource(R.string.home_dns_queries),
    networkProtection = stringResource(R.string.home_network_protection),
    live = stringResource(R.string.home_live),
    offline = stringResource(R.string.home_offline),
    reconnecting = stringResource(R.string.home_reconnecting),
    activityTitle = stringResource(R.string.home_activity_title),
    activitySubtitle = stringResource(R.string.home_activity_subtitle),
    last24Hours = stringResource(R.string.home_last_24_hours),
    allowed = stringResource(R.string.lbl_allowed),
    blocked = stringResource(R.string.lbl_blocked),
    stoppedAtDns = stoppedAtDnsLabel(),
    stoppedMost = stringResource(R.string.home_stopped_most),
    nothingStopped = stringResource(R.string.home_no_app_connections_blocked),
    loggingOff = stringResource(R.string.logs_disabled_title),
    seeStatistics = stringResource(R.string.home_see_statistics),
    blockedCount = blockedCountLabel(),
    formatCount = homeCountFormatter(),
    paused = stringResource(R.string.home_paused),
    pause = stringResource(R.string.home_pause),
    pauseFifteenMinutes = stringResource(R.string.home_pause_15_minutes),
    pauseOneHour = stringResource(R.string.home_pause_1_hour),
    pauseUntilResumed = stringResource(R.string.home_pause_until_resumed),
    pauseRemoveFifteenMinutes = stringResource(R.string.home_pause_remove_15_minutes),
    pauseRemoveFifteenMinutesDescription = stringResource(R.string.home_pause_remove_15_minutes_description),
    pauseAddFifteenMinutes = stringResource(R.string.home_pause_add_15_minutes),
    pauseAddFifteenMinutesDescription = stringResource(R.string.home_pause_add_15_minutes_description),
    pauseNoTimer = stringResource(R.string.home_pause_no_timer),
    pauseNoTimerDescription = stringResource(R.string.home_pause_no_timer_description),
    pauseResumeInFifteenMinutesDescription = stringResource(R.string.home_pause_resume_in_15_minutes),
    pauseResumeInOneHourDescription = stringResource(R.string.home_pause_resume_in_1_hour),
    resume = stringResource(R.string.home_resume),
    openDns = stringResource(R.string.home_open_dns),
)

@Composable
private fun stoppedAtDnsLabel(): (Long) -> String {
    val resources = LocalResources.current
    return { count -> resources.getQuantityString(R.plurals.home_stopped_at_dns_count, count.toInt(), count.toInt()) }
}

@Composable
private fun blockedCountLabel(): (Long) -> String {
    val resources = LocalResources.current
    return { count -> resources.getQuantityString(R.plurals.home_blocked_count, count.toInt(), count.toInt()) }
}

@Composable
private fun homeCountFormatter(): (Long) -> String {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    return { count -> formatter.format(count) }
}
