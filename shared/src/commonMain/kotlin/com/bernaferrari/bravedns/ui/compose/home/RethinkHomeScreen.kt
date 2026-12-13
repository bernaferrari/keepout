@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

/*
 * Copyright 2026 RethinkDNS and its authors
 *
 * Home answers two questions at a glance, in this order of weight:
 *  1. Am I protected? One coloured hero: a shape-morphing mark, the state in emphasized display
 *     type, the DNS in use as a tappable line, and the controls (Start; or Pause ▾ · Stop; or
 *     Resume · Stop while paused, with the pause's time adjustable in place). A health banner above it says when protection isn't doing
 *     what the hero claims (another always-on VPN, Private DNS, a resolver that isn't answering),
 *     each with its fix; one card below it marks the first start or asks for notifications.
 *  2. What is it doing? The last 24 hours as allowed vs blocked, with a split bar, the lookups
 *     the DNS stopped, and the apps that were stopped most (each one opens its detail).
 * Apps and Activity are tabs, so Home no longer repeats them as tiles.
 * Phones stack these; wide windows put the hero in one pane and the activity in the other.
 */
package com.bernaferrari.bravedns.ui.compose.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.bernaferrari.bravedns.ui.compose.common.RethinkAdaptiveWidth
import com.bernaferrari.bravedns.ui.compose.common.RethinkWindowBreakpoints
import com.bernaferrari.bravedns.ui.compose.common.isExpanded
import com.bernaferrari.bravedns.ui.compose.theme.LocalRethinkMotion
import com.bernaferrari.bravedns.ui.compose.theme.RethinkLargeTopBar
import com.bernaferrari.bravedns.ui.compose.theme.RethinkPill
import com.bernaferrari.bravedns.ui.compose.theme.RethinkPillColors
import com.bernaferrari.bravedns.ui.compose.theme.RethinkPillSize
import com.bernaferrari.bravedns.ui.compose.theme.RethinkStatusColors
import com.bernaferrari.bravedns.ui.compose.theme.SharedDimensions

/** An app the firewall stopped, with how many of its connections were blocked. */
data class RethinkHomeBlockedApp(
    val id: String,
    val label: String,
    val count: Long,
    val icon: (@Composable () -> Unit)? = null,
)

data class RethinkHomeUiState(
    val isVpnActive: Boolean = false,
    val logsEnabled: Boolean = true,
    val networkLogsCount: Long = 0,
    val dnsLogsCount: Long = 0,
    val protectionStatus: String = "",
    val isProtectionFailing: Boolean = false,
    /** Connections in the last 24 hours, by verdict. */
    val allowedToday: Long = 0,
    val blockedToday: Long = 0,
    /** DNS lookups the blocklists stopped in the last 24 hours. */
    val dnsBlockedToday: Long = 0,
    val topBlocked: List<RethinkHomeBlockedApp> = emptyList(),
    /** The resolver in use, shown in the hero while protected. */
    val dnsName: String = "",
    /** The hero's DNS line ("DNS: Keepout · Default"); falls back to [dnsName] when blank. */
    val dnsLine: String = "",
    val isPaused: Boolean = false,
    /** The paused hero's subtitle: time left (or "until you resume") and what still applies. */
    val pausedDetail: String = "",
    /** The pause has a countdown; false while paused means it lasts until resumed. */
    val pauseTimed: Boolean = false,
    /** More than 15 minutes are left, so "−15 min" can't end the pause outright. */
    val pauseCanShorten: Boolean = false,
    val startPending: Boolean = false,
    val waiting: Boolean = false,
)

/** How long the hero's Pause menu pauses protection. */
enum class RethinkPauseChoice { FifteenMinutes, OneHour, UntilResumed }

/**
 * Changes to a pause in progress, from the paused hero: a timed pause moves by 15 minutes or
 * drops its timer; one that lasts until resumed gets a timer (15 minutes or an hour from now).
 */
enum class RethinkPauseAdjustment { RemoveFifteenMinutes, AddFifteenMinutes, UntilResumed, FifteenMinutes, OneHour }

/**
 * A problem that makes the hero's state untrue or unreachable (a conflicting always-on VPN,
 * Private DNS overriding Keepout, a resolver that isn't answering), with the one action that fixes it.
 */
data class RethinkHomeBanner(
    val title: String,
    val body: String,
    val actionLabel: String,
    val onAction: () -> Unit,
)

/**
 * A one-off card after the activity summary (the first start's "You're protected", the deferred notification
 * ask): a primary action, an optional quiet one, and an optional dismiss.
 */
data class RethinkHomeCard(
    val title: String,
    val body: String,
    val icon: ImageVector,
    val primaryLabel: String,
    val onPrimary: () -> Unit,
    val secondaryLabel: String? = null,
    val onSecondary: (() -> Unit)? = null,
    val dismissLabel: String? = null,
    val onDismiss: (() -> Unit)? = null,
)

