@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.firewall

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bernaferrari.bravedns.ui.compose.common.RethinkEmptyState
import com.bernaferrari.bravedns.ui.compose.common.RethinkLoadingState
import com.bernaferrari.bravedns.ui.compose.components.RethinkFastScrollerMark
import com.bernaferrari.bravedns.ui.compose.components.RethinkIndexedFastScroller
import com.bernaferrari.bravedns.ui.compose.theme.RethinkSearchField
import com.bernaferrari.bravedns.ui.compose.theme.RethinkToolbarIconToggle
import com.bernaferrari.bravedns.ui.compose.theme.RethinkTopBar
import com.bernaferrari.bravedns.ui.compose.theme.SharedDimensions
import com.bernaferrari.bravedns.ui.icons.MaterialSymbols

/** Data the portable firewall app-list renderer needs from a host. */
data class RethinkFirewallApp(
    val id: String,
    val uid: Int,
    val appName: String,
    val packageName: String,
    val status: RethinkFirewallAppStatus,
    val wifiBlocked: Boolean,
    val mobileBlocked: Boolean,
    val dataUsage: String? = null,
    val proxyEnabled: Boolean = false,
    val hasInternetPermission: Boolean = true,
    val tombstoned: Boolean = false,
    val canToggleConnections: Boolean = true,
    val technicalIdentity: String? = null,
    val temporaryAccessMinutes: (@Composable () -> Int?)? = null,
)

/** [Bypass] skips universal rules; [SkipAllFiltering] skips DNS blocking and the firewall too. */
enum class RethinkFirewallAppStatus { Allowed, Blocked, Bypass, SkipAllFiltering, Excluded, Lockdown, Unknown }

/** The app shown beside the list in a list–detail layout; its row is drawn selected. */
val LocalSelectedFirewallAppId = androidx.compose.runtime.compositionLocalOf<String?> { null }

enum class RethinkFirewallFilter { All, Allowed, Blocked, BlockedWifi, BlockedMobile, Lockdown, Bypass, SkipAllFiltering, Excluded }

enum class RethinkAppSort { Name, Package, Uid }

data class RethinkAppListFilterState(val query: String, val selectedQuickFilter: RethinkFirewallFilter, val filters: RethinkFirewallFilters)

data class RethinkAppSorting(val order: RethinkAppSort = RethinkAppSort.Name, val onChange: (RethinkAppSort) -> Unit = {})

enum class RethinkFirewallTopLevelFilter { Installed, System, All }

/**
 * What Select mode can do to the selected apps (and only those). The first three sit on the action
 * bar; the rest live under More.
 */
enum class RethinkAppSelectionAction {
    BlockWifi, BlockMobile, AllowAll, AllowWifi, AllowMobile, TrustedOnly, SkipUniversalRules, SkipAllFiltering, Exclude;

    /** Network actions return apps to Normal handling; the rest are handling modes. */
    val isNetwork: Boolean get() = this in setOf(BlockWifi, BlockMobile, AllowAll, AllowWifi, AllowMobile)
}

data class RethinkFirewallFilters(
    val categories: Set<String> = emptySet(),
    val topLevel: RethinkFirewallTopLevelFilter = RethinkFirewallTopLevelFilter.Installed,
    val status: RethinkFirewallFilter = RethinkFirewallFilter.All,
    val query: String = "",
)

