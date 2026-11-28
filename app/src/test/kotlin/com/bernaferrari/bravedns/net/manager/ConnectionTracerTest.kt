package com.bernaferrari.bravedns.net.manager

import android.content.Context
import android.net.ConnectivityManager
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetSocketAddress

class ConnectionTracerTest {
    @Test
    fun cacheKeyHandlesUnresolvedSocketAddresses() {
        val tracer = newTracer()
        val local = InetSocketAddress.createUnresolved("local.example.com", 1053)
        val remote = InetSocketAddress.createUnresolved("example.com", 443)

        assertEquals("17|local.example.com|example.com|443", tracer.makeCacheKey(17, local, remote))
    }

    private fun newTracer(): ConnectionTracer {
        val connectivityManager = mockk<ConnectivityManager>()
        val context = mockk<Context>()
        every { context.getSystemService(Context.CONNECTIVITY_SERVICE) } returns connectivityManager
        return ConnectionTracer(context)
    }
}
