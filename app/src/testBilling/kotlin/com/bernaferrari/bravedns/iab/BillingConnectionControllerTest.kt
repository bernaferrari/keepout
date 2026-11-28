package com.bernaferrari.bravedns.iab

import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BillingConnectionControllerTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var scope: CoroutineScope
    private lateinit var mutex: Mutex

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        scope = CoroutineScope(SupervisorJob() + dispatcher)
        mutex = Mutex()
    }

    @After fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
        unmockkAll()
    }

    @Test fun `uninitialized client releases mutex and reports failure once`() {
        val controller = controller()
        val results = mutableListOf<Pair<Boolean, String>>()

        controller.startConnection { ok, message -> results.add(ok to message) }

        assertEquals(1, results.size)
        assertFalse(results.single().first)
        assertEquals("Billing client not initialized", results.single().second)
        assertFalse(mutex.isLocked)
    }

    @Test fun `late disconnect does not invoke completion callback twice`() {
        val client = mockk<BillingClient>()
        val listener = slot<BillingClientStateListener>()
        every { client.isReady } returns false
        every { client.startConnection(capture(listener)) } answers {}
        val controller = controller()
        setBillingClient(controller, client)
        val results = mutableListOf<Pair<Boolean, String>>()

        controller.startConnection { ok, message -> results.add(ok to message) }
        listener.captured.onBillingSetupFinished(
            BillingResult.newBuilder()
                .setResponseCode(BillingClient.BillingResponseCode.OK)
                .build()
        )
        listener.captured.onBillingServiceDisconnected()

        assertEquals(1, results.size)
        assertEquals(true to "Connected", results.single())
        assertFalse(mutex.isLocked)
    }

    private fun controller(): BillingConnectionController {
        return BillingConnectionController(
            connectionMutex = mutex,
            scope = scope,
            purchasesUpdatedListener = { mockk(relaxed = true) },
            onAlreadyConnected = {},
            onSetupFinished = {},
            onDisconnected = {}
        )
    }

    private fun setBillingClient(controller: BillingConnectionController, client: BillingClient) {
        val field = BillingConnectionController::class.java.getDeclaredField("billingClient")
        field.isAccessible = true
        field.set(controller, client)
    }
}
