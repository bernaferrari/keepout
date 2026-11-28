@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)
@file:Suppress("TooManyFunctions", "MatchingDeclarationName")

/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toPath
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph
import com.bernaferrari.bravedns.ui.compose.common.WindowWidthClass
import com.bernaferrari.bravedns.ui.compose.common.isExpanded
import com.bernaferrari.bravedns.ui.compose.theme.LocalRethinkMotion
import com.bernaferrari.bravedns.ui.compose.theme.SharedDimensions
import com.bernaferrari.bravedns.ui.icons.MaterialSymbols

internal enum class ProtectionVisualState { Protected, Recovering, Paused, Off }

private const val MARK_TURN_MILLIS = 24_000
private val MarkSizeCompact = 72.dp
private val MarkSizeExpanded = 232.dp
private val HeroCorner = 40.dp
/** Inner corners of the hero's connected button pair (M3 Expressive connected group). */
private val ConnectedInnerCorner = 8.dp

private data class HeroColors(val container: Color, val content: Color, val mark: Color, val onMark: Color, val halo: Color)

@Composable
private fun heroColors(state: ProtectionVisualState): HeroColors {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalRethinkMotion.current
    // The brand palette keeps primaryContainer at the seed's own bright tone in dark theme too; the
    // secondary container is the same hue at a dark tone, so the hero dims with the rest of the UI.
    val dark = scheme.surface.luminance() < 0.5f
    val heroContainer = if (dark) scheme.secondaryContainer else scheme.primaryContainer
    val onHeroContainer = if (dark) scheme.onSecondaryContainer else scheme.onPrimaryContainer
    val target = when (state) {
        ProtectionVisualState.Protected -> HeroColors(heroContainer, onHeroContainer, scheme.primary, scheme.onPrimary, onHeroContainer.copy(alpha = 0.12f))
        ProtectionVisualState.Recovering -> HeroColors(scheme.errorContainer, scheme.onErrorContainer, scheme.error, scheme.onError, scheme.onErrorContainer.copy(alpha = 0.12f))
        // Paused is neutral, like off, so Resume (the call to action) carries the colour.
        ProtectionVisualState.Paused -> HeroColors(scheme.surfaceContainerHigh, scheme.onSurface, scheme.secondaryContainer, scheme.onSecondaryContainer, scheme.outlineVariant.copy(alpha = 0.5f))
        ProtectionVisualState.Off -> HeroColors(scheme.surfaceContainerHigh, scheme.onSurface, scheme.surfaceContainerHighest, scheme.onSurfaceVariant, scheme.outlineVariant.copy(alpha = 0.5f))
    }
    val spec: AnimationSpec<Color> = if (motion.reducedMotion) snap() else MaterialTheme.motionScheme.defaultEffectsSpec()
    val container by animateColorAsState(target.container, spec, label = "heroContainer")
    val content by animateColorAsState(target.content, spec, label = "heroContent")
    val mark by animateColorAsState(target.mark, spec, label = "heroMark")
    val onMark by animateColorAsState(target.onMark, spec, label = "heroOnMark")
    val halo by animateColorAsState(target.halo, spec, label = "heroHalo")
    return HeroColors(container, content, mark, onMark, halo)
}

