package com.bernaferrari.bravedns.rpnproxy

import com.bernaferrari.bravedns.database.CountryConfig
import com.bernaferrari.bravedns.database.CountryConfigRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RpnWinServerControllerTest {
    @Test fun `enable rollback removes tunnel when database update fails`() = runTest {
        val repo = mockk<CountryConfigRepository>()
        coEvery { repo.update(any()) } throws IllegalStateException("db failed")
        val added = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val controller = controller(repo, added, removed)
        val config = countryConfig(enabled = false)
        controller.withCache { it.add(config) }

        val result = controller.enableWinServer(config.key)

        assertFalse(result.first)
        assertTrue(added.contains(config.key))
        assertTrue(removed.contains(config.key))
    }

    @Test fun `disable rollback restores tunnel when database update fails`() = runTest {
        val repo = mockk<CountryConfigRepository>()
        coEvery { repo.update(any()) } throws IllegalStateException("db failed")
        val added = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val controller = controller(repo, added, removed)
        val config = countryConfig(enabled = true)
        controller.withCache { it.add(config) }

        val result = controller.disableWinServer(config.key)

        assertFalse(result.first)
        assertTrue(removed.contains(config.key))
        assertTrue(added.contains(config.key))
    }

    private fun controller(
        repo: CountryConfigRepository,
        added: MutableList<String>,
        removed: MutableList<String>
    ): RpnWinServerController {
        return RpnWinServerController(
            countryConfigRepo = repo,
            autoServerId = "AUTO",
            autoCountryCode = "US",
            addWinServer = { key -> added.add(key); Pair(true, "") },
            removeWinServer = { key -> removed.add(key); Pair(true, "") },
            handleRpnHop = { _, _ -> Pair(true, "") },
            refreshProxies = {},
            notifyConnectionMonitor = {},
            notifyServerAdded = {},
            clearServerMeta = {},
            removeProxyMapping = {},
            fetchLocations = { Pair(emptySet(), emptyList()) },
            retryLocationFetch = {}
        )
    }

    private fun countryConfig(enabled: Boolean): CountryConfig {
        return CountryConfig(
            id = "us-1",
            cc = "US",
            name = "United States",
            key = "key-us-1",
            isEnabled = enabled
        )
    }
}
