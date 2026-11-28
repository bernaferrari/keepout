/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.datastore

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class AndroidPreferencesStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun newStore(file: File) = AndroidPreferencesStore(
        context,
        produceFile = { file },
        migrations = emptyList(),
    )

    @Test
    fun rapidAlternatingWritesFlushInOrderAndSurviveReopen() = runBlocking {
        val file = File(temporary.root, "rapid.preferences_pb")
        val store = newStore(file)
        var toggle by store.boolean("toggle", false)
        var count by store.int("count", 0)
        var text by store.string("text", "")

        repeat(100) { index ->
            toggle = index % 2 == 0
            count = index
            text = "value-$index"
        }
        store.flush()
        store.close()

        val expectedToggle = toggle
        val expectedCount = count
        val expectedText = text
        val reopened = newStore(file)
        var reopenedToggle by reopened.boolean("toggle", true)
        var reopenedCount by reopened.int("count", -1)
        var reopenedText by reopened.string("text", "missing")

        assertEquals(expectedToggle, reopenedToggle)
        assertEquals(expectedCount, reopenedCount)
        assertEquals(expectedText, reopenedText)
    }

    @Test
    fun restoreQueuedBehindWritesCompletesReplacesDiskAndEmitsChanges() = runBlocking {
        val file = File(temporary.root, "restore.preferences_pb")
        val store = newStore(file)
        var burst by store.int("burst", 0)
        repeat(100) { burst = it }

        val emissions = Channel<String>(Channel.UNLIMITED)
        val collector = launch {
            store.preferenceKeyChanges.collect { emissions.trySend(it) }
        }
        val snapshot = mapOf<String, Any>(
            "flag" to true,
            "count" to 42,
            "long" to 9_000_000_000L,
            "text" to "restored",
        )

        withTimeout(5_000) { store.restoreAndAwait(snapshot) }

        assertEquals(snapshot, store.snapshot())
        store.close()
        val reopened = newStore(file)
        assertEquals(snapshot, reopened.snapshot())

        val seen = mutableSetOf<String>()
        withTimeout(5_000) {
            while (!seen.containsAll(snapshot.keys)) {
                seen += emissions.receive()
            }
        }
        collector.cancel()
    }

    @Test
    fun snapshotAndRestorePreserveAllSupportedTypes() = runBlocking {
        val sourceFile = File(temporary.root, "source.preferences_pb")
        val targetFile = File(temporary.root, "target.preferences_pb")
        val source = newStore(sourceFile)
        var flag by source.boolean("flag", false)
        var count by source.int("count", 0)
        var large by source.long("large", 0L)
        var text by source.string("text", "")
        flag = true
        count = 123
        large = 9_000_000_000L
        text = "all-types"
        source.flush()

        val snapshot = source.snapshot()
        val target = newStore(targetFile)
        target.restore(snapshot)
        target.flush()
        target.close()

        val reopened = newStore(targetFile)
        var reopenedFlag by reopened.boolean("flag", false)
        var reopenedCount by reopened.int("count", 0)
        var reopenedLarge by reopened.long("large", 0L)
        var reopenedText by reopened.string("text", "")
        assertEquals(true, reopenedFlag)
        assertEquals(123, reopenedCount)
        assertEquals(9_000_000_000L, reopenedLarge)
        assertEquals("all-types", reopenedText)
    }
    @Test
    fun writesIssuedWhileRestoreIsInFlightSurviveInCacheAndOnDisk() = runBlocking {
        val file = File(temporary.root, "restore-race.preferences_pb")
        val store = newStore(file)
        var warmup by store.int("warmup", 0)
        repeat(150) { warmup = it }

        val snapshot = mapOf<String, Any>(
            "restore-collision" to 1,
            "restore-text" to "restored",
        )
        val restore = async(start = CoroutineStart.UNDISPATCHED) {
            store.restoreAndAwait(snapshot)
        }

        var lateFlag by store.boolean("late-flag", false)
        var lateCollision by store.int("restore-collision", 0)
        var lateLarge by store.long("late-large", 0L)
        var lateText by store.string("late-text", "")
        lateFlag = true
        lateCollision = 999
        lateLarge = 9_000_000_000L
        lateText = "written-during-restore"

        withTimeout(5_000) { restore.await() }
        store.flush()

        val cache = store.snapshot()
        assertEquals(true, cache["late-flag"])
        assertEquals(999, cache["restore-collision"])
        assertEquals(9_000_000_000L, cache["late-large"])
        assertEquals("written-during-restore", cache["late-text"])
        assertEquals("restored", cache["restore-text"])
        store.close()

        val reopened = newStore(file)
        val disk = reopened.snapshot()
        assertEquals(true, disk["late-flag"])
        assertEquals(999, disk["restore-collision"])
        assertEquals(9_000_000_000L, disk["late-large"])
        assertEquals("written-during-restore", disk["late-text"])
        assertEquals("restored", disk["restore-text"])
        reopened.close()
    }

}
