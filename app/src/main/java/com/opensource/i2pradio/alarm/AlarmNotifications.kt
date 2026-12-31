package com.opensource.i2pradio.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.os.UserManagerCompat
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.ui.LocaleHelper
import java.util.Date

/** The alarm can be stopped and snoozed here, on the locked phone too, so no screen is needed. */
internal object AlarmNotifications {

    private const val CHANNEL = "AlarmChannel"
    private const val SOON_CHANNEL = "AlarmSoonChannel"
    private const val PLAIN_CHANNEL = "AlarmPlainChannel"

    // Each has its own, so that a ring counts as a new one and is shown at the top.
    const val SOON_ID = 5101
    const val RINGING_ID = 5102
    const val PLAIN_ID = 5103
    private const val SNOOZED_ID = 5104
    private const val RESULT_ID = 5105

    /** For the service, before it rings. [state] is null for the moment in which it doesn't know yet. The station is not named. */
    fun soon(context: Context, state: AlarmRing?): Notification {
        val texts = localized(context)
        val at = state?.at
        val text = if (state == null || state.connects) R.string.alarm_connecting else state.trouble?.let(::textOf)
        val title = if (at == null) texts.getString(R.string.alarm_title) else texts.getString(R.string.alarm_at, time(texts, at))
        return builder(texts, SOON_CHANNEL, title, text?.let(texts::getString))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply { if (at != null) addAction(turnOff(texts, at)) }
            .build()
    }

    fun ringing(context: Context, state: AlarmRing): Notification {
        val texts = localized(context)
        val title = texts.getString(R.string.alarm_at, time(texts, state.at))
        val builder = ringing(texts, CHANNEL, title, textOf(texts, state))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setDeleteIntent(button(texts, AlarmReceiver.ACTION_SHOW))
        // For a phone that is set to hide sensitive content. It has the buttons, too.
        return builder.setPublicVersion(ringing(texts, CHANNEL, title, null).build()).build()
    }

    private fun ringing(texts: Context, channel: String, title: String, text: String?) = builder(texts, channel, title, text)
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setContentIntent(ringScreen(texts))
        // Android opens it if the phone is locked or its screen is off, and else shows the notification over what is open.
        .setFullScreenIntent(ringScreen(texts), true)
        // Or Android puts it together with an old one, and its buttons are out of sight.
        .setGroup("ring")
        .addAction(R.drawable.ic_media_stop, texts.getString(R.string.notification_action_stop), button(texts, AlarmReceiver.ACTION_STOP))
        .addAction(0, texts.getString(R.string.alarm_snooze), button(texts, AlarmReceiver.ACTION_SNOOZE))

    private fun ringScreen(context: Context) = PendingIntent.getActivity(
        context, 1, RingActivity.intent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Station and way, or why the phone sounds instead. */
    private fun textOf(texts: Context, state: AlarmRing): String? {
        val trouble = state.trouble?.takeIf { state.sound != Sound.STATION }?.let(::textOf)?.let(texts::getString)
        val way = when (state.network) {
            null -> null
            ProxyType.NONE -> texts.getString(R.string.way_normal)
            ProxyType.TOR -> "Tor"
            ProxyType.I2P -> "I2P"
            ProxyType.CUSTOM -> texts.getString(R.string.way_proxy)
        }
        return listOfNotNull(state.stationName, trouble ?: way.takeIf { state.stationName != null }).joinToString(" · ").ifEmpty { null }
    }

    /** Also for screens. Null if there is nothing to explain. */
    @StringRes
    fun textOf(trouble: AlarmTrouble): Int? = when (trouble) {
        AlarmTrouble.NO_STATION, AlarmTrouble.PHONE_NOT_UNLOCKED -> null
        AlarmTrouble.STATION_GONE -> R.string.alarm_station_gone
        AlarmTrouble.STATION_UNKNOWN -> R.string.alarm_station_unknown
        AlarmTrouble.TOR_MISSING -> R.string.alarm_tor_missing
        AlarmTrouble.I2P_MISSING -> R.string.alarm_i2p_missing
        AlarmTrouble.PROXY_MISSING -> R.string.alarm_proxy_missing
        AlarmTrouble.NOT_ANSWERING -> R.string.alarm_not_answering
    }

    /**
     * Android plays the sound of the phone with it, until the user reacts. Its volume is that of alarms.
     * @param at the time to which the alarm was set
     */
    fun ringWithoutService(context: Context, at: Long, forMillis: Long) {
        createChannels(context)
        val texts = localized(context)
        val notification = ringing(texts, PLAIN_CHANNEL, texts.getString(R.string.alarm_at, time(texts, at)), null)
            .setTimeoutAfter(forMillis.coerceIn(1, AlarmTiming.LATE_MILLIS))
            .setDeleteIntent(button(texts, AlarmReceiver.ACTION_STOP))
            .apply {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                    setSound(Settings.System.DEFAULT_ALARM_ALERT_URI, android.media.AudioManager.STREAM_ALARM)
                }
            }
            .build()
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        manager(context).notify(PLAIN_ID, notification)
    }

