package com.bernaferrari.bravedns.iab

import com.bernaferrari.bravedns.service.PersistentState
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [28])
class BillingEntitlementApiTest {
    private val purchase = PurchaseDetail(
        productId = "rethink_plus_monthly",
        planId = "rethink_plus_monthly",
        productTitle = "Rethink+",
        state = BillingPurchaseState.PURCHASED,
        planTitle = "Monthly",
        purchaseToken = "purchase-token",
        productType = BillingProductType.SUBS,
        purchaseTime = "2026-01-01",
        purchaseTimeMillis = 1L,
        isAutoRenewing = true,
        accountId = "account",
        deviceId = "",
        payload = "existing-payload",
        expiryTime = 123456789L,
        status = 1,
        windowDays = 3,
        orderId = "order",
    )

    private suspend fun queryWith(response: BillingHttpResponse): QueryEntitlementResult {
        val preferences = mockk<PersistentState>()
        every { preferences.appVersion } returns 1
        val factory = mockk<BillingApiFactory>()
        coEvery { factory.resolveEnv() } returns BillingApiFactory.BillingEnv(false)
        coEvery { factory.execute(any(), any()) } returns response
        return BillingEntitlementApi(preferences, factory)
            .queryEntitlement("account", "device", purchase, purchase.purchaseToken)
    }

    @Test fun `rate limited server error and malformed success are transient`() = runTest {
        val expiredShape = """{"success":false,"state":"SUBSCRIPTION_STATE_EXPIRED","error":"expired"}"""

        listOf(
            BillingHttpResponse(429, null, "rate limited"),
            BillingHttpResponse(503, null, expiredShape),
            BillingHttpResponse(200, null, null),
        ).forEach { response ->
            val result = queryWith(response)
            assertTrue("code ${response.code} must be transient", result is QueryEntitlementResult.Transient)
            assertEquals(purchase, (result as QueryEntitlementResult.Transient).purchase)
        }
    }

    @Test fun `explicit valid expired response remains expired`() = runTest {
        val body = buildJsonObject {
            put("success", false)
            put("error", "expired")
            put("state", "SUBSCRIPTION_STATE_EXPIRED")
        }

        val result = queryWith(BillingHttpResponse(200, body, null))

        assertTrue(result is QueryEntitlementResult.Expired)
        assertEquals(purchase, (result as QueryEntitlementResult.Expired).purchase)
    }

    @Test fun `unauthorized and conflict classifications are unchanged`() = runTest {
        val unauthorized = queryWith(BillingHttpResponse(401, null, "unauthorized"))
        val conflict = queryWith(BillingHttpResponse(409, null, "conflict"))

        assertTrue(unauthorized is QueryEntitlementResult.Unauthorized)
        assertTrue(conflict is QueryEntitlementResult.Conflict)
    }
}
