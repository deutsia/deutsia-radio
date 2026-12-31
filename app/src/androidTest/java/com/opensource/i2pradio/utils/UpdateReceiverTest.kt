package com.opensource.i2pradio.utils

import android.app.NotificationManager
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What an old version has left beside an encrypted library goes with the next login, so the user has to hear of it. */
class UpdateReceiverTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = OwnLibrary(context)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val title = context.getString(R.string.update_title)

    @Before
    fun setUp() {
        own.begin()
        own.restart()
        own.add("Eins")
    }

    @After
    fun tearDown() {
        UpdateReceiver.forget(context)
        own.end()
    }

    private fun updated() {
        UpdateReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        Thread.sleep(500)
    }

    private fun shown() = manager.activeNotifications.count { it.notification.extras.getCharSequence("android.title").toString() == title }

    @Test
    fun onlyAnEncryptedLibraryThatNobodyHasOpenedSinceIsToldOf() {
        updated()
        assertEquals("nothing changes without encryption", 0, shown())
        own.setPassword(PASSWORD)
        own.setEncrypted(PASSWORD, true)
        own.restart()
        updated()
        assertEquals("it is up to date", 0, shown())

        // As versions up to 1.9.1 leave it
        assertTrue(RecordingKeys.folder(context).deleteRecursively())
        assertTrue(UpdateReceiver.isUnfinished(context))
        updated()
        assertEquals(1, shown())
        own.logIn(PASSWORD)
        Thread.sleep(500)
        assertEquals(0, shown())
        assertFalse(UpdateReceiver.isUnfinished(context))
    }

    private companion object {
        const val PASSWORD = "nur ein Test"
    }
}
