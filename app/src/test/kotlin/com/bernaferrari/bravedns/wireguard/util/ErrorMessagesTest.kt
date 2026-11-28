package com.bernaferrari.bravedns.wireguard.util

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.wireguard.BadConfigException
import java.io.IOException
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class ErrorMessagesTest {
    @Test
    fun nestedBadConfigExceptionWithNonInvalidKeyReasonDoesNotCrash() {
        val nested = BadConfigException(
            BadConfigException.Section.INTERFACE,
            BadConfigException.Location.PRIVATE_KEY,
            IOException("nested"),
        )
        val outer = BadConfigException(
            BadConfigException.Section.INTERFACE,
            BadConfigException.Location.PRIVATE_KEY,
            nested,
        )

        val message = ErrorMessages[ApplicationProvider.getApplicationContext(), outer]

        assertTrue(message.isNotEmpty())
    }
}
