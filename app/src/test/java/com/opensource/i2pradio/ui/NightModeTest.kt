package com.opensource.i2pradio.ui

import android.content.res.Configuration.UI_MODE_NIGHT_NO
import android.content.res.Configuration.UI_MODE_NIGHT_YES
import android.content.res.Configuration.UI_MODE_TYPE_NORMAL
import androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
import androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
import androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_UNSPECIFIED
import androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NightModeTest {

    private val lightSystem = UI_MODE_TYPE_NORMAL or UI_MODE_NIGHT_NO
    private val darkSystem = UI_MODE_TYPE_NORMAL or UI_MODE_NIGHT_YES

    @Test
    fun `a fixed theme does not depend on the system`() {
        listOf(lightSystem, darkSystem).forEach {
            assertTrue(isNight(it, MODE_NIGHT_YES))
            assertFalse(isNight(it, MODE_NIGHT_NO))
        }
    }

    @Test
    fun `the system default follows the system`() {
        listOf(MODE_NIGHT_FOLLOW_SYSTEM, MODE_NIGHT_UNSPECIFIED).forEach {
            assertTrue(isNight(darkSystem, it))
            assertFalse(isNight(lightSystem, it))
        }
    }
}
