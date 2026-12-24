package com.opensource.i2pradio.ui.shell

import androidx.compose.ui.test.hasTestTag
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Test

class IntroTest : RealAppTest() {
    @After
    fun seen() = PreferencesHelper.setShowsIntro(context, false)

    private fun ended() {
        wait("The end") { !shown(hasTestTag("intro")) }
        assertFalse(PreferencesHelper.showsIntro(context))
    }

    @Test
    fun itGoesPageByPageAndKeepsItsPlaceWhenTheScreenTurns() {
        PreferencesHelper.setShowsIntro(context, true)
        see(R.string.intro_welcome)
        tap(R.string.player_next)
        see(R.string.intro_start)
        screen.recreate()
        see(R.string.intro_start)
        tap(R.string.player_next)
        see(R.string.intro_extras)
        tap(R.string.intro_done)
        ended()
        screen.recreate()
        onTab(R.string.tab_radios)
        assertFalse(shown(hasTestTag("intro")))
    }

    @Test
    fun itCanBeSkippedAndLeadsToAndroidAuto() {
        PreferencesHelper.setShowsIntro(context, true)
        see(R.string.intro_welcome)
        tap(R.string.intro_skip)
        ended()
        PreferencesHelper.setShowsIntro(context, true)
        see(R.string.intro_welcome)
        repeat(2) { tap(R.string.player_next) }
        tap(R.string.set_auto_title)
        ended()
        see(R.string.set_auto_show)
    }
}
