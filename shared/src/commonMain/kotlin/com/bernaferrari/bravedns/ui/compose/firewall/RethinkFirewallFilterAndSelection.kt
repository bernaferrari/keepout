@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.firewall

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bernaferrari.bravedns.ui.compose.theme.RethinkFilterChip
import com.bernaferrari.bravedns.ui.compose.theme.RethinkFormActionRow
import com.bernaferrari.bravedns.ui.compose.theme.RethinkModalBottomSheet
import com.bernaferrari.bravedns.ui.compose.theme.RethinkSheetHeader
import com.bernaferrari.bravedns.ui.compose.theme.SectionHeader
import com.bernaferrari.bravedns.ui.compose.theme.SharedDimensions
import com.bernaferrari.bravedns.ui.icons.MaterialSymbols
import com.bernaferrari.bravedns.ui.icons.keepout.KeepoutIcons

/** Sort sits beside Select; Refresh, a rare action, moves into the overflow. */
@Composable
internal fun RethinkFirewallOverflowMenu(
    isRefreshing: Boolean,
    strings: RethinkFirewallAppListStrings,
    onRefresh: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            if (isRefreshing) {
                LoadingIndicator(Modifier.size(SharedDimensions.iconSizeMd))
            } else {
                Icon(MaterialSymbols.Filled.MoreVert, strings.moreOptions)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(strings.refresh) },
                leadingIcon = { Icon(MaterialSymbols.Filled.Refresh, null) },
                enabled = !isRefreshing,
                onClick = { open = false; onRefresh() },
            )
        }
    }
}

private fun RethinkAppSelectionAction.icon(): ImageVector = when (this) {
    RethinkAppSelectionAction.BlockWifi -> MaterialSymbols.Filled.WifiOff
    RethinkAppSelectionAction.BlockMobile -> MaterialSymbols.Filled.MobiledataOff
    RethinkAppSelectionAction.AllowAll -> MaterialSymbols.Filled.CheckCircle
    RethinkAppSelectionAction.AllowWifi -> MaterialSymbols.Filled.Wifi
    RethinkAppSelectionAction.AllowMobile -> MaterialSymbols.Filled.MobiledataArrows
    RethinkAppSelectionAction.TrustedOnly -> MaterialSymbols.Filled.Verified
    RethinkAppSelectionAction.SkipUniversalRules -> MaterialSymbols.Filled.PublicOff
    RethinkAppSelectionAction.SkipAllFiltering -> KeepoutIcons.FirewallOff
    RethinkAppSelectionAction.Exclude -> MaterialSymbols.Filled.RemoveModerator
}

private val SelectionBarActions = listOf(
    RethinkAppSelectionAction.BlockWifi,
    RethinkAppSelectionAction.BlockMobile,
    RethinkAppSelectionAction.AllowAll,
)

