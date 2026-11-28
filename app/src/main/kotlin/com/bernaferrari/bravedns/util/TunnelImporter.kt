/*
 * Copyright 2023 RethinkDNS and its authors
 *
 * Copyright © 2017-2023 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.bernaferrari.bravedns.util

import Logger
import Logger.LOG_TAG_PROXY
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.service.WireguardManager
import com.bernaferrari.bravedns.wireguard.Config
import com.bernaferrari.bravedns.wireguard.ConfigIo
import com.bernaferrari.bravedns.wireguard.util.ErrorMessages
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

object TunnelImporter : KoinComponent {
    val context: Context by inject()

    @Suppress("TooGenericExceptionCaught")
    suspend fun importTunnel(
        contentResolver: ContentResolver,
        uri: Uri,
        configParser: (InputStream) -> Config = { input -> ConfigIo.parse(input) },
        messageCallback: (CharSequence) -> Unit,
    ) =
        withContext(Dispatchers.IO) {
            val throwables = ArrayList<Throwable>()
            try {
                val (name, isZip) = resolveImportName(contentResolver, uri)
                val config = if (isZip) {
                    importZipConfigs(contentResolver, uri, throwables, configParser)
                } else {
                    importSingleConfig(contentResolver, uri, name, configParser)
                }
                validateImportedConfig(config, throwables)
                withContext(Dispatchers.Main.immediate) {
                    onTunnelImportFinished(throwables, messageCallback)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    onTunnelImportFinished(listOf(e), messageCallback)
                }
            }
        }

    private fun resolveImportName(contentResolver: ContentResolver, uri: Uri): Pair<String, Boolean> {
        var name = ""
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                name = cursor.getString(0)
            }
        }
        if (name.isEmpty()) {
            name = uri.lastPathSegment?.let(Uri::decode).orEmpty()
            require(name.isNotEmpty()) {
                context.getString(R.string.illegal_filename_error, uri.toString())
            }
        }
        val idx = name.lastIndexOf('/')
        if (idx >= 0) {
            require(idx < name.length - 1) {
                context.getString(R.string.illegal_filename_error, name)
            }
            name = name.substring(idx + 1)
        }
        val isZip = name.lowercase().endsWith(".zip")
        val confName = if (name.lowercase().endsWith(".conf")) {
            name.substring(0, name.length - ".conf".length)
        } else {
            require(isZip) { context.getString(R.string.bad_extension_error) }
            name
        }
        return confName to isZip
    }

    private suspend fun importSingleConfig(
        contentResolver: ContentResolver,
        uri: Uri,
        name: String,
        configParser: (InputStream) -> Config,
    ): Config {
        val bytes = contentResolver.openInputStream(uri)?.use { TunnelImportReader.readConfig(it) }
            ?: throw IOException(context.getString(R.string.invalid_file_error))
        val config = configParser(ByteArrayInputStream(bytes))
        WireguardManager.addConfig(config, name)
        return config
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun importZipConfigs(
        contentResolver: ContentResolver,
        uri: Uri,
        throwables: MutableList<Throwable>,
        configParser: (InputStream) -> Config,
    ): Config? {
        val rawStream = contentResolver.openInputStream(uri)
            ?: throw IOException(context.getString(R.string.invalid_file_error))
        var config: Config? = null
        TunnelImportReader.forEachConfig(rawStream) { confName, bytes ->
            try {
                val imported = configParser(ByteArrayInputStream(bytes))
                WireguardManager.addConfig(imported, confName)
                config = imported
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                throwables.add(e)
            }
        }
        return config
    }

    private fun validateImportedConfig(config: Config?, throwables: List<Throwable>) {
        if (config != null) return
        if (throwables.size == 1) throw throwables[0]
        require(throwables.isNotEmpty()) {
            context.getString(R.string.no_configs_error)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    suspend fun importTunnel(configText: String, messageCallback: (CharSequence) -> Unit) {
        withContext(Dispatchers.IO) {
            try {
                Logger.d(LOG_TAG_PROXY, "Importing tunnel from text")
                val config = ConfigIo.parse(
                    ByteArrayInputStream(configText.toByteArray(StandardCharsets.UTF_8))
                )
                WireguardManager.addConfig(config)
                withContext(Dispatchers.Main.immediate) {
                    onTunnelImportFinished(emptyList(), messageCallback)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    onTunnelImportFinished(listOf(e), messageCallback)
                }
            }
        }
    }

    private fun onTunnelImportFinished(
        throwables: Collection<Throwable>,
        messageCallback: (CharSequence) -> Unit
    ) {
        var message = ""

        for (throwable in throwables) {
            val error = ErrorMessages[context, throwable]
            message = context.getString(R.string.import_error, error)
            Logger.e(LOG_TAG_PROXY, "WireGuard tunnel import failed")
        }
        // trim the message and take string after ":"
        val idx = message.indexOf(':')
        if (idx >= 0) {
            message = message.substring(idx + 1).trim()
        }
        message =
            if (throwables.isEmpty()) context.getString(R.string.config_add_success_toast)
            else message

        messageCallback(message)
    }
}
