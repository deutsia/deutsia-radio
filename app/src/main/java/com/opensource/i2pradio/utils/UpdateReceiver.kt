package com.opensource.i2pradio.utils

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import androidx.core.app.NotificationCompat
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.LocaleHelper
import java.io.File
import java.io.IOException

/**
 * Versions up to 1.9.1 left settings and pictures beside an encrypted library. Only a login can move them in, so the user is asked
 * for one. In a process of its own, which changes nothing: [LibraryLock] belongs to the other one.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && isUnfinished(context)) tell(context)
    }

    internal companion object {
        private const val PROCESS = ":update"
        private const val CHANNEL = "UpdateChannel"
        private const val ID = 5201

        fun isOwnProcess(context: Context): Boolean {
            val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName()
            else try { File("/proc/${Process.myPid()}/cmdline").readText().substringBefore('\u0000') } catch (_: IOException) { "" }
            return name == context.packageName + PROCESS
        }

        /** The first login makes the folder for recordings. */
        fun isUnfinished(context: Context): Boolean = try {
            LibraryFile.kindOf(context.getDatabasePath(RadioDatabase.NAME)) == LibraryFile.Kind.ENCRYPTED && !RecordingKeys.hasFolder(context)
        } catch (_: IOException) {
            false
        }

        fun tell(context: Context) {
            val texts = LocaleHelper.applyLanguage(context)
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, texts.getString(R.string.update_channel), NotificationManager.IMPORTANCE_DEFAULT))
            }
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager.notify(
                ID, NotificationCompat.Builder(texts, CHANNEL)
                    .setContentTitle(texts.getString(R.string.update_title))
                    .setContentText(texts.getString(R.string.update_text))
                    .setSmallIcon(R.drawable.ic_media_radio)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
            )
        }

        /** After a login. */
        fun forget(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
    }
}
