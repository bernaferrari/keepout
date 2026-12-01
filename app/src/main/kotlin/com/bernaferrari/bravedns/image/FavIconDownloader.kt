/*
Copyright 2021 RethinkDNS and its authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/
package com.bernaferrari.bravedns.image

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toDrawable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.bernaferrari.bravedns.wireguard.InetAddresses
import java.util.Locale

internal object FavIconDownloader {
    private val publicHostname = Regex("""(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}""")
    private val generatedLabel = Regex("""[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}""")
    private val privateSuffixes = setOf("local", "localhost", "internal", "test", "invalid", "example", "onion", "lan", "home", "corp", "arpa")

    fun iconUrls(query: String): List<String> {
        val host = query.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (!publicHostname.matches(host) || InetAddresses.isNumericAddress(host)) return emptyList()
        if (host.substringAfterLast('.') in privateSuffixes || "dnsleaktest" in host || generatedLabel.containsMatchIn(host)) {
            return emptyList()
        }
        return listOf("https://favicons.nextdns.io/$host@2x.png", "https://icons.duckduckgo.com/ip2/$host.ico")
    }

    suspend fun load(context: Context, query: String): Drawable? {
        val urls = iconUrls(query)
        val loader = FavIconImageLoader.get(context)
        return urls.firstNotNullOfOrNull { url ->
            val request = ImageRequest.Builder(context.applicationContext).data(url).build()
            (loader.execute(request) as? SuccessResult)?.image?.toBitmap()?.toDrawable(context.resources)
        }
    }
}