/** The protection state as one coloured hero: mark, state, DNS line, controls. */
@Composable
internal fun ProtectionHero(
    uiState: RethinkHomeUiState,
    strings: RethinkHomeStrings,
    state: ProtectionVisualState,
    widthClass: WindowWidthClass,
    onStartStopClick: () -> Unit,
    onPause: ((RethinkPauseChoice) -> Unit)?,
    onResume: (() -> Unit)?,
    onAdjustPause: ((RethinkPauseAdjustment) -> Unit)?,
    onDnsClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = heroColors(state)
    val expanded = widthClass.isExpanded
    val status = uiState.heroStatus(strings)
    val subtitle = when (state) {
        ProtectionVisualState.Protected, ProtectionVisualState.Recovering -> ""
        ProtectionVisualState.Paused -> uiState.pausedDetail
        ProtectionVisualState.Off -> strings.inactiveSubtitle
    }
    Surface(modifier = modifier, shape = RoundedCornerShape(HeroCorner), color = colors.container, contentColor = colors.content) {
        Column(
            Modifier.padding(if (expanded) SharedDimensions.spacing2xl else SharedDimensions.spacingXl),
        ) {
            HeroHead(status, state, colors, expanded)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(SharedDimensions.spacingMd))
                Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = colors.content.copy(alpha = 0.82f))
            }
            if (state == ProtectionVisualState.Paused && onAdjustPause != null) {
                Spacer(Modifier.height(SharedDimensions.spacingSm))
                PauseAdjustments(uiState, strings, colors, onAdjustPause)
            }
            val dnsLine = uiState.dnsLine.ifBlank { uiState.dnsName }
            if (state != ProtectionVisualState.Off && dnsLine.isNotBlank()) {
                HeroDnsLine(dnsLine, colors.content, strings.openDns, onDnsClick)
            } else {
                Spacer(Modifier.height(SharedDimensions.spacingSm))
            }
            Spacer(Modifier.height(SharedDimensions.spacingMd))
            HeroControls(uiState, strings, status, colors, onStartStopClick, onPause, onResume)
        }
    }
}

private fun RethinkHomeUiState.heroStatus(strings: RethinkHomeStrings): String = protectionStatus.ifBlank {
    when {
        isVpnActive && isPaused -> strings.paused
        isVpnActive && isProtectionFailing -> strings.reconnecting
        isVpnActive -> strings.protected
        else -> strings.notActive
    }
}

/** The mark and the state: stacked in a wide pane, side by side on a phone so the hero stays a summary. */
@Composable
private fun ColumnScope.HeroHead(status: String, state: ProtectionVisualState, colors: HeroColors, expanded: Boolean) {
    val titleStyle = (if (expanded) MaterialTheme.typography.displayLarge else MaterialTheme.typography.headlineLarge).copy(
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = if (expanded) (-1).sp else (-0.5).sp,
        lineHeight = if (expanded) 60.sp else 36.sp,
    )
    val title: @Composable (Modifier) -> Unit = { titleModifier ->
        Text(
            text = status,
            style = titleStyle,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = titleModifier.semantics { heading() },
        )
    }
    if (expanded) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            ProtectionMark(state, colors, MarkSizeExpanded)
        }
        title(Modifier)
    } else {
        val minHeight = if (state == ProtectionVisualState.Protected || state == ProtectionVisualState.Recovering) {
            // A wrapped active status must leave the DNS link and controls at the same height.
            val measurer = rememberTextMeasurer(cacheSize = 1)
            val twoLines = measurer.measure("\n", style = titleStyle).size.height
            with(LocalDensity.current) { twoLines.toDp() }
        } else {
            Dp.Unspecified
        }
        Row(
            modifier = Modifier.heightIn(min = minHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingLg),
        ) {
            ProtectionMark(state, colors, MarkSizeCompact)
            title(Modifier.weight(1f))
        }
    }
}

/**
 * The resolver in use as one tappable line ("DNS: Keepout · Default ›"): it informs first, and
 * opens DNS for whoever wants to change it.
 */
@Composable
private fun HeroDnsLine(text: String, contentColor: Color, openLabel: String, onClick: (() -> Unit)?) {
    val tint = contentColor.copy(alpha = 0.82f)
    Row(
        Modifier
            .heightIn(min = SharedDimensions.touchTargetMin)
            .clip(CircleShape)
            .then(
                if (onClick != null) Modifier.clickable(onClickLabel = openLabel, role = Role.Button, onClick = onClick) else Modifier,
            )
            .semantics(mergeDescendants = true) {}
            .padding(end = SharedDimensions.spacingXs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXs),
    ) {
        Icon(MaterialSymbols.Filled.Dns, null, tint = tint, modifier = Modifier.size(SharedDimensions.iconSizeXs))
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (onClick != null) {
            Icon(MaterialSymbols.AutoMirrored.Filled.KeyboardArrowRight, null, tint = tint, modifier = Modifier.size(SharedDimensions.iconSizeSm))
        }
    }
}

