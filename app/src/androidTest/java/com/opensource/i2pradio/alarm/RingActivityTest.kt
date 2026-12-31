package com.opensource.i2pradio.alarm

import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.ui.PreferencesHelper
import org.junit.Assert.assertEquals
import org.junit.Test

class RingActivityTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext

    /** An alarm usually starts the app, so no other screen has set what the user chose. */
    @Test
    fun isDarkOrLightAsChosenInTheApp() {
        val before = PreferencesHelper.getThemeMode(context)
        val now = AppCompatDelegate.getDefaultNightMode()
        try {
            for ((mode, night) in listOf(AppCompatDelegate.MODE_NIGHT_YES to Configuration.UI_MODE_NIGHT_YES, AppCompatDelegate.MODE_NIGHT_NO to Configuration.UI_MODE_NIGHT_NO)) {
                PreferencesHelper.saveThemeMode(context, mode)
                test.runOnMainSync { AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) }
                ringing()
                ActivityScenario.launch<RingActivity>(RingActivity.intent(context)).use { screen ->
                    screen.onActivity { assertEquals(night, it.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) }
                }
            }
        } finally {
            AlarmStore.get(context).update { AlarmState() }
            PreferencesHelper.saveThemeMode(context, before)
            test.runOnMainSync { AppCompatDelegate.setDefaultNightMode(now) }
        }
    }

    /** Only stored, so that the screen stays open. */
    private fun ringing() = System.currentTimeMillis().let { now ->
        AlarmStore.get(context).update { AlarmState(listOf(Alarm(1, 0, 0, 1, doneDay = 1)), Ringing(setOf(1), now, now), now) }
    }
}