data class RethinkFirewallAppListStrings(
    val title: String,
    /** "Search 214 apps", once the list has loaded. */
    val searchHint: @Composable (Int) -> String,
    /** "Search apps", while the first load runs. */
    val searchHintLoading: String,
    val loading: String,
    val refresh: String,
    val filter: String,
    val clearSearch: String,
    val emptyTitle: String,
    val emptyDescription: String,
    val view: String,
    val installed: String,
    val system: String,
    val all: String,
    val status: String,
    val categories: String,
    val clear: String,
    val cancel: String,
    val close: String,
    val proxy: String,
    /** The network segment's state, "Wi‑Fi: blocked" (what TalkBack reads). */
    val wifiStateLabel: @Composable (blocked: Boolean) -> String,
    val mobileStateLabel: @Composable (blocked: Boolean) -> String,
    /** What a double-tap does, "Allow on Wi‑Fi". */
    val wifiActionLabel: @Composable (blocked: Boolean) -> String,
    val mobileActionLabel: @Composable (blocked: Boolean) -> String,
    val select: String,
    val exitSelect: String,
    val selectAll: String,
    val selectedCount: @Composable (Int) -> String,
    val selectionActionLabel: @Composable (RethinkAppSelectionAction) -> String,
    /** "Block Wi‑Fi for 6 apps?" */
    val selectionConfirmTitle: @Composable (RethinkAppSelectionAction, Int) -> String,
    val selectionNetworkMessage: String,
    val selectionModeMessage: String,
    /** "Also affects apps that share their ID: …" */
    val alsoAffects: @Composable (String) -> String,
    val filterLabel: @Composable (RethinkFirewallFilter) -> String,
    val statusLabel: @Composable (RethinkFirewallAppStatus) -> String,
    /** Content description of the top-bar overflow button (Refresh lives there). */
    val moreOptions: String = "More options",
    /** The Select-mode bar's overflow label. */
    val more: String = "More",
    val sortLabels: List<String> = emptyList(),
    val sortTitle: String = "Sort apps",
    val wifiColumn: String = "Wi-Fi",
    val mobileColumn: String = "Mobile data",
    val uidLabel: @Composable (Int) -> String = { "UID $it" },
    val temporaryAccessLabel: @Composable (Int) -> String = { "Temporarily allowed · $it min left" },
)

/**
 * Canonical data-usage line: download first, single line ("↓ 8 MB · ↑ 1 MB"). Hosts format the
 * byte counts; this keeps the order and separators identical on every surface.
 */
fun rethinkUsageText(download: String, upload: String): String = "↓ $download · ↑ $upload"

/** Host callbacks behind the app list: search, filters, refresh, rows and Select mode. */
data class RethinkFirewallAppListActions(
    val onQueryChange: (String) -> Unit,
    val onRefresh: () -> Unit,
    val onFiltersChange: (RethinkFirewallFilters) -> Unit,
    val onQuickFilterChange: (RethinkFirewallFilter) -> Unit,
    /** Apply [RethinkAppSelectionAction] to exactly these apps (already confirmed). */
    val onSelectionAction: (RethinkAppSelectionAction, List<RethinkFirewallApp>) -> Unit,
    val loadCategories: suspend (RethinkFirewallTopLevelFilter) -> List<String>,
    val onAppClick: (RethinkFirewallApp) -> Unit,
    val onWifiToggle: (RethinkFirewallApp) -> Unit,
    val onMobileToggle: (RethinkFirewallApp) -> Unit,
    /** Other apps sharing a selected app's UID (a change applies to the whole UID). */
    val loadAlsoAffects: suspend (List<RethinkFirewallApp>) -> List<String> = { emptyList() },
)

/** Width reserved at the end of indexed lists for [RethinkIndexedFastScroller]. */
private val FastScrollerGutter = 36.dp
private const val FAST_SCROLLER_MIN_MARKS = 4

/**
 * Full target-neutral app firewall UI. Hosts own installed-app discovery, package icons, shared
 * UID lookups, and persistence; this renderer owns every list, filter and Select-mode surface so
 * Android and the web demo do not drift visually.
 *
 * [apps] is null until the first load completes: the list shows loading, never "No apps found"
 * or "Search 0 apps". Select mode (top-bar Select, or long-press a row) acts on the checked apps
 * only, after a confirm sheet that names them.
 */