/**
 * Off: one large Start. On: a connected pair, Pause ▾ (15 minutes, 1 hour, until I resume) and
 * Stop. Paused: Resume and Stop. The pair uses a quieter tone of the hero itself, so protection
 * is never one careless tap from off; Start and Resume are the calls to action.
 */
@Composable
private fun HeroControls(
    uiState: RethinkHomeUiState,
    strings: RethinkHomeStrings,
    status: String,
    colors: HeroColors,
    onStartStopClick: () -> Unit,
    onPause: ((RethinkPauseChoice) -> Unit)?,
    onResume: (() -> Unit)?,
) {
    if (!uiState.isVpnActive) {
        HeroButton(
            label = strings.start,
            icon = MaterialSymbols.Filled.PlayArrow,
            emphasized = true,
            heroColor = colors.container,
            contentColor = colors.content,
            shape = null,
            onClick = onStartStopClick,
            modifier = Modifier.fillMaxWidth().semantics { stateDescription = status },
        )
        return
    }
    val leading: (@Composable (Modifier) -> Unit)? = when {
        uiState.isPaused && onResume != null -> { m ->
            HeroButton(strings.resume, MaterialSymbols.Filled.PlayArrow, emphasized = true, colors.container, colors.content, LeadingShape, onResume, m)
        }
        !uiState.isPaused && onPause != null -> { m -> PauseMenuButton(strings, colors, onPause, m) }
        else -> null
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        leading?.invoke(Modifier.weight(1f))
        HeroButton(
            label = strings.stop,
            icon = MaterialSymbols.Filled.Stop,
            emphasized = false,
            heroColor = colors.container,
            contentColor = colors.content,
            shape = if (leading != null) TrailingShape else null,
            onClick = onStartStopClick,
            modifier = Modifier.weight(1f).semantics { stateDescription = status },
        )
    }
}

private val LeadingShape = RoundedCornerShape(
    topStart = CornerSize(50),
    topEnd = CornerSize(ConnectedInnerCorner),
    bottomEnd = CornerSize(ConnectedInnerCorner),
    bottomStart = CornerSize(50),
)

private val TrailingShape = RoundedCornerShape(
    topStart = CornerSize(ConnectedInnerCorner),
    topEnd = CornerSize(50),
    bottomEnd = CornerSize(50),
    bottomStart = CornerSize(ConnectedInnerCorner),
)