data class RethinkHomeStrings(
    val productName: String,
    val protected: String,
    val notActive: String,
    val start: String,
    val stop: String,
    val inactiveSubtitle: String,
    val connections: String,
    val dnsQueries: String,
    val networkProtection: String,
    val live: String,
    val offline: String,
    val reconnecting: String,
    val activityTitle: String,
    val activitySubtitle: String,
    val last24Hours: String = "Last 24 hours",
    val allowed: String = "Allowed",
    val blocked: String = "Blocked",
    val stoppedAtDns: (Long) -> String = { if (it == 1L) "$it lookup stopped at the DNS" else "${formatGrouped(it)} lookups stopped at the DNS" },
    val stoppedMost: String = "Stopped most",
    val nothingStopped: String = "No apps had connections blocked.",
    val loggingOff: String = "Logging is off",
    val seeStatistics: String = "Statistics",
    val blockedCount: (Long) -> String = { "$it blocked" },
    val formatCount: (Long) -> String = ::formatGrouped,
    val paused: String = "Paused",
    val pause: String = "Pause",
    val pauseFifteenMinutes: String = "15 minutes",
    val pauseOneHour: String = "1 hour",
    val pauseUntilResumed: String = "Until I resume",
    val pauseRemoveFifteenMinutes: String = "\u221215 min",
    val pauseRemoveFifteenMinutesDescription: String = "15 minutes less",
    val pauseAddFifteenMinutes: String = "+15 min",
    val pauseAddFifteenMinutesDescription: String = "15 minutes more",
    val pauseNoTimer: String = "No timer",
    val pauseNoTimerDescription: String = "Pause until I resume",
    val pauseResumeInFifteenMinutesDescription: String = "Resume in 15 minutes",
    val pauseResumeInOneHourDescription: String = "Resume in 1 hour",
    val resume: String = "Resume",
    val openDns: String = "Open DNS settings",
    val protectionOptions: String = "Protection options",
)


@Composable
fun RethinkHomeScreen(
    uiState: RethinkHomeUiState,
    strings: RethinkHomeStrings,
    onStartStopClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Kept for hosts that draw their own background; Home itself is opaque now. */
    @Suppress("UNUSED_PARAMETER") showAtmosphere: Boolean = true,
    /** Opens the full breakdown (Activity › Insights); null hides the link. */
    onActivityClick: (() -> Unit)? = null,
    /** Opens DNS from the hero's DNS line; null leaves the line as plain text. */
    onDnsClick: (() -> Unit)? = null,
    onBlockedAppClick: ((String) -> Unit)? = null,
    /** Pauses protection through the active hero menu. */
    onPause: ((RethinkPauseChoice) -> Unit)? = null,
    onResume: (() -> Unit)? = null,
    /** Changes the time left on a pause; null hides the paused hero's adjustments. */
    onAdjustPause: ((RethinkPauseAdjustment) -> Unit)? = null,
    banner: RethinkHomeBanner? = null,
    card: RethinkHomeCard? = null,
) {
    val visualState = uiState.visualState()
    // The same large title as Stats and Settings, collapsing as the page scrolls. The hero says the
    // state in display type, so the status pill only joins the bar once it has collapsed, beside the
    // small title, instead of floating alone above the large one.
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val barCollapsed by remember { derivedStateOf { scrollBehavior.state.collapsedFraction > 0.9f } }
    val reducedMotion = LocalRethinkMotion.current.reducedMotion
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            RethinkLargeTopBar(
                title = strings.productName,
                scrollBehavior = scrollBehavior,
                actions = {
                    AnimatedVisibility(
                        visible = barCollapsed,
                        enter = if (reducedMotion) EnterTransition.None else fadeIn() + scaleIn(initialScale = 0.9f),
                        exit = if (reducedMotion) ExitTransition.None else fadeOut() + scaleOut(targetScale = 0.9f),
                    ) {
                        HomeStatus(strings, visualState, uiState.protectionStatus, Modifier.padding(end = SharedDimensions.spacingMd))
                    }
                },
            )
        },
    ) { insets ->
        RethinkAdaptiveWidth(Modifier.fillMaxSize().padding(insets)) { widthClass ->
            val hero: @Composable (Modifier) -> Unit = { heroModifier ->
                ProtectionHero(uiState, strings, visualState, widthClass, onStartStopClick, onPause, onResume, onAdjustPause, onDnsClick, heroModifier)
            }
            val activity: @Composable ColumnScope.() -> Unit = {
                TodaySection(uiState, strings, onActivityClick)
                card?.let { HomeCard(it) }
                if (uiState.logsEnabled) {
                    StoppedMostSection(uiState.topBlocked, strings, onBlockedAppClick)
                }
            }
            if (widthClass.isExpanded) {
                Row(
                    Modifier.fillMaxSize().padding(SharedDimensions.spacingXl),
                    horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXl),
                ) {
                    hero(Modifier.weight(1f).fillMaxHeight())
                    Column(
                        Modifier.weight(1.05f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXl),
                    ) {
                        banner?.let { HealthBanner(it) }
                        activity()
                    }
                }
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier
                            .widthIn(max = RethinkWindowBreakpoints.ContentMax)
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(
                                start = SharedDimensions.screenPaddingHorizontal,
                                end = SharedDimensions.screenPaddingHorizontal,
                                top = SharedDimensions.screenContentTop,
                                bottom = SharedDimensions.spacingLg,
                            ),
                        verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXl),
                    ) {
                        hero(Modifier.fillMaxWidth())
                        banner?.let { HealthBanner(it) }
                        activity()
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeStatus(strings: RethinkHomeStrings, state: ProtectionVisualState, status: String, modifier: Modifier = Modifier) {
    RethinkPill(
        text = when (state) {
            ProtectionVisualState.Protected -> strings.live
            ProtectionVisualState.Recovering -> status.ifBlank { strings.reconnecting }
            ProtectionVisualState.Paused -> strings.paused
            ProtectionVisualState.Starting -> status
            ProtectionVisualState.Off -> strings.offline
        },
        colors = RethinkPillColors(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface),
        size = RethinkPillSize.Large,
        dotColor = when (state) {
            ProtectionVisualState.Protected -> RethinkStatusColors.allowed
            ProtectionVisualState.Recovering -> MaterialTheme.colorScheme.error
            ProtectionVisualState.Paused -> MaterialTheme.colorScheme.secondary
            ProtectionVisualState.Starting -> MaterialTheme.colorScheme.primary
            ProtectionVisualState.Off -> MaterialTheme.colorScheme.outline
        },
        modifier = modifier,
    )
}
