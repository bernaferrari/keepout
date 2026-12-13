/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.home

import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bernaferrari.bravedns.ui.compose.theme.CardPosition
import com.bernaferrari.bravedns.ui.compose.theme.LocalRethinkMotion
import com.bernaferrari.bravedns.ui.compose.theme.RethinkContainedCard
import com.bernaferrari.bravedns.ui.compose.theme.RethinkListGroup
import com.bernaferrari.bravedns.ui.compose.theme.RethinkListItem
import com.bernaferrari.bravedns.ui.compose.theme.RethinkStatusColors
import com.bernaferrari.bravedns.ui.compose.theme.SectionHeader
import com.bernaferrari.bravedns.ui.compose.theme.SharedDimensions
import com.bernaferrari.bravedns.ui.compose.theme.cardPositionFor
import com.bernaferrari.bravedns.ui.icons.MaterialSymbols

private val SplitBarHeight = 14.dp

/** A problem with what the hero says, and its one fix, in the error container. */
@Composable
internal fun HealthBanner(banner: RethinkHomeBanner) {
    val scheme = MaterialTheme.colorScheme
    RethinkContainedCard(
        color = scheme.errorContainer,
        contentColor = scheme.onErrorContainer,
        verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingMd),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingMd)) {
            Icon(MaterialSymbols.Filled.Warning, null, tint = scheme.error, modifier = Modifier.size(SharedDimensions.iconSizeMd))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXs)) {
                Text(banner.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                Text(banner.body, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(
                onClick = banner.onAction,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError),
            ) { Text(banner.actionLabel) }
        }
    }
}

/** The first start's success, or the deferred notification ask: one card, one or two actions. */
@Composable
internal fun HomeCard(card: RethinkHomeCard) {
    val scheme = MaterialTheme.colorScheme
    RethinkContainedCard(
        color = scheme.secondaryContainer,
        contentColor = scheme.onSecondaryContainer,
        verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingMd),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingMd)) {
            Box(
                Modifier.size(SharedDimensions.iconContainerMd).background(scheme.secondary, RoundedCornerShape(SharedDimensions.iconContainerRadius)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(card.icon, null, tint = scheme.onSecondary, modifier = Modifier.size(SharedDimensions.iconSizeSm))
            }
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXs)) {
                Text(card.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                Text(card.body, style = MaterialTheme.typography.bodyMedium)
            }
            if (card.onDismiss != null) {
                IconButton(onClick = card.onDismiss, modifier = Modifier.size(SharedDimensions.touchTargetMin).offset(x = SharedDimensions.spacingSm, y = -SharedDimensions.spacingSm)) {
                    Icon(MaterialSymbols.Filled.Close, card.dismissLabel)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (card.secondaryLabel != null && card.onSecondary != null) {
                TextButton(onClick = card.onSecondary, shapes = ButtonDefaults.shapes()) { Text(card.secondaryLabel) }
            }
            Button(onClick = card.onPrimary, shapes = ButtonDefaults.shapes()) { Text(card.primaryLabel) }
        }
    }
}


/** The last 24 hours: allowed vs blocked as numbers and as one split bar. */
@Composable
internal fun TodaySection(uiState: RethinkHomeUiState, strings: RethinkHomeStrings, onActivityClick: (() -> Unit)?) {
    Column {
        if (!uiState.logsEnabled) {
            SectionHeader(strings.last24Hours)
            RethinkListItem(
                headline = strings.loggingOff,
                leadingIcon = MaterialSymbols.Filled.Info,
                position = CardPosition.Single,
            )
            return@Column
        }
        // The app's one section header, so Home reads like every other screen.
        SectionHeader(strings.last24Hours, actionLabel = strings.seeStatistics, onAction = onActivityClick)
        Surface(shape = RoundedCornerShape(SharedDimensions.groupCornerRadius), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(SharedDimensions.spacingXl), verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingLg)) {
                Text(strings.connections, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingLg)) {
                    TodayMetric(strings.formatCount(uiState.allowedToday), strings.allowed, RethinkStatusColors.allowed, MaterialSymbols.Filled.CheckCircle, Modifier.weight(1f))
                    TodayMetric(strings.formatCount(uiState.blockedToday), strings.blocked, RethinkStatusColors.blocked, MaterialSymbols.Filled.DoNotDisturbOn, Modifier.weight(1f))
                }
                SplitBar(uiState.allowedToday, uiState.blockedToday)
                // DNS lookups are a separate count from the connections above: its own labelled
                // line, so "Blocked 122" over "259 stopped" doesn't read as a contradiction.
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Row(
                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm),
                ) {
                    Icon(MaterialSymbols.Filled.Dns, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(SharedDimensions.iconSizeSm))
                    Text(
                        strings.dnsQueries,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    BlockedCount(strings.blockedCount(uiState.dnsBlockedToday), uiState.dnsBlockedToday > 0)
                }
            }
        }
    }
}

