package com.opensource.i2pradio

import android.app.Activity
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class LockWhenLeftTest {
    private var locked = 0
    private val screens = LockWhenLeft { locked++ }
    private fun screen(isTurned: Boolean = false) = mockk<Activity> { every { isChangingConfigurations } returns isTurned }

    /** The phone was unlocked for the first time while an alarm rang, so nobody saw its screen start. */
    @Test
    fun theLibraryStaysOpenAfterTheLoginAlthoughAnAlarmRangBeforeTheFirstUnlock() {
        screens.onActivityStopped(screen())
        assertEquals(0, locked)
        val main = screen()
        val login = screen()
        screens.onActivityStarted(main)
        screens.onActivityStarted(login)
        screens.onActivityStopped(main)
        assertEquals("The login is seen", 0, locked)
        screens.onActivityStarted(main)
        screens.onActivityStopped(login)
        assertEquals("The app is seen", 0, locked)
        screens.onActivityStopped(main)
        assertEquals(1, locked)
    }

    @Test
    fun leavingTheLoginLocks() {
        val login = screen()
        screens.onActivityStarted(login)
        screens.onActivityStopped(login)
        assertEquals(1, locked)
    }

    @Test
    fun aScreenThatIsMadeAnewIsNotLeft() {
        val old = screen(isTurned = true)
        screens.onActivityStarted(old)
        screens.onActivityStopped(old)
        assertEquals(0, locked)
    }
}
