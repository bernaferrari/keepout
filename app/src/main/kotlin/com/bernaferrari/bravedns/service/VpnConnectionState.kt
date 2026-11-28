package com.bernaferrari.bravedns.service

import com.bernaferrari.bravedns.service.BraveVPNService.State
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Owner-tagged VPN connection reducer; stale service instances cannot revive state or metadata. */
internal class VpnConnectionState<T : Any> {
    private var owner: T? = null
    private val current = MutableStateFlow<State?>(null)
    val status = current.asStateFlow()
    private var serverName: String? = null
    private var ech = false

    @Synchronized fun attach(service: T) {
        owner = service
        serverName = null
        ech = false
        current.value = null
    }

    @Synchronized fun detach(service: T) {
        if (owner === service) {
            owner = null
            serverName = null
            ech = false
            current.value = null
        }
    }

    @Synchronized fun health(service: T, state: State?) {
        if (owner === service && current.value != State.PAUSED) current.value = state
    }

    @Synchronized fun setPaused(service: T, paused: Boolean): Boolean {
        if (owner !== service) return false
        current.value = if (paused) State.PAUSED else State.NEW
        return true
    }

    /** Atomically records remote DNS identity before publishing the resulting health. */
    @Synchronized fun remoteDns(service: T, name: String, isEch: Boolean) {
        if (owner !== service) return
        serverName = name
        ech = isEch
        if (current.value != State.PAUSED) current.value = State.WORKING
    }

    @Synchronized fun snapshot(requested: Boolean, on: Boolean): VpnState =
        VpnState(requested, on, current.value, serverName, ech)
}
