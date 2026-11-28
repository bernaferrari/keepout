package com.bernaferrari.bravedns.backup

import com.bernaferrari.bravedns.util.Constants.Companion.WIREGUARD_FOLDER_NAME
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RestoreWireguardTransactionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `install materializes imported configs immediately and rollback restores exact original directory`() {
        val filesDir = temporary.newFolder("files")
        val live = File(filesDir, WIREGUARD_FOLDER_NAME).apply { mkdirs() }
        File(live, "wg7.conf").writeText("original-7")
        File(live, "wg8.conf").writeText("stale-8")
        val source = temporary.newFolder("archive")
        File(source, "7.conf").writeText("restored-7")
        val workspace = temporary.newFolder("workspace")

        val transaction = stageWireguardRestore(filesDir, source, workspace)

        assertEquals("original-7", File(live, "wg7.conf").readText())
        assertTrue(File(live, "wg8.conf").exists())

        transaction.install()

        assertEquals("restored-7", File(live, "wg7.conf").readText())
        assertFalse(File(live, "wg8.conf").exists())

        transaction.rollback()

        assertEquals("original-7", File(live, "wg7.conf").readText())
        assertEquals("stale-8", File(live, "wg8.conf").readText())
        assertEquals(setOf("wg7.conf", "wg8.conf"), live.list().orEmpty().toSet())
    }

    @Test
    fun `empty archive installs an empty managed config directory`() {
        val filesDir = temporary.newFolder("files")
        val live = File(filesDir, WIREGUARD_FOLDER_NAME).apply { mkdirs() }
        File(live, "wg7.conf").writeText("original-7")
        val source = temporary.newFolder("archive")
        val workspace = temporary.newFolder("workspace")

        stageWireguardRestore(filesDir, source, workspace).install()

        assertTrue(live.isDirectory)
        assertEquals(emptyList<String>(), live.list().orEmpty().toList())
    }
}
