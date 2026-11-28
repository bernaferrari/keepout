package com.bernaferrari.bravedns.net.doh

import org.junit.Assert.assertEquals
import org.junit.Test

class RaceTest {
    @Test
    fun `start reports failure immediately for empty urls`() {
        var probeCount = 0
        var result: Int? = null
        val prober = object : Prober() {
            override fun probe(url: String, callback: Callback) {
                probeCount++
            }
        }

        Race.start(prober, emptyArray()) { index -> result = index }

        assertEquals(-1, result)
        assertEquals(0, probeCount)
    }
}