@Composable
private fun PauseMenuButton(
    strings: RethinkHomeStrings,
    colors: HeroColors,
    onPause: (RethinkPauseChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    // Trigger and menu share one Box so the menu anchors to the button on every target.
    Box(modifier) {
        HeroButton(
            label = strings.pause,
            icon = MaterialSymbols.Filled.Pause,
            emphasized = false,
            heroColor = colors.container,
            contentColor = colors.content,
            shape = LeadingShape,
            onClick = { open = true },
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = MaterialSymbols.Filled.KeyboardArrowDown,
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(
                RethinkPauseChoice.FifteenMinutes to strings.pauseFifteenMinutes,
                RethinkPauseChoice.OneHour to strings.pauseOneHour,
                RethinkPauseChoice.UntilResumed to strings.pauseUntilResumed,
            ).forEach { (choice, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    leadingIcon = {
                        Icon(if (choice == RethinkPauseChoice.UntilResumed) MaterialSymbols.Filled.Pause else MaterialSymbols.Filled.Timer, null)
                    },
                    onClick = {
                        open = false
                        onPause(choice)
                    },
                )
            }
        }
    }
}

@Composable
private fun HeroButton(
    label: String,
    icon: ImageVector,
    emphasized: Boolean,
    heroColor: Color,
    contentColor: Color,
    shape: Shape?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: ImageVector? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val height = ButtonDefaults.MediumContainerHeight
    val colors = ButtonDefaults.buttonColors(
        containerColor = if (emphasized) scheme.primary else quietTone(heroColor),
        contentColor = if (emphasized) scheme.onPrimary else contentColor,
    )
    val content: @Composable RowScope.() -> Unit = {
        Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)))
        Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(height)))
        Text(label, style = ButtonDefaults.textStyleFor(height), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailingIcon != null) {
            Spacer(Modifier.width(SharedDimensions.spacingXs))
            Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(SharedDimensions.iconSizeSm))
        }
    }
    val sized = modifier.heightIn(min = height)
    // Narrower sides than the medium default, so "Resume" fits half the hero on a 360dp phone.
    val padding = PaddingValues(horizontal = SharedDimensions.spacingMd, vertical = ButtonDefaults.contentPaddingFor(height).calculateTopPadding())
    if (shape == null) {
        Button(onClick = onClick, shapes = ButtonDefaults.shapesFor(height), modifier = sized, contentPadding = padding, colors = colors, content = content)
    } else {
        Button(onClick = onClick, shape = shape, modifier = sized, contentPadding = padding, colors = colors, content = content)
    }
}

/**
 * A quieter tone of the hero itself: lighter on a light hero, deeper on a dark one, so the hero's
 * own content colour always reads on it.
 */
@Composable
private fun quietTone(heroColor: Color): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) lerp(heroColor, Color.Black, 0.35f)
    else lerp(heroColor, Color.White, 0.82f)

/**
 * The paused hero's time controls, right under the time they change. Timed: −15 min (only while
 * more than 15 minutes are left, so it never ends the pause by surprise), +15 min, and No timer
 * (until I resume). Until resumed: a timer of 15 minutes or an hour from now. Small buttons in the
 * hero's quiet tone, so Resume stays the call to action; short labels keep them on one line on a
 * 360dp phone, and each says in full what it does to a screen reader.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PauseAdjustments(
    uiState: RethinkHomeUiState,
    strings: RethinkHomeStrings,
    colors: HeroColors,
    onAdjust: (RethinkPauseAdjustment) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm),
        verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm),
    ) {
        @Composable
        fun chip(adjustment: RethinkPauseAdjustment, label: String, description: String, icon: ImageVector? = null, enabled: Boolean = true) =
            PauseAdjustButton(label, description, icon, enabled, colors) { onAdjust(adjustment) }
        if (uiState.pauseTimed) {
            chip(
                RethinkPauseAdjustment.RemoveFifteenMinutes, strings.pauseRemoveFifteenMinutes,
                strings.pauseRemoveFifteenMinutesDescription, enabled = uiState.pauseCanShorten,
            )
            chip(RethinkPauseAdjustment.AddFifteenMinutes, strings.pauseAddFifteenMinutes, strings.pauseAddFifteenMinutesDescription)
            chip(RethinkPauseAdjustment.UntilResumed, strings.pauseNoTimer, strings.pauseNoTimerDescription)
        } else {
            chip(
                RethinkPauseAdjustment.FifteenMinutes, strings.pauseFifteenMinutes,
                strings.pauseResumeInFifteenMinutesDescription, MaterialSymbols.Filled.Timer,
            )
            chip(RethinkPauseAdjustment.OneHour, strings.pauseOneHour, strings.pauseResumeInOneHourDescription, MaterialSymbols.Filled.Timer)
        }
    }
}

@Composable
private fun PauseAdjustButton(
    label: String,
    description: String,
    icon: ImageVector?,
    enabled: Boolean,
    colors: HeroColors,
    onClick: () -> Unit,
) {
    val height = ButtonDefaults.ExtraSmallContainerHeight
    val tone = quietTone(colors.container)
    Button(
        onClick = onClick,
        enabled = enabled,
        shapes = ButtonDefaults.shapesFor(height),
        modifier = Modifier.heightIn(min = height).semantics { contentDescription = description },
        contentPadding = ButtonDefaults.contentPaddingFor(height),
        colors = ButtonDefaults.buttonColors(
            containerColor = tone,
            contentColor = colors.content,
            disabledContainerColor = tone.copy(alpha = 0.5f),
            disabledContentColor = colors.content.copy(alpha = 0.38f),
        ),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)))
            Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(height)))
        }
        Text(label, style = ButtonDefaults.textStyleFor(height), maxLines = 1)
    }
}


/**
 * The hero mark: a Material shape that morphs from a circle (off) into a 12-sided cookie
 * (protected) on a spatial spring, over a soft-burst halo. While protected the two turn slowly in
 * opposite directions; with reduced motion they rest at angles where their lobes interleave.
 */
