package com.opensource.i2pradio.ui.shell

import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.hasTestTag
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.opensource.i2pradio.MainActivity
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
    fun itIsThereIfTheScreenWasOffAtTheFirstStart() {
        screen.close()
        PreferencesHelper.setShowsIntro(context, true)
        try {
            shell("input keyevent 223")
            Thread.sleep(2_000)
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Thread.sleep(5_000)
            shell("input keyevent 224")
            shell("wm dismiss-keyguard")
            see(R.string.intro_welcome)
            tap(R.string.intro_skip)
            ended()
        } finally {
            shell("input keyevent 224")
            shell("wm dismiss-keyguard")
            main {
                val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                Stage.entries.filter { it != Stage.DESTROYED }.flatMap(monitor::getActivitiesInStage).forEach { it.finish() }
            }
        }
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(command)).use { it.readBytes() }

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
