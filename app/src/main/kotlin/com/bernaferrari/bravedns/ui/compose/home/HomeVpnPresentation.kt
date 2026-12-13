package com.bernaferrari.bravedns.ui.compose.home

import com.bernaferrari.bravedns.service.BraveVPNService
import com.bernaferrari.bravedns.service.VpnState
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal data class HomeVpnPresentation(
    val active: Boolean,
    val status: HomeProtectionStatus,
    val failing: Boolean,
    val startPending: Boolean = false,
)

/** Saved activation intent authorizes boot recovery, but cannot prove a service survived process death. */
internal fun homeVpnPresentation(
    state: VpnState,
    sessionActive: Boolean,
    noNetwork: Boolean,
): HomeVpnPresentation {
    val active = state.on || sessionActive
    val status = when {
        !active -> HomeProtectionStatus.Exposed
        // Paused is a choice, not a fault: the hero shows the countdown, not "Failing".
        state.connectionState == BraveVPNService.State.PAUSED -> HomeProtectionStatus.Paused
        noNetwork -> HomeProtectionStatus.NoNetwork
        !state.on -> HomeProtectionStatus.Waiting
        state.connectionState == BraveVPNService.State.WORKING ||
            state.connectionState == BraveVPNService.State.NEW -> HomeProtectionStatus.Protected
        else -> HomeProtectionStatus.Failing
    }
    return HomeVpnPresentation(active, status,
        status != HomeProtectionStatus.Protected && status != HomeProtectionStatus.Paused)
}

private const val START_GRACE_MILLIS = 500L
private const val RECOVERY_GRACE_MILLIS = 350L

/** A fast start keeps the idle headline. A slow start remains cancellable after the grace period. */
internal suspend fun Flow<HomeVpnPresentation>.presentHomeVpn(
    initial: HomeVpnPresentation,
    show: (HomeVpnPresentation) -> Unit,
) = coroutineScope {
    var displayed = initial
    var grace: Job? = null
    collectLatest { next ->
        when (next.status) {
            HomeProtectionStatus.Waiting, HomeProtectionStatus.NoNetwork, HomeProtectionStatus.Failing -> {
                // Share one deadline across changing network reports so Stop cannot be starved.
                if (grace == null) {
                    if (!displayed.active) show(displayed.copy(startPending = true))
                    val duration = if (displayed.active) RECOVERY_GRACE_MILLIS else START_GRACE_MILLIS
                    grace = launch { delay(duration) }
                }
                grace?.join()
            }
            else -> grace?.cancel()
        }
        grace = null
        displayed = next
        show(next)
    }
}
