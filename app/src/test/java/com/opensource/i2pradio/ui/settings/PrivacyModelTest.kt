package com.opensource.i2pradio.ui.settings

import android.app.Application
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.Refusal
import com.opensource.i2pradio.utils.RefusedException
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The lock is turned on again, and the app has a password from before. */
@OptIn(ExperimentalCoroutinesApi::class)
class PrivacyModelTest {
    private val app = mockk<Application>(relaxed = true)
    private val model by lazy { PrivacyModel(app).apply { shows(SettingsPage.TURN_ON_LOCK) } }
    @Volatile
    private var isDone = false

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        mockkObject(PreferencesHelper, LibraryLock)
        justRun { PreferencesHelper.setAppLockEnabled(any(), any()) }
        justRun { PreferencesHelper.setRequireAuthOnLaunch(any(), any()) }
        every { LibraryLock.verify(any(), any()) } answers {
            if (String(secondArg<CharArray>()) != "right") throw RefusedException(Refusal.WRONG_PASSWORD)
        }
    }

    @After
    fun tearDown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun answer(password: String) {
        model.type(PasswordField.CURRENT, password)
        model.lockAgain { isDone = true }
        val end = System.currentTimeMillis() + 10_000
        while (model.work != null || !isDone && model.errors.isEmpty()) {
            assertTrue("No answer", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    @Test
    fun `a forgotten password does not lock the app`() {
        answer("")
        assertEquals(R.string.auth_enter_password, model.errors[PasswordField.CURRENT])
        answer("wrong")
        assertEquals(R.string.lock_wrong, model.errors[PasswordField.CURRENT])
        assertTrue(!isDone)
        verify(exactly = 0) { PreferencesHelper.setAppLockEnabled(any(), any()) }
    }

    @Test
    fun `the right password turns it on`() {
        answer("right")
        assertTrue(isDone)
        verify { PreferencesHelper.setAppLockEnabled(app, true) }
        verify { PreferencesHelper.setRequireAuthOnLaunch(app, true) }
    }
}
