package com.bernaferrari.bravedns.download

import com.bernaferrari.bravedns.download.AppDownloadManager.DownloadManagerStatus
import com.bernaferrari.bravedns.network.ApiResponse
import com.bernaferrari.bravedns.network.BlocklistApi
import com.bernaferrari.bravedns.util.Constants
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BlocklistDownloadHelperTest {
    @Test
    fun `checksums are invalid when empty even if both sides match`() {
        assertFalse(BlocklistDownloadHelper.areBlocklistChecksumsValid("", "", "", ""))
        assertFalse(BlocklistDownloadHelper.areBlocklistChecksumsValid("", "rd", "", "rd"))
        assertFalse(BlocklistDownloadHelper.areBlocklistChecksumsValid("td", "", "td", ""))
    }

    @Test
    fun `checksums are invalid on mismatch`() {
        assertFalse(BlocklistDownloadHelper.areBlocklistChecksumsValid("td", "rd", "other", "rd"))
        assertFalse(BlocklistDownloadHelper.areBlocklistChecksumsValid("td", "rd", "td", "other"))
    }

    @Test
    fun `checksums are valid only when non-empty values match`() {
        assertTrue(BlocklistDownloadHelper.areBlocklistChecksumsValid("td", "rd", "td", "rd"))
    }

    private fun response(
        version: Int = Constants.UPDATE_CHECK_RESPONSE_VERSION,
        update: Boolean,
        timestamp: Long,
    ) = BlocklistDownloadHelper.BlocklistUpdateServerResponse(version, update, timestamp)

    @Test
    fun `download status rejects incompatible null invalid and stale responses`() {
        assertEquals(DownloadManagerStatus.FAILURE, null.downloadStatus(100L))
        assertEquals(DownloadManagerStatus.FAILURE, response(version = 2, update = true, timestamp = 200L).downloadStatus(100L))
        assertEquals(DownloadManagerStatus.FAILURE, response(update = true, timestamp = 0L).downloadStatus(100L))
        assertEquals(DownloadManagerStatus.FAILURE, response(update = true, timestamp = -1L).downloadStatus(100L))
        assertEquals(DownloadManagerStatus.FAILURE, response(update = true, timestamp = 99L).downloadStatus(100L))
    }

    @Test
    fun `download status distinguishes incompatible newer compatible newer and current`() {
        assertEquals(DownloadManagerStatus.NOT_AVAILABLE, response(update = false, timestamp = 200L).downloadStatus(100L))
        assertEquals(DownloadManagerStatus.SUCCESS, response(update = true, timestamp = 200L).downloadStatus(100L))
        assertEquals(DownloadManagerStatus.NOT_REQUIRED, response(update = true, timestamp = 100L).downloadStatus(100L))
        assertEquals(DownloadManagerStatus.NOT_REQUIRED, response(update = false, timestamp = 100L).downloadStatus(100L))
        assertEquals(DownloadManagerStatus.SUCCESS, response(update = false, timestamp = 100L).downloadStatus(100L, redownload = true))
    }

    @Test
    fun `offered timestamp clears proven up to date or incompatible offers only`() {
        assertEquals(200L, response(update = true, timestamp = 200L).offeredTimestamp(100L))
        assertEquals(Constants.INIT_TIME_MS, response(update = false, timestamp = 200L).offeredTimestamp(100L))
        assertEquals(Constants.INIT_TIME_MS, response(update = true, timestamp = 100L).offeredTimestamp(100L))
        assertNull(response(update = true, timestamp = 99L).offeredTimestamp(100L))
        assertNull(null.offeredTimestamp(100L))
    }

    private fun availabilityJson(update: JsonPrimitive?): JsonObject = buildJsonObject {
        put(Constants.JSON_VERSION, JsonPrimitive(Constants.UPDATE_CHECK_RESPONSE_VERSION))
        if (update != null) put(Constants.JSON_UPDATE, update)
        put(Constants.JSON_LATEST, JsonPrimitive(200L))
    }

    private fun mockAvailability(body: JsonObject?) {
        mockkObject(BlocklistApi)
        coEvery {
            BlocklistApi.downloadAvailabilityCheck(any(), any(), any(), any(), any())
        } returns ApiResponse(200, body, "OK")
    }

    @Test
    fun `availability parses strict boolean update values`() = runTest {
        mockAvailability(availabilityJson(JsonPrimitive(true)))
        assertEquals(true, BlocklistDownloadHelper.checkBlocklistUpdate(100L, 1, retryCount = 0, isRinRActive = false)?.update)
        unmockkObject(BlocklistApi)

        mockAvailability(availabilityJson(JsonPrimitive(false)))
        assertEquals(false, BlocklistDownloadHelper.checkBlocklistUpdate(100L, 1, retryCount = 0, isRinRActive = false)?.update)
        unmockkObject(BlocklistApi)

        mockAvailability(availabilityJson(null))
        assertNull(BlocklistDownloadHelper.checkBlocklistUpdate(100L, 1, retryCount = 0, isRinRActive = false))
        unmockkObject(BlocklistApi)

        mockAvailability(availabilityJson(JsonPrimitive("true")))
        assertNull(BlocklistDownloadHelper.checkBlocklistUpdate(100L, 1, retryCount = 0, isRinRActive = false))
    }

    @Test
    fun `availability cancellation propagates without retry`() = runTest {
        val cancellation = CancellationException("stop")
        mockkObject(BlocklistApi)
        coEvery {
            BlocklistApi.downloadAvailabilityCheck(any(), any(), any(), any(), any())
        } throws cancellation

        var thrown: Throwable? = null
        try {
            BlocklistDownloadHelper.checkBlocklistUpdate(100L, 1, retryCount = 0, isRinRActive = false)
        } catch (e: CancellationException) {
            thrown = e
        }

        assertSame(cancellation, thrown)
        coVerify(exactly = 1) {
            BlocklistApi.downloadAvailabilityCheck(any(), any(), any(), any(), any())
        }
    }

    @After
    fun tearDown() {
        unmockkObject(BlocklistApi)
    }
}
