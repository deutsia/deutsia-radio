package com.opensource.i2pradio.alarm

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.os.UserManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.alarm.RingScreen
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.applyLook
import com.opensource.i2pradio.ui.theme.colorSystemBars
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * The screen of an alarm that rings, over the lock of the phone. It opens nothing of the library, so it needs no
 * login, and it can be there before the phone was unlocked for the first time: then no setting can be read.
 */
class RingActivity : AppCompatActivity() {

    private val canRead by lazy { UserManagerCompat.isUserUnlocked(this) }

    override fun attachBaseContext(newBase: Context) {
        // The alarm has usually started the app, and only its main screen does this else.
        if (UserManagerCompat.isUserUnlocked(newBase)) AppCompatDelegate.setDefaultNightMode(PreferencesHelper.getThemeMode(newBase))
        super.attachBaseContext(if (UserManagerCompat.isUserUnlocked(newBase)) LocaleHelper.applyLanguage(newBase) else newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (canRead) applyLook()
        showOverLock()
        // Only its buttons end it. A half asleep hand finds back by itself.
        onBackPressedDispatcher.addCallback(this) { }
        val look = if (canRead) Look.stored(this) else Look()
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        colorSystemBars(look.colors(this, dark).page.toArgb())
        val store = AlarmStore.get(this)
        setContent {
            val stored by store.state.collectAsStateWithLifecycle()
            val ring by AlarmService.state.collectAsStateWithLifecycle()
            val since = stored.ringing?.since
            if (since != null) RadioTheme(look, dark) {
                // Without the service Android plays the sound, and there is nothing to tell but the time.
                RingScreen(since, ring?.takeIf { it.isRinging }, { act(AlarmScheduler::stop) }) {
                    act { AlarmScheduler.snooze(it, AlarmRepository.SNOOZE_MINUTES) }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                store.state.collectLatest { state ->
                    val ringing = state.ringing
                    // It also ends by itself, and may be over since long if the app died with it.
                    if (ringing != null) delay(ringing.joinedAt + AlarmTiming.LATE_MILLIS - System.currentTimeMillis())
                    finish()
                }
            }
        }
    }

    private fun showOverLock() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
    }

    private fun act(change: (Context) -> Unit) {
        val app = applicationContext
        appScope.launch(Dispatchers.IO) { change(app) }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, RingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }
}