@Composable
fun RethinkFirewallAppListScreen(
    apps: List<RethinkFirewallApp>?,
    filterState: RethinkAppListFilterState,
    strings: RethinkFirewallAppListStrings,
    isRefreshing: Boolean,
    actions: RethinkFirewallAppListActions,
    appIcon: @Composable (RethinkFirewallApp) -> Unit,
    onBackClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    sorting: RethinkAppSorting = RethinkAppSorting(),
    snackbarHostState: SnackbarHostState? = null,
    /** Platform back: leaves Select mode instead of the screen while it's on. */
    selectionBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> },
) {
    val query = filterState.query
    val selectedQuickFilter = filterState.selectedQuickFilter
    val filters = filterState.filters
    val sortOrder = sorting.order
    var showFilters by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    // Keyed by row id; kept even when a filter hides the row, so nothing changes off-screen unseen
    // (the confirm sheet names every app it will change).
    var selected by remember { mutableStateOf(emptyMap<String, RethinkFirewallApp>()) }
    var pendingAction by remember { mutableStateOf<RethinkAppSelectionAction?>(null) }
    val hasActiveFilters = filters.isActive(selectedQuickFilter)

    fun exitSelection() {
        selecting = false
        selected = emptyMap()
    }
    fun toggle(app: RethinkFirewallApp) {
        if (!app.canToggleConnections) return
        selected = if (app.id in selected) selected - app.id else selected + (app.id to app)
    }
    selectionBackHandler(selecting) { exitSelection() }

    // Hosts may return packages in install/UID order. Keep the renderer deterministic so the
    // letter headers, fast scroller, and rows always describe the same alphabetical sequence.
    val orderedApps = remember(apps, sortOrder) { apps?.let { orderFirewallApps(it, sortOrder) } }
    val alphabetical = sortOrder == RethinkAppSort.Name
    val scrollerMarks = remember(orderedApps, alphabetical) {
        if (alphabetical && orderedApps != null) rethinkFirewallScrollerMarks(orderedApps) else emptyList()
    }
    // The search row and the list share one end inset so their right edges line up, whether or
    // not the fast scroller is shown.
    val endGutter = fastScrollerGutter(scrollerMarks.size)

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            RethinkFirewallAppListTopBar(
                selecting = selecting,
                selected = selected,
                apps = orderedApps,
                strings = strings,
                sorting = sorting,
                isRefreshing = isRefreshing,
                onRefresh = actions.onRefresh,
                onBackClick = onBackClick,
                onExitSelection = ::exitSelection,
                onStartSelection = { selecting = true },
                onSelectAll = { selected = selected + it },
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = selecting,
                enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
            ) {
                RethinkAppSelectionBar(
                    enabled = selected.isNotEmpty(),
                    strings = strings,
                    onAction = { pendingAction = it },
                )
            }
        },
        snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            RethinkFirewallAppControls(
                query = query,
                count = apps?.size,
                hasActiveFilters = hasActiveFilters,
                endGutter = endGutter,
                strings = strings,
                onQueryChange = actions.onQueryChange,
                onOpenFilters = { showFilters = true },
            )
            RethinkNetworkColumnLabels(orderedApps.orEmpty(), selecting, strings, endGutter)
            RethinkFirewallAppList(
                modifier = Modifier.weight(1f),
                apps = orderedApps,
                scrollerMarks = scrollerMarks,
                sortOrder = sortOrder,
                endGutter = endGutter,
                query = query,
                strings = strings,
                selection = if (selecting) selected.keys else null,
                appIcon = appIcon,
                onAppClick = { app -> if (selecting) toggle(app) else actions.onAppClick(app) },
                onAppLongClick = { app ->
                    if (app.canToggleConnections) {
                        selecting = true
                        toggle(app)
                    }
                },
                onWifiToggle = actions.onWifiToggle,
                onMobileToggle = actions.onMobileToggle,
            )
        }
    }

    if (showFilters) {
        RethinkFirewallFilterDialog(
            filters = filters,
            selectedQuickFilter = selectedQuickFilter,
            strings = strings,
            loadCategories = actions.loadCategories,
            onDismiss = { showFilters = false },
            onFiltersChange = actions.onFiltersChange,
            onQuickFilterChange = actions.onQuickFilterChange,
        )
    }
    pendingAction?.let { action ->
        val targets = selectionTargets(selected.values)
        RethinkAppSelectionConfirmSheet(
            action = action,
            apps = targets,
            strings = strings,
            loadAlsoAffects = actions.loadAlsoAffects,
            onDismiss = { pendingAction = null },
            onConfirm = {
                pendingAction = null
                actions.onSelectionAction(action, targets)
                exitSelection()
            },
        )
    }
}

private fun RethinkFirewallFilters.isActive(quickFilter: RethinkFirewallFilter): Boolean =
    quickFilter != RethinkFirewallFilter.All ||
        topLevel != RethinkFirewallTopLevelFilter.Installed ||
        categories.isNotEmpty()

private fun fastScrollerGutter(markCount: Int): Dp =
    if (markCount >= FAST_SCROLLER_MIN_MARKS) FastScrollerGutter else 0.dp

private fun selectionTargets(selected: Collection<RethinkFirewallApp>): List<RethinkFirewallApp> =
    selected.sortedBy { it.appName.ifBlank { it.packageName }.lowercase() }

