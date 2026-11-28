package com.bernaferrari.bravedns.download

import org.junit.Assert.assertFalse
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
}
