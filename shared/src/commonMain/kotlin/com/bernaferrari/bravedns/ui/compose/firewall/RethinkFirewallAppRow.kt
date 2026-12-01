@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)
@file:Suppress("TooManyFunctions")

/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.firewall

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bernaferrari.bravedns.ui.compose.apps.DiagonalWipeIcon
import com.bernaferrari.bravedns.ui.compose.components.RethinkFastScrollerMark
import com.bernaferrari.bravedns.ui.compose.theme.CardPosition
import com.bernaferrari.bravedns.ui.compose.theme.LocalRethinkMotion
import com.bernaferrari.bravedns.ui.compose.theme.RethinkPill
import com.bernaferrari.bravedns.ui.compose.theme.RethinkPillDefaults
import com.bernaferrari.bravedns.ui.compose.theme.RethinkPillSize
import com.bernaferrari.bravedns.ui.compose.theme.RethinkStatusColors
import com.bernaferrari.bravedns.ui.compose.theme.SectionHeader
import com.bernaferrari.bravedns.ui.compose.theme.SharedDimensions
import com.bernaferrari.bravedns.ui.compose.theme.rethinkGroupedListShape
import com.bernaferrari.bravedns.ui.compose.theme.rethinkGroupedRow
import com.bernaferrari.bravedns.ui.icons.MaterialSymbols

@Composable
internal fun RethinkFirewallAppRows(
    apps: List<RethinkFirewallApp>,
    state: LazyListState,
    sortOrder: RethinkAppSort,
    endGutter: Dp,
    query: String,
    strings: RethinkFirewallAppListStrings,
    selection: Set<String>?,
    appIcon: @Composable (RethinkFirewallApp) -> Unit,
    onAppClick: (RethinkFirewallApp) -> Unit,
    onAppLongClick: (RethinkFirewallApp) -> Unit,
    onWifiToggle: (RethinkFirewallApp) -> Unit,
    onMobileToggle: (RethinkFirewallApp) -> Unit,
) {
    val alphabetical = sortOrder == RethinkAppSort.Name
    val initials = if (alphabetical) apps.map(::appInitial) else List(apps.size) { "" }
    LazyColumn(
        state = state,
        contentPadding = PaddingValues(
            start = SharedDimensions.screenPaddingHorizontal,
            end = SharedDimensions.screenPaddingHorizontal + endGutter,
            top = SharedDimensions.spacingXs,
            bottom = SharedDimensions.spacing3xl,
        ),
    ) {
        apps.forEachIndexed { index, app ->
            val grouping = firewallAppGrouping(initials, index, alphabetical)
            val initial = grouping.initial
            if (grouping.startsSection) {
                // The same initial can legitimately appear in separate groups after filtering;
                // include the source position so LazyColumn never receives duplicate keys.
                stickyHeader(key = "firewall_header_${initial}_$index", contentType = "header") {
                    SectionHeader(
                        title = initial,
                        horizontalPadding = SharedDimensions.spacingLg,
                        modifier = Modifier.background(MaterialTheme.colorScheme.surface),
                    )
                }
            }
            // Rows group per letter: the first/last row of each letter gets the outer corners.
            val position = grouping.position
            item(key = app.id, contentType = "app") {
                RethinkFirewallAppRow(
                    app = firewallAppWithSortIdentity(app, sortOrder, strings),
                    query = query,
                    statusLabel = strings.statusLabel(app.status),
                    position = position,
                    selected = selection?.let { app.id in it },
                    appIcon = { appIcon(app) },
                    onClick = { onAppClick(app) },
                    onLongClick = { onAppLongClick(app) },
                    onWifiToggle = { onWifiToggle(app) },
                    onMobileToggle = { onMobileToggle(app) },
                    proxyLabel = strings.proxy,
                    wifiStateLabel = strings.wifiStateLabel(app.wifiBlocked),
                    mobileStateLabel = strings.mobileStateLabel(app.mobileBlocked),
                    wifiActionLabel = strings.wifiActionLabel(app.wifiBlocked),
                    mobileActionLabel = strings.mobileActionLabel(app.mobileBlocked),
                    temporaryAccessLabel = app.temporaryAccessMinutes?.invoke()?.let { strings.temporaryAccessLabel(it) },
                )
            }
        }
    }
}

