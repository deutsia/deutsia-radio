package com.opensource.i2pradio.recording

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Whether [ScheduleStore] may be behind the library. Set before a change that matters is
 * written there, and taken back when the store has it. In between the app can end, an
 * encrypted library can be closed, or the storage can be full. The store may then still say
 * that a station which was moved to Tor is reached directly.
 *
 * On the disk it is the other way round: [file] exists while the store is current. Removing
 * a file also works when the storage is full.
 *
 * The copies for the alarms have a mark of their own, so that a problem with one is none for the other.
 */
internal class ScheduleCopyMark(private val file: File) {

    private val lock = ReentrantLock()
    private val isCurrentAgain = lock.newCondition()
    private var isCurrent = file.exists()
    /** Counts the beginning and the end of each change. */
    private var steps = 0L
    private var underWay = 0

    val isSet: Boolean get() = lock.withLock { !isCurrent }

    fun set() = lock.withLock {
        isCurrent = false
        if (!file.delete() && file.exists()) Log.e("ScheduleCopyMark", "Can't be set")
    }

    /** Run [write], which changes the library. The store must be brought in step afterwards. */
    suspend fun <T> during(write: suspend () -> T): T {
        lock.withLock {
            set()
            steps++
            underWay++
        }
        try {
            return write()
        } finally {
            lock.withLock {
                steps++
                underWay--
            }
        }
    }

    /** Call it before the library is read. */
    fun beforeReading(): Long? = lock.withLock { steps.takeIf { underWay == 0 } }

    /**
     * The store has what was read after [step].
     * It stays set if something was changed since, which is read next.
     */
    fun clear(step: Long?) = lock.withLock {
        if (step != steps || isCurrent) return
        isCurrent = try {
            file.createNewFile()
            true
        } catch (e: IOException) {
            Log.e("ScheduleCopyMark", "Can't be taken back")
            false
        }
        if (isCurrent) isCurrentAgain.signalAll()
    }

    /**
     * Whether the store is in step with the library. Blocks for [millis] at most, because a
     * change usually gets there at once.
     */
    fun awaitCurrent(millis: Long): Boolean = lock.withLock {
        var nanos = TimeUnit.MILLISECONDS.toNanos(millis)
        while (!isCurrent && nanos > 0) nanos = isCurrentAgain.awaitNanos(nanos)
        isCurrent
    }

    companion object {
        @Volatile
        private var instance: ScheduleCopyMark? = null

        fun get(context: Context): ScheduleCopyMark = instance ?: synchronized(this) {
            instance ?: ScheduleCopyMark(File(context.applicationContext.noBackupFilesDir, "scheduled_recordings_current"))
                .also { instance = it }
        }

        @Volatile
        private var ofAlarms: ScheduleCopyMark? = null

        /** The same for [com.opensource.i2pradio.alarm.AlarmStations]. */
        fun ofAlarms(context: Context): ScheduleCopyMark = ofAlarms ?: synchronized(this) {
            ofAlarms ?: ScheduleCopyMark(File(context.applicationContext.noBackupFilesDir, "alarm_stations_current"))
                .also { ofAlarms = it }
        }
    }
}
