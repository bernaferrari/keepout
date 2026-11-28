package com.bernaferrari.bravedns.util

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.database.WgConfigFilesRepository
import com.bernaferrari.bravedns.service.WireguardManager
import com.bernaferrari.bravedns.wireguard.Config
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(application = Application::class, sdk = [28])
class TunnelImporterTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        runCatching { stopKoin() }
        val repository = mockk<WgConfigFilesRepository>()
        coEvery { repository.getWgConfigs() } returns emptyList()
        coEvery { repository.getLastAddedConfigId() } returns 0
        startKoin {
            modules(
                module {
                    single<Context> { context }
                    single { repository }
                    single { mockk<AppConfig>(relaxed = true) }
                },
            )
        }
    }

    @After
    fun tearDown() {
        unmockkObject(WireguardManager)
        stopKoin()
        Dispatchers.resetMain()
    }

    @Test
    fun `mixed zip archive still imports valid configs`() = runTest {
        val zip = zipBytes(
            "notes.txt" to "ordinary text".toByteArray(),
            "bad.conf" to "[Nope]\n".toByteArray(),
            "nested/valid.conf" to "[Interface]\nPrivateKey = test\n".toByteArray(),
        )
        val contentResolver = mockk<ContentResolver>()
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns null
        every { contentResolver.openInputStream(any()) } returns ByteArrayInputStream(zip)
        val added = mutableListOf<Pair<Config?, String>>()
        val parsedConfig = mockk<Config>()
        mockkObject(WireguardManager)
        coEvery { WireguardManager.addConfig(any(), any()) } answers {
            val config = firstArg<Config?>()
            val name = secondArg<String>()
            added += config to name
            config
        }
        var message: CharSequence = ""

        TunnelImporter.importTunnel(
            contentResolver,
            Uri.parse("content://test/import.zip"),
            configParser = { input ->
                val text = input.readBytes().decodeToString()
                if (text.contains("[Nope]")) throw java.io.IOException("invalid config") else parsedConfig
            },
        ) { message = it }

        assertEquals(listOf("valid"), added.map { it.second })
        assertTrue(message.isNotEmpty())
    }

    private fun zipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
