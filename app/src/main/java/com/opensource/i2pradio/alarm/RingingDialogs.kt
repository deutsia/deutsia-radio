package com.opensource.i2pradio.alarm

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.text.format.DateFormat
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.opensource.i2pradio.AuthenticationActivity
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.Choice
import com.opensource.i2pradio.ui.showChoices
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/**
 * While an alarm rings, every screen of the app can stop it, also that of the login. With notifications
 * switched off there is no other way. It says nothing about the station.
 */
internal class RingingDialogs : Application.ActivityLifecycleCallbacks {
    private val jobs = mutableMapOf<Activity, Job>()

    override fun onActivityStarted(activity: Activity) {
        if (activity !is MainActivity && activity !is AuthenticationActivity) return
        jobs[activity] = activity.lifecycleScope.launch {
            val store = withContext(Dispatchers.IO) { AlarmStore.get(activity) }
            store.state.map { it.ringingAt(System.currentTimeMillis())?.since }.distinctUntilChanged().collectLatest { at ->
                if (at != null) show(activity, at)
            }
        }
    }

    /** Until the alarm is over or the screen is left. Whatever else opens meanwhile, such as the introduction, must not cover it. */
    private suspend fun show(activity: AppCompatActivity, at: Long) {
        var dialog = ask(activity, at)
        var tries = 0
        try {
            while (true) {
                delay(LOOK_MILLIS)
                if (dialog.window?.decorView?.hasWindowFocus() == true) tries = 0
                // It can also be something of the phone that has the focus. That stays above, so not for ever.
                else if (tries < MAX_TRIES && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    tries++
                    dialog.dismiss()
                    dialog = ask(activity, at)
                }
            }
        } finally {
            dialog.dismiss()
        }
    }

    private fun ask(activity: Activity, at: Long): AlertDialog {
        val app = activity.applicationContext
        return showChoices(
            activity, R.string.alarm_title, DateFormat.getTimeFormat(activity).format(Date(at)),
            listOf(
                Choice(R.string.notification_action_stop) { act { AlarmScheduler.stop(app) } },
                Choice(R.string.alarm_snooze) { act { AlarmScheduler.snooze(app, AlarmRepository.SNOOZE_MINUTES) } }
            ),
            isCancelable = false
        )
    }

    private fun act(change: () -> Unit) {
        appScope.launch(Dispatchers.IO) { change() }
    }

    override fun onActivityStopped(activity: Activity) {
        jobs.remove(activity)?.cancel()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private companion object {
        const val LOOK_MILLIS = 500L
        const val MAX_TRIES = 3
    }
}
