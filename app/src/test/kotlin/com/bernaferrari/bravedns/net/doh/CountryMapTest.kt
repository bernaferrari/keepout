package com.bernaferrari.bravedns.net.doh

import android.content.res.AssetManager
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress

class CountryMapTest {
    @Test
    fun `short database returns null instead of throwing`() {
        val assets = mockk<AssetManager>()
        every { assets.open("dbip.v4") } answers { ByteArrayInputStream(byteArrayOf(1)) }
        every { assets.open("dbip.v6") } answers { ByteArrayInputStream(byteArrayOf(1)) }

        val map = CountryMap(assets)

        assertNull(map.getCountryCode(InetAddress.getByName("127.0.0.1")))
    }
}