    fun isPlainShown(context: Context) = manager(context).activeNotifications.any { it.id == PLAIN_ID }

    /** That of the service. It can outlive an app that has died, see [AlarmService]. */
    fun cancelRinging(context: Context) = manager(context).cancel(RINGING_ID)

    fun cancelPlain(context: Context) = manager(context).cancel(PLAIN_ID)

    /** @param until null if nothing is snoozed */
    fun showSnoozed(context: Context, until: Long?) {
        if (until == null) return manager(context).cancel(SNOOZED_ID)
        createChannels(context)
        val texts = localized(context)
        val notification = builder(texts, SOON_CHANNEL, texts.getString(R.string.alarm_title), texts.getString(R.string.alarm_snoozed_until, time(texts, until)))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(turnOff(texts, until))
            .build()
        manager(context).notify(SNOOZED_ID, notification)
    }

    fun showMissed(context: Context, at: Long) = showResult(context, R.string.alarm_missed, R.string.alarm_missed_why, at)

    fun showUnheard(context: Context, at: Long) = showResult(context, R.string.alarm_unheard, R.string.alarm_unheard_why, at)

    private fun showResult(context: Context, @StringRes title: Int, @StringRes why: Int, at: Long) {
        createChannels(context)
        val texts = localized(context)
        val text = texts.getString(why, time(texts, at))
        manager(context).notify(
            RESULT_ID,
            builder(texts, CHANNEL, texts.getString(title), text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
        )
    }

    private fun builder(texts: Context, channel: String, title: String, text: String?) = NotificationCompat.Builder(texts, channel)
        .setContentTitle(title)
        .setContentText(text)
        .setSmallIcon(R.drawable.ic_media_radio)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setShowWhen(false)
        .setContentIntent(
            PendingIntent.getActivity(
                texts, 0, Intent(texts, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )

    private fun turnOff(texts: Context, at: Long) =
        NotificationCompat.Action(0, texts.getString(R.string.alarm_turn_off), button(texts, AlarmReceiver.ACTION_SKIP, at))

    /** @param at which ring is meant. By the time of the touch it may be another's turn. */
    private fun button(context: Context, action: String, at: Long = 0) = PendingIntent.getBroadcast(
        context, at.hashCode(), AlarmReceiver.intent(context, action).putExtra(AlarmReceiver.EXTRA_AT, at),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val texts = localized(context)
        fun channel(id: String, @StringRes name: Int, @StringRes about: Int, importance: Int) =
            NotificationChannel(id, texts.getString(name), importance).apply {
                description = texts.getString(about)
                setShowBadge(false)
                setSound(null, null)
            }
        manager(context).createNotificationChannels(
            listOf(
                channel(CHANNEL, R.string.alarm_title, R.string.alarm_channel_description, NotificationManager.IMPORTANCE_HIGH),
                channel(SOON_CHANNEL, R.string.alarm_soon_channel_name, R.string.alarm_soon_channel_description, NotificationManager.IMPORTANCE_LOW),
                channel(
                    PLAIN_CHANNEL, R.string.alarm_plain_channel_name, R.string.alarm_plain_channel_description, NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    setSound(
                        Settings.System.DEFAULT_ALARM_ALERT_URI,
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                    )
                }
            )
        )
    }

    /** The user has switched off a channel that rings. */
    fun areOff(context: Context): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && listOf(CHANNEL, PLAIN_CHANNEL).any {
        manager(context).getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE
    }

    private fun time(texts: Context, at: Long): String = DateFormat.getTimeFormat(texts).format(Date(at))

    /** In the language that was chosen in the app. Before the first unlock that is not known. */
    private fun localized(context: Context): Context =
        if (UserManagerCompat.isUserUnlocked(context)) LocaleHelper.applyLanguage(context.applicationContext) else context.applicationContext

    fun manager(context: Context): NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
}
