package com.bernaferrari.bravedns.viewmodel

import androidx.lifecycle.viewModelScope
import com.bernaferrari.bravedns.database.AppInfo
import com.bernaferrari.bravedns.database.AppInfoDAO
import com.bernaferrari.bravedns.ui.compose.firewall.RethinkAppSelectionAction
import com.bernaferrari.bravedns.ui.compose.firewall.RethinkFirewallFilter
import com.bernaferrari.bravedns.ui.compose.firewall.RethinkFirewallFilters
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppInfoFilterTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var model: AppInfoViewModel
    private val rules = FakeRules()

    /** In-memory firewall: uid -> (status, connection). */
    private class FakeRules : AppFirewallRuleMutator {
        val state = mutableMapOf<Int, Pair<AppFirewallStatus, AppConnectionStatus>>()
        override suspend fun firewallStatus(uid: Int) = state[uid]?.first ?: AppFirewallStatus.None
        override suspend fun connectionStatus(uid: Int) = state[uid]?.second ?: AppConnectionStatus.Allow
        override suspend fun updateFirewallStatus(uid: Int, firewallStatus: AppFirewallStatus, connectionStatus: AppConnectionStatus) {
            state[uid] = firewallStatus to connectionStatus
        }
    }

    private val apps = MutableStateFlow(
        AppConnectionStatus.entries.map { connection ->
            AppInfo().apply {
                uid = connection.id
                packageName = "package.${connection.name}"
                appName = connection.name
                firewallStatus = AppFirewallStatus.None.id
                connectionStatus = connection.id
            }
        },
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val dao = mockk<AppInfoDAO>()
        every { dao.getAllAppDetailsFlow() } returns apps
        model = AppInfoViewModel(dao, rules)
    }

    @After
    fun tearDown() {
        model.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun networkFiltersIncludeFullyBlockedApps() = runTest(dispatcher) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.appInfo.collect {} }
        model.setFilter(RethinkFirewallFilters(status = RethinkFirewallFilter.BlockedWifi))
        advanceTimeBy(301)
        runCurrent()
        assertEquals(setOf(AppConnectionStatus.Unmetered.id, AppConnectionStatus.Both.id), model.appInfo.value.orEmpty().map { it.uid }.toSet())

        model.setFilter(RethinkFirewallFilters(status = RethinkFirewallFilter.BlockedMobile))
        runCurrent()
        assertEquals(setOf(AppConnectionStatus.Metered.id, AppConnectionStatus.Both.id), model.appInfo.value.orEmpty().map { it.uid }.toSet())
    }

    @Test
    fun appsAreNullUntilTheFirstLoadSoNothingFlashesEmpty() {
        assertNull(model.appInfo.value)
    }

    @Test
    fun universalRuleFilterIgnoresProxyExclusion() = runTest(dispatcher) {
        apps.value = listOf(
            AppInfo(uid = 10, appName = "Proxy exempt", isProxyExcluded = true, firewallStatus = AppFirewallStatus.None.id),
            AppInfo(uid = 20, appName = "Firewall exempt", firewallStatus = AppFirewallStatus.BypassUniversal.id),
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.appInfo.collect {} }
        model.setFilter(RethinkFirewallFilters(status = RethinkFirewallFilter.Bypass))
        advanceTimeBy(301)
        runCurrent()

        assertEquals(listOf(20), model.appInfo.value.orEmpty().map { it.uid })
    }

    @Test
    fun selectionSkipsExcludedAndUnselectedAppsAndUndoRestoresChanges() = runTest(dispatcher) {
        rules.state[10] = AppFirewallStatus.None to AppConnectionStatus.Metered
        rules.state[11] = AppFirewallStatus.Exclude to AppConnectionStatus.Allow
        rules.state[12] = AppFirewallStatus.None to AppConnectionStatus.Allow

        val before = model.applyToSelected(setOf(10, 11), RethinkAppSelectionAction.BlockWifi)

        // Wi‑Fi joins the mobile data block. Excluded and unselected apps keep their rules.
        assertEquals(AppFirewallStatus.None to AppConnectionStatus.Both, rules.state[10])
        assertEquals(AppFirewallStatus.Exclude to AppConnectionStatus.Allow, rules.state[11])
        assertEquals(listOf(10), before.map { it.uid })
        assertEquals(AppFirewallStatus.None to AppConnectionStatus.Allow, rules.state[12])

        model.restore(before)
        assertEquals(AppFirewallStatus.None to AppConnectionStatus.Metered, rules.state[10])
        assertEquals(AppFirewallStatus.Exclude to AppConnectionStatus.Allow, rules.state[11])
    }

    @Test
    fun selectionModesPreserveNetworkBlocksUntilAllowAll() = runTest(dispatcher) {
        rules.state[20] = AppFirewallStatus.None to AppConnectionStatus.Both
        model.applyToSelected(setOf(20), RethinkAppSelectionAction.TrustedOnly)
        assertEquals(AppFirewallStatus.Isolate to AppConnectionStatus.Both, rules.state[20])

        model.applyToSelected(setOf(20), RethinkAppSelectionAction.AllowMobile)
        assertEquals(AppFirewallStatus.Isolate to AppConnectionStatus.Unmetered, rules.state[20])

        model.applyToSelected(setOf(20), RethinkAppSelectionAction.BlockMobile)
        model.applyToSelected(setOf(20), RethinkAppSelectionAction.AllowAll)
        assertEquals(AppFirewallStatus.None to AppConnectionStatus.Allow, rules.state[20])
    }

    @Test
    fun rowToggleFlipsOnlyItsNetwork() = runTest(dispatcher) {
        rules.state[30] = AppFirewallStatus.None to AppConnectionStatus.Metered

        val wifi = model.toggleNetwork(30, wifi = true)
        assertEquals(AppFirewallStatus.None to AppConnectionStatus.Both, rules.state[30])
        assertEquals(AppRuleSnapshot(30, AppFirewallStatus.None, AppConnectionStatus.Metered), wifi.before)
        assertEquals(AppRuleSnapshot(30, AppFirewallStatus.None, AppConnectionStatus.Both), wifi.after)

        model.toggleNetwork(30, wifi = false)
        assertEquals(AppFirewallStatus.None to AppConnectionStatus.Unmetered, rules.state[30])
    }

    @Test
    fun rowTogglePreservesHandlingMode() = runTest(dispatcher) {
        rules.state[31] = AppFirewallStatus.Isolate to AppConnectionStatus.Allow

        model.toggleNetwork(31, wifi = false)
        assertEquals(AppFirewallStatus.Isolate to AppConnectionStatus.Metered, rules.state[31])
    }
}
