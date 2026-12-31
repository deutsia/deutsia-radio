package com.opensource.i2pradio.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.playback.LockScreenNames
import com.opensource.i2pradio.ui.LocaleHelper
import java.util.Date

/**
 * Private ones: a phone that is set to hide sensitive content doesn't show on its locked
 * screen which station is recorded. If the library is encrypted they never name it.
 */
internal object ScheduleNotifications {

    private const val CHANNEL = "ScheduledRecordingChannel"
    private const val RESULT_CHANNEL = "ScheduledRecordingResultChannel"
    private const val OPEN_LIST = 1
    private const val RESULT_TAG = "scheduled_recording_result"
    private const val EXTRA_HAS_NAME = "has_name"

    /** For the moment in which the service doesn't know yet what to record. */
    const val STARTING_ID = 1000

    /** One for each schedule, away from the ids of the other services. */
    fun runningId(scheduleId: Long) = STARTING_ID + 1 + (scheduleId % 1_000_000).toInt()

    fun starting(context: Context): Notification = localized(context).let { texts ->
        running(texts, texts.getString(R.string.schedule_notification_title), texts.getString(R.string.notification_connecting)).build()
    }

    fun running(
        context: Context, scheduleId: Long, stationName: String, phase: RunPhase, endMillis: Long, hidesName: Boolean = hidesNames(context)
    ): Notification {
        val texts = localized(context)
        val until = DateFormat.getTimeFormat(texts).format(Date(endMillis))
        val text = when (phase) {
            RunPhase.CONNECTING -> texts.getString(R.string.notification_connecting)
            RunPhase.RECORDING -> texts.getString(R.string.schedule_recording_until, until)
            RunPhase.WAITING_FOR_ROUTE -> texts.getString(R.string.schedule_waiting_for_route)
            RunPhase.WAITING_FOR_STATION -> texts.getString(R.string.schedule_waiting_for_station, until)
            RunPhase.WAITING_FOR_STORAGE -> texts.getString(R.string.schedule_reason_cannot_save)
        }
        val stop = PendingIntent.getService(
            context, runningId(scheduleId), ScheduledRecordingService.stopIntent(context, scheduleId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return running(texts, shown(texts, stationName, hidesName), text)
            .addAction(R.drawable.ic_media_stop, texts.getString(R.string.notification_action_stop), stop)
            .build()
    }

    private fun running(texts: Context, title: String, text: String) = builder(texts, CHANNEL, title, text)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

    /** Tell how it went. Not if the user has just ended it without a recording. */
    fun showResult(
        context: Context, scheduleId: Long, stationName: String, run: ScheduleRun, hidesName: Boolean = hidesNames(context)
    ) {
        val isUsersChoice = run.reason == RunReason.STOPPED || run.reason == RunReason.CHANGED
        if (run.state == RunState.RUNNING || (run.state == RunState.MISSED && isUsersChoice)) return
        val texts = localized(context)
        val title = texts.getString(
            when (run.state) {
                RunState.SAVED -> R.string.schedule_result_saved
                RunState.PARTLY -> if (isUsersChoice) R.string.schedule_result_saved else R.string.schedule_result_partly
                else -> R.string.schedule_result_missed
            }
        )
        val why = run.reason?.takeUnless { isUsersChoice }?.let { texts.getString(textOf(it)) }
        val text = listOfNotNull(shown(texts, stationName, hidesName), why).joinToString("\n")
        createChannels(texts)
        manager(context).notify(
            RESULT_TAG, runningId(scheduleId),
            builder(texts, RESULT_CHANNEL, title, text, toList = true)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .addExtras(Bundle().apply { putBoolean(EXTRA_HAS_NAME, !hidesName) })
                .build()
        )
    }

    private fun namedResults(context: Context) = manager(context).activeNotifications
        .filter { it.tag == RESULT_TAG && it.notification.extras.getBoolean(EXTRA_HAS_NAME) }

    fun hasNamedResults(context: Context) = namedResults(context).isNotEmpty()

    /** The user wants no names on the locked phone any more. The list of recordings still has the results. */
    fun removeNamedResults(context: Context) = namedResults(context).forEach { manager(context).cancel(it.tag, it.id) }

    /** After the results have moved into the encrypted library, where the user sees them now. @param except schedules whose result is still outside */
    fun removeResults(context: Context, except: Set<Long>) {
        val kept = except.map(::runningId)
        manager(context).activeNotifications.filter { it.tag == RESULT_TAG && it.id !in kept }.forEach { manager(context).cancel(it.tag, it.id) }
    }

    /** These stay as they are when the phone is locked later, so the name is never in them then. */
    private fun hidesNames(context: Context) = LockScreenNames.areHidden(context)

    private fun shown(texts: Context, stationName: String, hidesName: Boolean): String =
        if (hidesName || stationName.isEmpty()) texts.getString(R.string.schedule_notification_title) else stationName

    /** Also for the list of schedules. */
    @StringRes
    fun textOf(reason: RunReason): Int = when (reason) {
        RunReason.STOPPED -> R.string.schedule_reason_stopped
        RunReason.CHANGED -> R.string.schedule_reason_changed
        RunReason.BLOCKED -> R.string.schedule_reason_blocked
        RunReason.NO_CONNECTION -> R.string.schedule_reason_no_connection
        RunReason.CANNOT_SAVE -> R.string.schedule_reason_cannot_save
        RunReason.NOT_STARTED -> R.string.schedule_reason_not_started
        RunReason.NOT_ALLOWED -> R.string.schedule_reason_not_allowed
        RunReason.APP_STOPPED -> R.string.schedule_reason_app_stopped
        RunReason.OUT_OF_DATE -> R.string.schedule_sync_failed
        RunReason.STREAM_ENDED -> R.string.schedule_reason_stream_ended
    }

    private fun builder(texts: Context, channel: String, title: String, text: String, toList: Boolean = false): NotificationCompat.Builder {
        val open = PendingIntent.getActivity(
            // Extras alone do not tell two of them apart.
            texts, if (toList) OPEN_LIST else 0,
            Intent(texts, MainActivity::class.java).apply {
                if (toList) putExtra(MainActivity.EXTRA_SCROLL_TO_TAB, MainActivity.TAB_SETTINGS)
                    .putExtra(MainActivity.EXTRA_SETTINGS_SECTION, MainActivity.SETTINGS_SECTION_RECORDINGS)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val public = NotificationCompat.Builder(texts, channel)
            .setContentTitle(texts.getString(R.string.schedule_notification_title))
            .setSmallIcon(R.drawable.ic_media_radio)
            .build()
        return NotificationCompat.Builder(texts, channel)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_media_radio)
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
    }

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val texts = localized(context)
        manager(context).createNotificationChannels(
            listOf(
                NotificationChannel(
                    CHANNEL, texts.getString(R.string.schedule_channel_name), NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = texts.getString(R.string.schedule_channel_description)
                    setShowBadge(false)
                },
                NotificationChannel(
                    RESULT_CHANNEL, texts.getString(R.string.schedule_results_channel_name), NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = texts.getString(R.string.schedule_results_channel_description) }
            )
        )
    }

    /** In the language that was chosen in the app. */
    private fun localized(context: Context): Context = LocaleHelper.applyLanguage(context.applicationContext)

    fun manager(context: Context): NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
}