@Composable
private fun ProtectionMark(state: ProtectionVisualState, colors: HeroColors, size: Dp) {
    val motion = LocalRethinkMotion.current
    // Paused rests as a still circle, like off, but in the paused hero's colour.
    val active = state == ProtectionVisualState.Protected || state == ProtectionVisualState.Recovering
    val morphProgress by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = if (motion.reducedMotion) snap() else MaterialTheme.motionScheme.slowSpatialSpec(),
        label = "homeMarkMorph",
    )
    val markShape = remember {
        MorphShape(Morph(MaterialShapes.Circle, MaterialShapes.Cookie12Sided)) { morphProgress }
    }
    val haloShape = MaterialShapes.SoftBurst.toShape()
    val phase = rememberTurn(active && !motion.reducedMotion)
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(size)
                .graphicsLayer {
                    alpha = morphProgress
                    rotationZ = HALO_REST_ANGLE - phase.value * 180f
                    // Rasterize the burst once into a texture; the turn then only rotates that
                    // texture instead of re-filling a many-lobed path every frame.
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .background(colors.halo, haloShape),
        )
        Box(
            Modifier
                .size(size * 0.78f)
                .graphicsLayer {
                    rotationZ = phase.value * 360f
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .background(colors.mark, markShape),
        )
        Icon(
            imageVector = when (state) {
                ProtectionVisualState.Protected -> MaterialSymbols.Filled.GppGood
                ProtectionVisualState.Recovering -> MaterialSymbols.Filled.GppMaybe
                ProtectionVisualState.Paused -> MaterialSymbols.Filled.Pause
                ProtectionVisualState.Off -> MaterialSymbols.Filled.RemoveModerator
            },
            contentDescription = null,
            tint = colors.onMark,
            modifier = Modifier.size(size * 0.34f),
        )
    }
}

private const val HALO_REST_ANGLE = 15f

/** A slow 0..1 turn read only in layer scopes, so Home never recomposes per frame. */
@Composable
internal fun rememberTurn(running: Boolean): State<Float> {
    if (!running) return remember { StillTurn }
    return rememberInfiniteTransition(label = "homeMarkTurn").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(MARK_TURN_MILLIS, easing = LinearEasing), RepeatMode.Restart),
        label = "homeMarkPhase",
    )
}

private object StillTurn : State<Float> {
    override val value: Float = 0f
}


internal fun RethinkHomeUiState.visualState(): ProtectionVisualState = when {
    isVpnActive && isPaused -> ProtectionVisualState.Paused
    isVpnActive && isProtectionFailing -> ProtectionVisualState.Recovering
    isVpnActive -> ProtectionVisualState.Protected
    else -> ProtectionVisualState.Off
}

/** A [Morph] between two normalized Material shapes, scaled to the layout size. */
private class MorphShape(private val morph: Morph, private val progress: () -> Float) : Shape {
    private val path = Path()
    private val matrix = Matrix()

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        morph.toPath(progress(), path)
        matrix.reset()
        matrix.scale(size.width, size.height)
        path.transform(matrix)
        return Outline.Generic(path)
    }
}