@Composable
private fun RethinkFirewallAppRow(
    app: RethinkFirewallApp,
    query: String,
    statusLabel: String,
    position: CardPosition,
    /** Null outside Select mode; otherwise whether this row is checked. */
    selected: Boolean?,
    appIcon: @Composable () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onWifiToggle: () -> Unit,
    onMobileToggle: () -> Unit,
    proxyLabel: String,
    wifiStateLabel: String,
    mobileStateLabel: String,
    wifiActionLabel: String,
    mobileActionLabel: String,
    temporaryAccessLabel: String?,
) {
    val motion = LocalRethinkMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !motion.reducedMotion) .98f else 1f,
        animationSpec = if (motion.reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "firewall_app_row_scale",
    )
    val shape = rethinkGroupedListShape(position)
    val checked = selected == true
    val containerColor = when {
        checked -> MaterialTheme.colorScheme.secondaryContainer
        selected == null && LocalSelectedFirewallAppId.current == app.id -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    Surface(
        modifier = Modifier.scale(scale).rethinkGroupedRow(position),
        shape = shape,
        color = containerColor,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .firewallRowClick(selected, app.canToggleConnections, interaction, onClick, onLongClick)
                .padding(horizontal = SharedDimensions.spacingMd, vertical = SharedDimensions.spacingSm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm),
        ) {
            Box(Modifier.size(SharedDimensions.iconContainerMd).clip(RoundedCornerShape(SharedDimensions.iconContainerRadius)), contentAlignment = Alignment.Center) { appIcon() }
            RethinkFirewallAppRowLabels(app, query, statusLabel, proxyLabel, temporaryAccessLabel, Modifier.weight(1f))
            when {
                selected != null -> Checkbox(checked = checked, onCheckedChange = null, enabled = app.canToggleConnections)
                app.hasNetworkControls -> RethinkNetworkSegmentPair(
                    wifiBlocked = app.wifiBlocked,
                    mobileBlocked = app.mobileBlocked,
                    wifiDescription = wifiStateLabel,
                    mobileDescription = mobileStateLabel,
                    onWifiToggle = onWifiToggle,
                    onMobileToggle = onMobileToggle,
                    wifiActionLabel = wifiActionLabel,
                    mobileActionLabel = mobileActionLabel,
                )
            }
        }
    }
}

/** Select mode: the whole row is one checkbox. Otherwise tap opens the app, long-press selects. */
private fun Modifier.firewallRowClick(
    selected: Boolean?,
    enabled: Boolean,
    interaction: MutableInteractionSource,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
): Modifier = if (selected != null) {
    toggleable(
        value = selected,
        enabled = enabled,
        role = Role.Checkbox,
        interactionSource = interaction,
        indication = ripple(),
        onValueChange = { onClick() },
    )
} else {
    combinedClickable(
        interactionSource = interaction,
        indication = ripple(),
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

/** Name, technical identity, and the status/proxy/usage line of a firewall row. */
@Composable
private fun RethinkFirewallAppRowLabels(
    app: RethinkFirewallApp,
    query: String,
    statusLabel: String,
    proxyLabel: String,
    temporaryAccessLabel: String?,
    modifier: Modifier,
) {
    val accent = statusColor(app.status, app.wifiBlocked || app.mobileBlocked)
    val usage = app.dataUsage?.takeIf { it.isNotBlank() }
    val hasSupportingLine = statusLabel.isNotBlank() || app.proxyEnabled || usage != null
    Column(modifier, verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingGridTile)) {
        Text(
            text = highlighted(
                app.appName.ifBlank { app.packageName },
                query,
                MaterialTheme.colorScheme.primary,
            ),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (app.hasInternetPermission) 1f else .42f),
            textDecoration = if (app.tombstoned) TextDecoration.LineThrough else null,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        app.technicalIdentity?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        temporaryAccessLabel?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = RethinkStatusColors.allowed,
            )
        }
        // One non-wrapping supporting line: status/proxy badges first, then usage, which
        // is the only part allowed to ellipsize.
        if (hasSupportingLine) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXs),
            ) {
                if (statusLabel.isNotBlank()) {
                    RethinkPill(statusLabel, colors = RethinkPillDefaults.status(accent), size = RethinkPillSize.Small)
                }
                if (app.proxyEnabled) {
                    RethinkPill(proxyLabel, colors = RethinkPillDefaults.tertiary(), size = RethinkPillSize.Small, fontWeight = FontWeight.SemiBold)
                }
                usage?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        }
    }
}

private val RethinkFirewallApp.hasNetworkControls: Boolean
    get() = canToggleConnections && status != RethinkFirewallAppStatus.Excluded

