package com.opensource.i2pradio.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatMovedTest : RealAppTest() {
    @Test
    fun whoUpdatesIsToldOnceWhatMoved() {
        context.getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE).edit().putBoolean("tell_what_moved", true).commit()
        screen.recreate()
        onView(withText(R.string.moved_title)).inRoot(isDialog()).check(matches(isDisplayed()))
        onView(withText(containsString(text(R.string.lib_your_order)))).inRoot(isDialog()).check(matches(isDisplayed()))
        // Turning the phone does not answer it.
        screen.recreate()
        onView(withText(android.R.string.ok)).inRoot(isDialog()).perform(click())
        assertFalse(PreferencesHelper.hasToTellWhatMoved(context))
        screen.recreate()
        onView(withText(R.string.moved_title)).check(doesNotExist())
    }

    @Test
    fun theEqualizerIsThereWithoutAStation() {
        val was = PreferencesHelper.isEqualizerEnabled(context)
        PreferencesHelper.setEqualizerEnabled(context, false)
        try {
            link(MainActivity.TAB_SETTINGS)
            tapScrolled(R.string.settings_playback)
            tapScrolled(R.string.equalizer)
            wait("The sheet") { shown(hasText(text(R.string.player_volume_detail))) }
            // Not every test device has one, but this one says so then.
            wait("The equalizer") { shown(hasText(text(R.string.player_reset))) || shown(hasText(text(R.string.player_equalizer_missing))) }
            assertTrue("This device has one", shown(hasText(text(R.string.player_reset))))
        } finally {
            PreferencesHelper.setEqualizerEnabled(context, was)
        }
    }

    private fun tapScrolled(id: Int) {
        see(id)
        rule.onNode(hasText(text(id)) and isButtonOrLine()).performScrollTo().performClick()
    }

    private fun isButtonOrLine() = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)
}
