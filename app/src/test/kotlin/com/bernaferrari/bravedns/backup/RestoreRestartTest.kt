package com.bernaferrari.bravedns.backup

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.backup.BackupHelper.Companion.INTENT_RESTART_APP
import com.bernaferrari.bravedns.ui.HomeScreenActivity
import com.bernaferrari.bravedns.ui.LauncherActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class RestoreRestartTest {
    @Test
    fun `restart intent targets private home activity with restart task flags`() {
        val context = ApplicationProvider.getApplicationContext<Application>()

        val intent = RestoreRestart.restartIntent(context)

        assertEquals(ComponentName(context, HomeScreenActivity::class.java), intent.component)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertTrue(intent.getBooleanExtra(INTENT_RESTART_APP, false))
    }

    @Test
    fun `public launcher does not forward arbitrary extras`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val incoming = Intent(context, LauncherActivity::class.java)
            .putExtra(INTENT_RESTART_APP, true)
            .putExtra("arbitrary", "value")

        val activity = Robolectric.buildActivity(LauncherActivity::class.java, incoming).create().get()
        val started = shadowOf(activity).nextStartedActivity

        assertEquals(HomeScreenActivity::class.java.name, started.component?.className)
        assertFalse(started.hasExtra(INTENT_RESTART_APP))
        assertFalse(started.hasExtra("arbitrary"))
    }
}