@Composable
internal fun RethinkNetworkColumnLabels(
    apps: List<RethinkFirewallApp>,
    selecting: Boolean,
    strings: RethinkFirewallAppListStrings,
    endGutter: Dp,
) {
    if (selecting || apps.none { it.hasNetworkControls }) return
    Row(
        Modifier.fillMaxWidth().padding(
            start = SharedDimensions.screenPaddingHorizontal,
            end = SharedDimensions.screenPaddingHorizontal + endGutter + SharedDimensions.spacingMd,
            top = SharedDimensions.spacingSm,
        ),
        horizontalArrangement = Arrangement.spacedBy(NetworkSegmentGap, Alignment.End),
        verticalAlignment = Alignment.Bottom,
    ) {
        listOf(strings.wifiColumn, strings.mobileColumn).forEach { label ->
            Text(
                text = label,
                modifier = Modifier.width(NetworkSegmentWidth),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Wi-Fi and mobile data as one connected button group: two segments sharing one pill
 * silhouette (fully round outer corners, tight inner ones, a 2dp gap). Allowed segments are
 * tonal; a blocked one fills with the error container and its inner corners round out, so the
 * state change is a colour and shape morph rather than a bubble popping in.
 */
@Composable
fun RethinkNetworkSegmentPair(
    wifiBlocked: Boolean,
    mobileBlocked: Boolean,
    /** What TalkBack reads for each segment: its state ("Wi‑Fi: blocked"), never the action. */
    wifiDescription: String,
    mobileDescription: String,
    onWifiToggle: () -> Unit,
    onMobileToggle: () -> Unit,
    modifier: Modifier = Modifier,
    /** "Allow on Wi‑Fi": announced as the double-tap action. */
    wifiActionLabel: String? = null,
    mobileActionLabel: String? = null,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(NetworkSegmentGap)) {
        RethinkNetworkSegment(wifiBlocked, MaterialSymbols.Filled.Wifi, MaterialSymbols.Filled.WifiOff, wifiDescription, wifiActionLabel, leading = true, onWifiToggle)
        RethinkNetworkSegment(mobileBlocked, MaterialSymbols.Filled.MobiledataArrows, MaterialSymbols.Filled.MobiledataOff, mobileDescription, mobileActionLabel, leading = false, onMobileToggle)
    }
}

@Composable
private fun RethinkNetworkSegment(
    blocked: Boolean,
    allowedIcon: ImageVector,
    blockedIcon: ImageVector,
    stateDescription: String,
    actionLabel: String?,
    leading: Boolean,
    onClick: () -> Unit,
) {
    val motion = LocalRethinkMotion.current
    val scheme = MaterialTheme.colorScheme
    val inner by animateDpAsState(
        targetValue = if (blocked) NetworkSegmentInnerBlocked else NetworkSegmentInner,
        animationSpec = if (motion.reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "networkSegmentCorner",
    )
    val container by androidx.compose.animation.animateColorAsState(
        targetValue = if (blocked) scheme.errorContainer else scheme.surfaceContainerHigh,
        animationSpec = if (motion.reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "networkSegmentColor",
    )
    val outer = NetworkSegmentHeight / 2
    val shape = if (leading) {
        RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner)
    } else {
        RoundedCornerShape(topStart = inner, bottomStart = inner, topEnd = outer, bottomEnd = outer)
    }
    Box(
        modifier = Modifier
            .size(width = NetworkSegmentWidth, height = SharedDimensions.touchTargetMin)
            .clickable(onClickLabel = actionLabel, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = stateDescription },
        contentAlignment = Alignment.Center,
    ) {
        Surface(shape = shape, color = container, modifier = Modifier.fillMaxWidth().height(NetworkSegmentHeight)) {
            Box(contentAlignment = Alignment.Center) {
                DiagonalWipeIcon(
                    blocked = blocked,
                    allowedIcon = allowedIcon,
                    blockedIcon = blockedIcon,
                    allowedTint = scheme.onSurfaceVariant,
                    blockedTint = scheme.onErrorContainer,
                    contentDescription = null,
                    modifier = Modifier.size(SharedDimensions.iconSizeSm),
                )
            }
        }
    }
}

private val NetworkSegmentWidth = 48.dp
private val NetworkSegmentHeight = 40.dp
private val NetworkSegmentGap = 2.dp
private val NetworkSegmentInner = 5.dp
private val NetworkSegmentInnerBlocked = 14.dp


@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
fun RethinkFirewallNetworkToggle(
    blocked: Boolean,
    allowedIcon: ImageVector,
    blockedIcon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val motion = LocalRethinkMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && !motion.reducedMotion) 0.96f else 1f,
        animationSpec = if (motion.reducedMotion) {
            snap()
        } else {
            spring(stiffness = androidx.compose.animation.core.Spring.StiffnessHigh)
        },
        label = "firewall_network_toggle_press",
    )
    // Hit box is 48.dp; visual bubble/icon stay 34 / 18.dp. Springs run only via
    // graphicsLayer so on/off never remeasure the row.
    val stateTransition = androidx.compose.animation.core.updateTransition(
        targetState = blocked,
        label = "firewall_network_toggle_state",
    )
    val unblockSpec: FiniteAnimationSpec<Float> = if (motion.reducedMotion) {
        snap()
    } else {
        keyframes {
            durationMillis = motion.durationFast + 100
            1f at 0
            1f at 64
            0.64f at 160
            0f at durationMillis
        }
    }
    val unblockScaleSpec: FiniteAnimationSpec<Float> = if (motion.reducedMotion) {
        snap()
    } else {
        keyframes {
            durationMillis = motion.durationFast + 100
            1f at 0
            1.1f at 64
            0.68f at 160
            0f at durationMillis
        }
    }
    val bubbleAlpha by stateTransition.animateFloat(
        transitionSpec = {
            if (true isTransitioningTo false) {
                unblockSpec
            } else {
                if (motion.reducedMotion) {
                    snap()
                } else {
                    spring(
                        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                        dampingRatio = 0.82f,
                    )
                }
            }
        },
        label = "firewall_network_toggle_bubble_alpha",
    ) { isBlocked -> if (isBlocked) 1f else 0f }
    val bubbleScale by stateTransition.animateFloat(
        transitionSpec = {
            if (true isTransitioningTo false) {
                unblockScaleSpec
            } else {
                if (motion.reducedMotion) {
                    snap()
                } else {
                    spring(stiffness = 640f, dampingRatio = 0.76f)
                }
            }
        },
        label = "firewall_network_toggle_bubble_scale",
    ) { isBlocked -> if (isBlocked) 1f else 0f }
    // Spring-scaled for weight; layout box stays 18.dp so the row never remeasures.
    val iconScale by stateTransition.animateFloat(
        transitionSpec = {
            if (motion.reducedMotion) {
                snap()
            } else {
                spring(
                    stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                )
            }
        },
        label = "firewall_network_toggle_icon_scale",
    ) { isBlocked -> if (isBlocked) 1f else 0.9f }
    val allowedTint = if (blocked) {
        MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.44f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val blockedTint = if (blocked) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
    }
    val blockedBackground = MaterialTheme.colorScheme.errorContainer
    Surface(
        onClick = onClick,
        modifier = Modifier
            .size(SharedDimensions.touchTargetMin)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            },
        shape = CircleShape,
        color = Color.Transparent,
        interactionSource = interactionSource,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .graphicsLayer {
                        alpha = bubbleAlpha
                        scaleX = bubbleScale
                        scaleY = bubbleScale
                    }
                    .clip(CircleShape)
                    .background(blockedBackground),
            )
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    },
            ) {
                DiagonalWipeIcon(
                    blocked = blocked,
                    allowedIcon = allowedIcon,
                    blockedIcon = blockedIcon,
                    allowedTint = allowedTint,
                    blockedTint = blockedTint,
                    contentDescription = contentDescription,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

private fun appInitial(app: RethinkFirewallApp): String {
    val source = app.appName.ifBlank { app.packageName }.trim()
    return source.firstOrNull()?.takeIf(Char::isLetter)?.uppercaseChar()?.toString() ?: "#"
}

fun rethinkFirewallScrollerMarks(apps: List<RethinkFirewallApp>): List<RethinkFastScrollerMark> {
    val marks = mutableListOf<RethinkFastScrollerMark>()
    var listIndex = 0
    var previous: String? = null
    apps.forEach { app ->
        val initial = appInitial(app)
        if (previous != initial) {
            marks += RethinkFastScrollerMark(initial, listIndex)
            listIndex++
            previous = initial
        }
        listIndex++
    }
    return marks
}

private fun highlighted(value: String, query: String, color: Color): AnnotatedString {
    val indices = findSubsequenceMatchIndices(value, query) ?: return AnnotatedString(value)
    if (indices.isEmpty()) return AnnotatedString(value)
    return buildAnnotatedString {
        value.forEachIndexed { index, char ->
            if (index in indices) {
                pushStyle(SpanStyle(color = color))
                append(char)
                pop()
            } else {
                append(char)
            }
        }
    }
}

private fun findSubsequenceMatchIndices(text: String, query: String): Set<Int>? {
    val needle = query.filterNot(Char::isWhitespace)
    if (needle.isEmpty()) return emptySet()
    val matched = mutableSetOf<Int>()
    var queryIndex = 0
    for (index in text.indices) {
        if (queryIndex >= needle.length) break
        if (text[index].equals(needle[queryIndex], ignoreCase = true)) {
            matched += index
            queryIndex++
        }
    }
    return if (queryIndex == needle.length) matched else null
}

@Composable
private fun statusColor(status: RethinkFirewallAppStatus, hasBlockedNetwork: Boolean): Color = when (status) {
    RethinkFirewallAppStatus.Allowed -> if (hasBlockedNetwork) RethinkStatusColors.mixed else RethinkStatusColors.allowed
    RethinkFirewallAppStatus.Blocked, RethinkFirewallAppStatus.Lockdown -> RethinkStatusColors.blocked
    RethinkFirewallAppStatus.Bypass, RethinkFirewallAppStatus.SkipAllFiltering, RethinkFirewallAppStatus.Excluded -> RethinkStatusColors.mixed
    RethinkFirewallAppStatus.Unknown -> RethinkStatusColors.idle
}