/** Title bar, or the "N selected" bar with Select all while Select mode is on. */
@Composable
private fun RethinkFirewallAppListTopBar(
    selecting: Boolean,
    selected: Map<String, RethinkFirewallApp>,
    apps: List<RethinkFirewallApp>?,
    strings: RethinkFirewallAppListStrings,
    sorting: RethinkAppSorting,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onBackClick: (() -> Unit)?,
    onExitSelection: () -> Unit,
    onStartSelection: () -> Unit,
    onSelectAll: (Map<String, RethinkFirewallApp>) -> Unit,
) {
    if (selecting) {
        RethinkTopBar(
            title = strings.selectedCount(selected.size),
            onBackClick = onExitSelection,
            backDescription = strings.exitSelect,
            navigationIcon = MaterialSymbols.Filled.Close,
            actions = {
                val selectable = apps.orEmpty().filter { it.canToggleConnections }
                TextButton(
                    onClick = { onSelectAll(selectable.associateBy { it.id }) },
                    enabled = selectable.any { it.id !in selected },
                ) { Text(strings.selectAll) }
            },
        )
    } else {
        RethinkTopBar(
            title = strings.title,
            onBackClick = onBackClick,
            actions = {
                IconButton(onClick = onStartSelection, enabled = !apps.isNullOrEmpty()) {
                    Icon(MaterialSymbols.Filled.Checklist, strings.select)
                }
                RethinkAppSortMenu(strings.sortTitle, strings.sortLabels, sorting)
                RethinkFirewallOverflowMenu(isRefreshing = isRefreshing, strings = strings, onRefresh = onRefresh)
            },
        )
    }
}

@Composable
private fun RethinkFirewallAppControls(
    query: String,
    count: Int?,
    hasActiveFilters: Boolean,
    endGutter: Dp,
    strings: RethinkFirewallAppListStrings,
    onQueryChange: (String) -> Unit,
    onOpenFilters: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(
            start = SharedDimensions.screenPaddingHorizontal,
            end = SharedDimensions.screenPaddingHorizontal + endGutter,
            top = SharedDimensions.spacingSm,
            bottom = SharedDimensions.spacingXs,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SharedDimensions.spacingSm),
    ) {
        RethinkSearchField(
            query = query,
            onQueryChange = onQueryChange,
            // The count waits for the load: "Search 0 apps" is only true once the list says so.
            placeholder = if (count == null) strings.searchHintLoading else strings.searchHint(count),
            clearQueryContentDescription = strings.clearSearch,
            modifier = Modifier.weight(1f),
        )
        // The single filter entry point: status, view and categories all live in the sheet. Same
        // tonal toggle as the Logs toolbar, sized to the search field so the strip reads as one;
        // the badge tells the user a non-default filter is narrowing the list.
        RethinkToolbarIconToggle(
            icon = MaterialSymbols.Filled.FilterList,
            contentDescription = strings.filter,
            selected = hasActiveFilters,
            size = TextFieldDefaults.MinHeight,
            showSelectedDot = true,
            onClick = onOpenFilters,
        )
    }
}

@Composable
private fun RethinkFirewallAppList(
    apps: List<RethinkFirewallApp>?,
    scrollerMarks: List<RethinkFastScrollerMark>,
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
    modifier: Modifier = Modifier,
) {
    if (apps == null) {
        RethinkLoadingState(label = strings.loading, modifier = modifier.fillMaxSize())
        return
    }
    if (apps.isEmpty()) {
        RethinkEmptyState(
            icon = MaterialSymbols.Filled.Apps,
            title = strings.emptyTitle,
            message = strings.emptyDescription,
            modifier = modifier.fillMaxSize().padding(SharedDimensions.screenPaddingHorizontal),
        )
        return
    }

    val state = rememberLazyListState()
    LaunchedEffect(sortOrder) { state.scrollToItem(0) }
    Box(modifier.fillMaxSize()) {
        RethinkFirewallAppRows(
            apps = apps,
            state = state,
            sortOrder = sortOrder,
            endGutter = endGutter,
            query = query,
            strings = strings,
            selection = selection,
            appIcon = appIcon,
            onAppClick = onAppClick,
            onAppLongClick = onAppLongClick,
            onWifiToggle = onWifiToggle,
            onMobileToggle = onMobileToggle,
        )
        RethinkIndexedFastScroller(
            marks = scrollerMarks,
            listState = state,
            minMarkCount = FAST_SCROLLER_MIN_MARKS,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = SharedDimensions.spacingGridTile, bottom = SharedDimensions.spacingLg),
        )
    }
}
