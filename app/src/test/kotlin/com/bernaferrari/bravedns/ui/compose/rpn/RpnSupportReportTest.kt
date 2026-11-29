/*
 * Copyright 2026 RethinkDNS and its authors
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
package com.bernaferrari.bravedns.ui.compose.rpn

import Logger
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.database.SubscriptionStateHistoryDao
import com.bernaferrari.bravedns.database.SubscriptionStatus
import com.bernaferrari.bravedns.database.SubscriptionStatusDao
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager
import com.bernaferrari.bravedns.scheduler.EnhancedBugReport
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.File
import com.bernaferrari.bravedns.ui.deleteDiagnosticShareAllocation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RpnSupportReportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        stopKoin()
        unmockkAll()
    }

    @Test
    fun `support report emits token presence but never raw or partial secrets`() {
        val status = SubscriptionStatus().apply {
            accountId = "a"
            purchaseToken = "tok"
            sessionToken = "session"
            productId = "plus"
            planId = "monthly"
        }

        val report = RpnSupportDiagnostics.buildReport(
            appVersion = "test",
            description = "description",
            category = "Payment",
            statuses = listOf(status),
            history = emptyList(),
            entitlement = null,
            includeStatus = true,
            includeHistory = false,
            includeStats = false,
        )

        assertTrue(report.contains("hasAccountId=true"))
        assertTrue(report.contains("hasPurchaseToken=true"))
        assertFalse(report.contains("tok"))
        assertFalse(report.contains("session"))
        assertFalse(report.contains("account=a"))
    }

    @Test
    fun `all options off creates no attachment and performs no reads`() = runTest {
        val before = context.cacheDir.walkTopDown().count()

        val archive = RpnSupportDiagnostics.create(
            context,
            description = "plain",
            category = "Other",
            includeStatus = false,
            includeHistory = false,
            includeStats = false,
        )

        assertNull(archive)
        assertEquals(before, context.cacheDir.walkTopDown().count())
    }

    @Test
    fun `status archive contains report but no diagnostics entries when stats disabled`() = runTest {
        runCatching { stopKoin() }
        val statusDao = mockk<SubscriptionStatusDao>()
        val historyDao = mockk<SubscriptionStateHistoryDao>()
        coEvery { statusDao.getAllSubscriptions() } returns listOf(SubscriptionStatus())
        startKoin { modules(module { single { statusDao }; single { historyDao } }) }
        val logsDir = File(context.filesDir, Logger.WIRELOG_FOLDER_NAME).apply { mkdirs() }
        val wirelog = File(logsDir, Logger.WIRELOG_FILE_NAME).apply { writeText("benign wirelog") }
        val tombstoneZip = File(context.filesDir, EnhancedBugReport.TOMBSTONE_ZIP_FILE_NAME)
        ZipOutputStream(tombstoneZip.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("tombstone_test.txt"))
            zip.write("benign tombstone".toByteArray())
            zip.closeEntry()
        }

        val archive = try {
            RpnSupportDiagnostics.create(
                context,
                description = "description",
                category = null,
                includeStatus = true,
                includeHistory = false,
                includeStats = false,
            )
        } finally {
            wirelog.delete()
            tombstoneZip.delete()
        }

        requireNotNull(archive)
        try {
            ZipFile(archive).use { zip ->
                val names = zip.entries().toList().map { it.name }
                assertEquals(listOf("diagnostic_report.txt"), names)
                val report = zip.getInputStream(zip.getEntry("diagnostic_report.txt")).readBytes().decodeToString()
                assertFalse(report.contains("DEVICE"))
                assertFalse(report.contains("ENTITLEMENT"))
            }
        } finally {
            deleteDiagnosticShareAllocation(archive)
        }
    }

    @Test
    fun `diagnostics archive includes wirelog tail and tombstone only when stats enabled`() = runTest {
        mockkObject(RpnProxyManager)
        coEvery { RpnProxyManager.getEntitlementDetails() } returns null
        val logsDir = File(context.filesDir, Logger.WIRELOG_FOLDER_NAME).apply { mkdirs() }
        File(logsDir, Logger.WIRELOG_FILE_NAME).writeText("benign wirelog tail")
        val tombstoneZip = File(context.filesDir, EnhancedBugReport.TOMBSTONE_ZIP_FILE_NAME)
        ZipOutputStream(tombstoneZip.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("tombstone_test.txt"))
            zip.write("benign tombstone".toByteArray())
            zip.closeEntry()
        }

        val archive = RpnSupportDiagnostics.create(
            context,
            description = "description",
            category = null,
            includeStatus = false,
            includeHistory = false,
            includeStats = true,
        )

        requireNotNull(archive)
        ZipFile(archive).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals(listOf("diagnostic_report.txt", "wirelogs.txt", "bugreport.zip"), names)
            assertEquals(
                "benign wirelog tail",
                zip.getInputStream(zip.getEntry("wirelogs.txt")).readBytes().decodeToString()
            )
        }
        tombstoneZip.delete()
        deleteDiagnosticShareAllocation(archive)
        File(context.filesDir, "${Logger.WIRELOG_FOLDER_NAME}/${Logger.WIRELOG_FILE_NAME}").delete()
    }

    @Test
    fun `launchEmail returns false without handler and never starts activity`() {
        var starts = 0

        val opened = RpnSupportDiagnostics.launchEmail(
            context,
            description = "description",
            category = "Payment",
            attachment = null,
            recipient = "support@example.com",
            subject = "Support",
            chooserTitle = "Send",
            hasHandler = { false },
            startChooser = { starts++ },
        )

        assertFalse(opened)
        assertEquals(0, starts)
    }

    @Test
    fun `launchEmail sends text only draft without read grant`() {
        var captured: Intent? = null

        val opened = RpnSupportDiagnostics.launchEmail(
            context,
            description = "description",
            category = "Payment",
            attachment = null,
            recipient = "support@example.com",
            subject = "Support",
            chooserTitle = "Send",
            hasHandler = { true },
            startChooser = { captured = it },
        )

        assertTrue(opened)
        val intent = requireNotNull(captured)
        assertNull(intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertTrue(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().contains("No diagnostics are attached."))
    }

    @Test
    fun `launchEmail attaches zip with read grant and selected diagnostics copy`() {
        val archive = com.bernaferrari.bravedns.ui.newDiagnosticShareFile(context.cacheDir, "rpn_support_diagnostics.zip")
        archive.writeBytes(byteArrayOf(1, 2, 3))
        var captured: Intent? = null
        try {
            val opened = RpnSupportDiagnostics.launchEmail(
                context,
                description = "description",
                category = null,
                attachment = archive,
                recipient = "support@example.com",
                subject = "Support",
                chooserTitle = "Send",
                hasHandler = { true },
                startChooser = { captured = it },
            )

            assertTrue(opened)
            val intent = requireNotNull(captured)
            assertNotNull(intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertNotNull(intent.clipData)
            assertTrue(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().contains("Selected diagnostics are attached."))
        } finally {
            deleteDiagnosticShareAllocation(archive)
        }
    }
}
