package com.bernaferrari.bravedns.iab

import Logger
import com.bernaferrari.bravedns.service.PersistentState
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28])
class BillingPrivacyTest {
    @Test fun `malformed json marker is not written to logs`() {
        Logger.updateConfigLevel(Logger.LoggerLevel.VERY_VERBOSE.id)
        Logger.uiLogLevel = Logger.LoggerLevel.NONE.id
        ShadowLog.clear()
        val marker = "secret-malformed-marker-9f27"

        assertNull(BillingApiJson.parseObjectOrNull("{\\\"success\\\":$marker"))

        val entries = ShadowLog.getLogsForTag(Logger.LOG_IAB)
        assertTrue(entries.isNotEmpty())
        assertFalse(entries.joinToString("\n") { it.msg.orEmpty() + "\n" + it.throwable?.stackTraceToString().orEmpty() }.contains(marker))
    }

    @Test fun `history error logs status and body presence but not body`() {
        Logger.updateConfigLevel(Logger.LoggerLevel.VERY_VERBOSE.id)
        Logger.uiLogLevel = Logger.LoggerLevel.NONE.id
        ShadowLog.clear()
        val marker = "secret-error-body-71ad"
        val result = PurchaseHistoryParser.mapHttpResponse(
            BillingHttpResponse(500, null, marker),
            "test",
        )

        assertTrue(result is FetchOrdersRawResult.Error)
        assertFalse((result as FetchOrdersRawResult.Error).message.contains(marker))
        val logs = ShadowLog.getLogsForTag(Logger.LOG_IAB).joinToString("\n") { it.msg.orEmpty() + "\n" + it.throwable?.stackTraceToString().orEmpty() }
        assertTrue(logs.contains("HTTP 500"))
        assertTrue(logs.contains("hasErrorBody=true"))
        assertFalse(logs.contains(marker))
    }

    @Test fun `http response diagnostic excludes raw response material`() {
        val marker = "secret-response-material"
        val response = BillingHttpResponse(500, null, marker, marker)

        assertTrue(response.diagnostic.contains("HTTP 500"))
        assertTrue(response.diagnostic.contains("hasBody=true"))
        assertFalse(response.diagnostic.contains(marker))
        assertFalse(response.toString().contains(marker))
    }

    @Test fun `mapper and ack rejection do not log sentinel error body`() = runTest {
        Logger.updateConfigLevel(Logger.LoggerLevel.VERY_VERBOSE.id)
        Logger.uiLogLevel = Logger.LoggerLevel.NONE.id
        ShadowLog.clear()
        val sentinel = "secret-401-body-sentinel"

        ServerApiErrorMapper.mapCidResponse(
            BillingHttpResponse(401, null, sentinel),
            "prod",
            "privacyTest",
        )

        val preferences = mockk<PersistentState>()
        every { preferences.appVersion } returns 1
        every { preferences.appTestMode } returns false
        val factory = mockk<BillingApiFactory>()
        coEvery { factory.resolveEnv() } returns BillingApiFactory.BillingEnv(false)
        coEvery { factory.execute(any(), any()) } returns BillingHttpResponse(401, null, sentinel)
        val result = BillingEntitlementApi(preferences, factory)
            .acknowledgePurchase("account", "device", "purchaseToken", BillingProductType.SUBS)

        assertFalse(result.first)
        val entries = ShadowLog.getLogsForTag(Logger.LOG_IAB)
        assertTrue(entries.isNotEmpty())
        val logs = entries.joinToString("\n") {
            it.msg.orEmpty() + "\n" + it.throwable?.stackTraceToString().orEmpty()
        }
        assertTrue(logs.contains("401"))
        assertFalse(logs.contains(sentinel))
    }
}
