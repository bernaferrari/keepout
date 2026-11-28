package com.bernaferrari.bravedns.ui.compose.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProxySocks5SectionTest {
    @Test
    fun `validation accepts host and port with surrounding whitespace`() {
        assertNull(
            validateSocks5Input(
                " 127.0.0.1 ",
                " 1080 ",
                "empty",
                "invalid",
                "range"
            )
        )
    }

    @Test
    fun `validation rejects blank host after trimming`() {
        assertEquals(
            "empty",
            validateSocks5Input("   ", "1080", "empty", "invalid", "range")
        )
    }
}
