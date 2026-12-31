package com.opensource.i2pradio.recording

import android.Manifest
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/** What Android must allow for scheduled recordings and, but for [STORAGE], for alarms. */
enum class ScheduleNeed(
    /** To be asked for with a permission request, if Android has one for it. */
    val permission: String?,
    /** Whether nothing can be recorded, or not on time, without it. */
    val isRequired: Boolean
) {
    /** Android 12 and later. There is only a screen of the phone, see [ScheduleAccess.settings]. */
    EXACT_ALARMS(null, true),
    /** Android 7 to 9, unless the user chose a folder. */
    STORAGE(Manifest.permission.WRITE_EXTERNAL_STORAGE, true),
    /** The user, or the phone by itself, keeps the app from running in the background. */
    BACKGROUND(null, true),
    /** Asked for on Android 13 and later. Without it nobody hears of a missed recording. */
    NOTIFICATIONS("android.permission.POST_NOTIFICATIONS", false),
    /** Android 14 and later, only for alarms: the ring screen opens by itself. */
    FULL_SCREEN(null, false)
}

object ScheduleAccess {

    /** What of [needs] is not allowed now. Ask again when the screen resumes. */
    fun missing(context: Context, needs: List<ScheduleNeed> = ScheduleNeed.values().toList() - ScheduleNeed.FULL_SCREEN): List<ScheduleNeed> =
        needs.filter { isMissing(context, it) }

    private fun isMissing(context: Context, need: ScheduleNeed) = when (need) {
        ScheduleNeed.EXACT_ALARMS -> !mayUseExactAlarms(context)
        ScheduleNeed.STORAGE -> RecordingStorage.lacksPermission(context)
        ScheduleNeed.BACKGROUND -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isBackgroundRestricted
        ScheduleNeed.NOTIFICATIONS -> !NotificationManagerCompat.from(context).areNotificationsEnabled()
        ScheduleNeed.FULL_SCREEN -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            !(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).canUseFullScreenIntent()
    }

    /** Always true before Android 12. */
    fun mayUseExactAlarms(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()

    /**
     * The screen of the phone where the user can allow [need]. Also the way out if a
     * permission request was refused for good. Start it from an activity.
     */
    fun settings(context: Context, need: ScheduleNeed): Intent {
        val app = Uri.fromParts("package", context.packageName, null)
        return when {
            need == ScheduleNeed.EXACT_ALARMS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, app)
            need == ScheduleNeed.NOTIFICATIONS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            need == ScheduleNeed.FULL_SCREEN && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, app)
            else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)
        }
    }
}
