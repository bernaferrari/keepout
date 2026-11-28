package com.bernaferrari.bravedns.ui.compose.dns

import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.Constants.Companion.INIT_TIME_MS
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalBlocklistControllerTest {
    @Test
    fun `initialOffer downloads when newer local blocklist exists despite missing remote timestamp`() {
        val prefs = mockk<PersistentState>()
        every { prefs.localBlocklistTimestamp } returns 100L
        every { prefs.newestLocalBlocklistTimestamp } returns 200L
        every { prefs.newestRemoteBlocklistTimestamp } returns INIT_TIME_MS

        assertEquals(LocalBlocklistOffer.Download, initialOffer(prefs))
    }
}
