package com.bernaferrari.bravedns.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeBackupControllerTest {
    @Test
    fun backupFileNamesAreAcceptedCaseInsensitively() {
        assertTrue(isBackupFileName("backup.rbk"))
        assertTrue(isBackupFileName("backup.RBK"))
    }

    @Test
    fun nonBackupFileNamesAreRejected() {
        assertFalse(isBackupFileName("backup.txt"))
        assertFalse(isBackupFileName(null))
    }
}
