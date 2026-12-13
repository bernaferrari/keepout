package com.bernaferrari.bravedns.ui.compose.home

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeStartupTest {
    private val off = HomeVpnPresentation(false, HomeProtectionStatus.Exposed, true)
    private val waiting = HomeVpnPresentation(true, HomeProtectionStatus.Waiting, true)
    private val protected = HomeVpnPresentation(true, HomeProtectionStatus.Protected, false)

    @Test fun fastStartAndCancellationNeverFlashAnIntermediateHeadline() = runTest {
        val states = MutableStateFlow(off)
        val shown = mutableListOf<HomeVpnPresentation>()
        backgroundScope.launch { states.presentHomeVpn(off) { shown.add(it) } }
        runCurrent()
        states.value = waiting
        advanceTimeBy(150)
        states.value = off
        advanceTimeBy(600)
        states.value = waiting
        advanceTimeBy(499)
        states.value = protected
        advanceTimeBy(600)
        val pending = off.copy(startPending = true)
        assertEquals(listOf(off, pending, off, pending, protected), shown)
    }

    @Test fun slowStartBecomesCancellableAndTransientRecoveryDoesNotFlash() = runTest {
        val states = MutableStateFlow(off)
        val shown = mutableListOf<HomeVpnPresentation>()
        backgroundScope.launch { states.presentHomeVpn(off) { shown.add(it) } }
        runCurrent()
        states.value = waiting
        advanceTimeBy(500)
        runCurrent()
        assertEquals(waiting, shown.last())
        states.value = protected
        runCurrent()
        states.value = waiting
        advanceTimeBy(349)
        assertEquals(protected, shown.last())
        advanceTimeBy(2)
        assertEquals(waiting, shown.last())
        states.value = off
        runCurrent()
        assertEquals(off, shown.last())
    }

    @Test fun changingNetworkReportsDoNotExtendTheStartupDeadline() = runTest {
        val states = MutableStateFlow(off)
        val shown = mutableListOf<HomeVpnPresentation>()
        backgroundScope.launch { states.presentHomeVpn(off) { shown.add(it) } }
        runCurrent()
        states.value = waiting
        advanceTimeBy(300)
        val offline = waiting.copy(status = HomeProtectionStatus.NoNetwork)
        states.value = offline
        advanceTimeBy(200)
        runCurrent()
        assertEquals(listOf(off, off.copy(startPending = true), offline), shown)
    }
}
