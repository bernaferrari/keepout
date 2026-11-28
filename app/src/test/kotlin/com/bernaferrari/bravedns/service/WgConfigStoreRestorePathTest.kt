package com.bernaferrari.bravedns.service

import android.content.Context
import com.bernaferrari.bravedns.database.WgConfigFilesRepository
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WgConfigStoreRestorePathTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun restoreTargetKeepsImportedFilenameAlreadyInsideConfigDir() {
        val configDir = temporary.newFolder("wireguard")
        val imported = File(configDir, "wg1-backup.conf")

        val target = newStore().resolveRestoredConfigTarget(configDir, 1, imported.absolutePath)

        assertEquals(File(configDir.canonicalFile, imported.name), target)
    }

    @Test
    fun restoreTargetRelocatesForeignCrossPackagePathInsideConfigDir() {
        val configDir = temporary.newFolder("wireguard")
        val foreign = "/data/user/10/other.pkg/files/wireguard/wg1.conf"

        val target = newStore().resolveRestoredConfigTarget(configDir, 1, foreign)

        assertEquals(configDir.canonicalFile, target.parentFile)
        assertTrue(target.name.startsWith("wg1-"))
        assertTrue(target.name.endsWith(".conf"))
        assertNotEquals("wg1.conf", target.name)
    }

    @Test
    fun restoreTargetRelocatesTraversalPathInsideConfigDir() {
        val configDir = temporary.newFolder("wireguard")
        val traversal = File(configDir, "../shared_prefs/evil.xml").absolutePath

        val target = newStore().resolveRestoredConfigTarget(configDir, 7, traversal)

        assertEquals(configDir.canonicalFile, target.parentFile)
        assertTrue(target.name.startsWith("wg7-"))
        assertTrue(target.name.endsWith(".conf"))
        assertNotEquals("evil.xml", target.name)
    }

    private fun newStore(): WgConfigStore =
        WgConfigStore(mockk<Context>(), mockk<WgConfigFilesRepository>())
}