/** Block Wi‑Fi · Block mobile data · Allow all · More, for the checked apps. */
@Composable
internal fun RethinkAppSelectionBar(
    enabled: Boolean,
    strings: RethinkFirewallAppListStrings,
    onAction: (RethinkAppSelectionAction) -> Unit,
) {
    var moreOpen by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = SharedDimensions.spacingSm, vertical = SharedDimensions.spacingXs),
            horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXs),
        ) {
            SelectionBarActions.forEach { action ->
                RethinkSelectionBarButton(
                    label = strings.selectionActionLabel(action),
                    icon = action.icon(),
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    onClick = { onAction(action) },
                )
            }
            Box(Modifier.weight(1f)) {
                RethinkSelectionBarButton(
                    label = strings.more,
                    icon = MaterialSymbols.Filled.MoreHoriz,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { moreOpen = true },
                )
                DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                    RethinkAppSelectionAction.entries.filterNot { it in SelectionBarActions }.forEachIndexed { index, action ->
                        if (index > 0 && !action.isNetwork && RethinkAppSelectionAction.entries.filterNot { it in SelectionBarActions }[index - 1].isNetwork) {
                            HorizontalDivider()
                        }
                        DropdownMenuItem(
                            text = { Text(strings.selectionActionLabel(action)) },
                            leadingIcon = { Icon(action.icon(), null) },
                            onClick = { moreOpen = false; onAction(action) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RethinkSelectionBarButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(SharedDimensions.cornerRadiusLg),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .38f),
        modifier = modifier.heightIn(min = SelectionBarHeight),
    ) {
        Column(
            Modifier.padding(vertical = SharedDimensions.spacingSm, horizontal = SharedDimensions.spacingXs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingXs),
        ) {
            Icon(icon, null, Modifier.size(SharedDimensions.iconSizeMd))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private val SelectionBarHeight = 64.dp

/**
 * "Block Wi‑Fi for 6 apps?": what changes, for exactly which apps (by name), and which other apps
 * share their UID. Nothing is written until the confirm button.
 */
@Composable
internal fun RethinkAppSelectionConfirmSheet(
    action: RethinkAppSelectionAction,
    apps: List<RethinkFirewallApp>,
    strings: RethinkFirewallAppListStrings,
    loadAlsoAffects: suspend (List<RethinkFirewallApp>) -> List<String>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    var alsoAffects by remember(apps) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(apps) { alsoAffects = loadAlsoAffects(apps) }
    RethinkModalBottomSheet(
        onDismissRequest = onDismiss,
        contentPadding = PaddingValues(SharedDimensions.spacingLg),
        verticalSpacing = SharedDimensions.spacingMd,
        expandOnShow = true,
    ) { dismiss ->
        Column(
            Modifier.fillMaxWidth().heightIn(max = SharedDimensions.sheetContentMaxHeight).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingMd),
        ) {
            RethinkSheetHeader(
                title = strings.selectionConfirmTitle(action, apps.size),
                subtitle = if (action.isNetwork) strings.selectionNetworkMessage else strings.selectionModeMessage,
            )
            Text(
                apps.joinToString(", ") { it.appName.ifBlank { it.packageName } },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (alsoAffects.isNotEmpty()) {
                Text(
                    strings.alsoAffects(alsoAffects.joinToString(", ")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        RethinkFormActionRow(
            confirmLabel = strings.selectionActionLabel(action),
            onConfirm = {
                dismiss()
                onConfirm()
            },
            dismissLabel = strings.cancel,
            onDismiss = dismiss,
        )
    }
}


@Composable
internal fun RethinkFirewallFilterDialog(
    filters: RethinkFirewallFilters,
    selectedQuickFilter: RethinkFirewallFilter,
    strings: RethinkFirewallAppListStrings,
    loadCategories: suspend (RethinkFirewallTopLevelFilter) -> List<String>,
    onDismiss: () -> Unit,
    onFiltersChange: (RethinkFirewallFilters) -> Unit,
    onQuickFilterChange: (RethinkFirewallFilter) -> Unit,
) {
    var topLevel by remember(filters) { mutableStateOf(filters.topLevel) }
    var status by remember(selectedQuickFilter) { mutableStateOf(selectedQuickFilter) }
    val categories = remember { mutableStateListOf<String>() }
    val selectedCategories = remember(filters) { mutableStateListOf<String>().apply { addAll(filters.categories) } }
    androidx.compose.runtime.LaunchedEffect(topLevel) {
        categories.clear()
        categories.addAll(loadCategories(topLevel))
        selectedCategories.retainAll(categories.toSet())
    }
    fun publish(top: RethinkFirewallTopLevelFilter = topLevel, selectedStatus: RethinkFirewallFilter = status) {
        onQuickFilterChange(selectedStatus)
        onFiltersChange(filters.copy(topLevel = top, status = selectedStatus, categories = selectedCategories.toSet()))
    }
    val defaults = topLevel == RethinkFirewallTopLevelFilter.Installed && status == RethinkFirewallFilter.All && selectedCategories.isEmpty()
    RethinkModalBottomSheet(
        onDismissRequest = onDismiss,
        contentPadding = PaddingValues(SharedDimensions.spacingLg),
        verticalSpacing = SharedDimensions.spacingLg,
        expandOnShow = true,
    ) { dismissSheet ->
        Column(
            Modifier.fillMaxWidth().heightIn(max = SharedDimensions.sheetContentMaxHeight).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingLg),
        ) {
                RethinkSheetHeader(
                    title = strings.filter,
                    trailing = {
                        TextButton(
                            onClick = {
                                topLevel = RethinkFirewallTopLevelFilter.Installed
                                status = RethinkFirewallFilter.All
                                selectedCategories.clear()
                                publish()
                            },
                            enabled = !defaults,
                        ) { Text(strings.clear) }
                    },
                )
                RethinkFirewallFilterSection(strings.view) {
                    RethinkFirewallFilterOptions(
                        options = listOf(RethinkFirewallTopLevelFilter.Installed, RethinkFirewallTopLevelFilter.System, RethinkFirewallTopLevelFilter.All),
                        selected = topLevel,
                        label = { option -> when (option) {
                            RethinkFirewallTopLevelFilter.Installed -> strings.installed
                            RethinkFirewallTopLevelFilter.System -> strings.system
                            RethinkFirewallTopLevelFilter.All -> strings.all
                        } },
                        onSelect = { option -> topLevel = option; selectedCategories.clear(); publish(top = option) },
                    )
                }
                RethinkFirewallFilterSection(strings.status) {
                    RethinkFirewallFilterOptions(
                        options = RethinkFirewallFilter.entries,
                        selected = status,
                        label = strings.filterLabel,
                        icon = { option -> option.icon() },
                        onSelect = { option -> status = option; publish(selectedStatus = option) },
                    )
                }
                // One category (or none) is no choice: hide the section rather than show "· 0".
                if (categories.size > 1) RethinkFirewallFilterSection(
                    if (selectedCategories.isEmpty()) strings.categories else "${strings.categories} · ${selectedCategories.size}",
                ) {
                    run {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm),
                            verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm),
                        ) {
                            categories.forEach { category ->
                                RethinkFilterChip(
                                    label = category,
                                    selected = category in selectedCategories,
                                    onClick = {
                                        if (category in selectedCategories) selectedCategories.remove(category) else selectedCategories.add(category)
                                        publish()
                                    },
                                    minHeight = SharedDimensions.touchTargetMin,
                                )
                            }
                        }
                    }
                }
        }
        RethinkFormActionRow(
            confirmLabel = strings.close,
            onConfirm = dismissSheet,
        )
    }
}

@Composable
private fun RethinkFirewallFilterSection(title: String, content: @Composable () -> Unit) {
    Column {
        SectionHeader(title)
        content()
    }
}

@Composable
private fun <T> RethinkFirewallFilterOptions(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    icon: ((T) -> ImageVector?)? = null,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm),
        verticalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm),
    ) {
        options.forEach { option ->
            RethinkFilterChip(
                label = label(option),
                selected = option == selected,
                onClick = { if (option != selected) onSelect(option) },
                leadingIcon = icon?.invoke(option)?.let { vector -> @Composable { Icon(vector, null, Modifier.size(FilterChipDefaults.IconSize)) } },
                minHeight = SharedDimensions.touchTargetMin,
            )
        }
    }
}

/** Leading chip icon per filter; "All" is the neutral reset and carries no icon. */
private fun RethinkFirewallFilter.icon(): ImageVector? = when (this) {
    RethinkFirewallFilter.All -> null
    RethinkFirewallFilter.Allowed -> MaterialSymbols.Filled.CheckCircle
    RethinkFirewallFilter.Blocked -> MaterialSymbols.Filled.DoNotDisturbOn
    RethinkFirewallFilter.Bypass -> MaterialSymbols.Filled.PublicOff
    RethinkFirewallFilter.SkipAllFiltering -> KeepoutIcons.FirewallOff
    RethinkFirewallFilter.Excluded -> MaterialSymbols.Filled.RemoveModerator
    RethinkFirewallFilter.Lockdown -> MaterialSymbols.Filled.Lock
    RethinkFirewallFilter.BlockedWifi -> MaterialSymbols.Filled.WifiOff
    RethinkFirewallFilter.BlockedMobile -> MaterialSymbols.Filled.MobiledataOff
}