@Composable
private fun TodayMetric(value: String, label: String, color: Color, icon: ImageVector, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXs)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXs)) {
            Icon(icon, null, tint = color, modifier = Modifier.size(SharedDimensions.iconSizeXs))
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            value,
            style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
            autoSize = TextAutoSize.StepBased(
                minFontSize = MaterialTheme.typography.titleSmall.fontSize,
                maxFontSize = MaterialTheme.typography.displaySmall.fontSize,
            ),
            fontWeight = FontWeight.Bold,
            color = color,
            maxLines = 1,
        )
    }
}

/** Allowed (green) and blocked (error) as one rounded bar with a small gap between the parts. */
@Composable
private fun SplitBar(allowed: Long, blocked: Long) {
    val total = (allowed + blocked).coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().height(SplitBarHeight), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (allowed + blocked == 0L) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest))
            return@Row
        }
        if (allowed > 0) Box(Modifier.weight(allowed.toFloat() / total).fillMaxHeight().clip(CircleShape).background(RethinkStatusColors.allowed))
        if (blocked > 0) Box(Modifier.weight(blocked.toFloat() / total).fillMaxHeight().clip(CircleShape).background(RethinkStatusColors.blocked))
    }
}

/**
 * "25 blocked" as plain text in the blocked colour: the red still marks it, without a solid block
 * per row outshouting the day's totals above.
 */
@Composable
private fun BlockedCount(text: String, any: Boolean) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = if (any) RethinkStatusColors.blocked else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/** The apps the firewall stopped most, each a row that opens its rules. */
@Composable
internal fun StoppedMostSection(apps: List<RethinkHomeBlockedApp>, strings: RethinkHomeStrings, onClick: ((String) -> Unit)?) {
    Column {
        SectionHeader(strings.stoppedMost)
        RethinkListGroup {
            if (apps.isEmpty()) {
                RethinkListItem(headline = strings.nothingStopped, leadingIcon = MaterialSymbols.Filled.Info, position = CardPosition.Single)
            }
            apps.forEachIndexed { index, app ->
                RethinkListItem(
                    headline = app.label,
                    leadingContent = {
                        Box(Modifier.size(SharedDimensions.iconContainerMd).clip(RoundedCornerShape(SharedDimensions.iconContainerRadius)), contentAlignment = Alignment.Center) {
                            app.icon?.invoke() ?: Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest))
                        }
                    },
                    trailing = { BlockedCount(strings.blockedCount(app.count), app.count > 0) },
                    position = cardPositionFor(index, apps.lastIndex),
                    onClick = onClick?.let { { it(app.id) } },
                )
            }
        }
    }
}

/** 1234567 → "1,234,567"; counts read faster grouped. */
internal fun formatGrouped(raw: Long): String {
    val digits = raw.coerceAtLeast(0).toString()
    return digits.reversed().chunked(3).joinToString(",").reversed()
}

/**
 * The web demo's ambient field behind Home: the protection flow, tinted by the same state.
 * Android Home is opaque and does not use it.
 */
@Composable
internal fun RethinkHomeAtmosphere(
    uiState: RethinkHomeUiState,
    modifier: Modifier = Modifier,
) {
    val state = uiState.visualState()
    val motion = LocalRethinkMotion.current
    val scheme = MaterialTheme.colorScheme
    val spec = if (motion.reducedMotion) snap<Float>() else MaterialTheme.motionScheme.defaultEffectsSpec()
    val active by animateFloatAsState(if (uiState.isVpnActive) 1f else 0f, spec, label = "atmosphereActive")
    val recovering by animateFloatAsState(if (state == ProtectionVisualState.Recovering) 1f else 0f, spec, label = "atmosphereRecovering")
    val phase = rememberTurn(!motion.reducedMotion)
    Box(modifier) {
        ProtectionFlowBackground(
            phase = { phase.value },
            activeProgress = active,
            recoveringProgress = recovering,
            accent = if (state == ProtectionVisualState.Recovering) scheme.error else scheme.primary,
            secondary = scheme.tertiary,
            field = scheme.primaryContainer,
            surface = scheme.surface,
            opacity = 0.56f,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** "14:32" under an hour, "1:02:05" above; what the paused hero shows beside "left". */
fun formatPauseRemaining(millis: Long): String {
    val totalSeconds = millis.coerceAtLeast(0) / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    val mm = minutes.toString().padStart(2, '0')
    val ss = seconds.toString().padStart(2, '0')
    return if (hours > 0) "$hours:$mm:$ss" else "$minutes:$ss"
}
