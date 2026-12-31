package com.opensource.i2pradio.data

import android.content.Context
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.SealedFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import java.io.File
import java.io.IOException

/**
 * The library, for whoever holds on to it. An encrypted one is closed whenever the app is left, and
 * opened anew after the login. What is written to the closed one is lost, without any error.
 */
internal class OpenLibrary(context: Context) {
    private val app = context.applicationContext

    // Opened now: work that is under way when the app is left ends with the library it began with.
    @Volatile
    private var last: RadioDao? = try {
        open()
    } catch (_: IllegalStateException) {
        null
    }

    /** @throws IllegalStateException if it is locked and never was open for this holder */
    val dao: RadioDao
        get() = try {
            open().also { last = it }
        } catch (e: IllegalStateException) {
            last ?: throw e
        }

    private fun open() = RadioDatabase.getDatabase(app).radioDao()
}

/**
 * For what the user was told is done. If the app is left before [write] has ended, that is done once more after the next login,
 * so it must do no harm twice. If the app is ended before that login, the user is told, see [LostChange].
 * @param isOfUser false for what the app notes by itself
 * @return null if there is another library by then
 */
internal suspend fun <T : Any> writeForSure(context: Context, isOfUser: Boolean = true, write: suspend () -> T?): T? {
    val number = LibraryLock.newLibraries
    while (true) {
        if (RadioDatabase.isLocked(context)) {
            if (isOfUser) LostChange.whileWaiting(context) { awaitOpen(context) } else awaitOpen(context)
        }
        if (LibraryLock.newLibraries != number) return null
        var library: RadioDatabase? = null
        try {
            library = RadioDatabase.getDatabase(context)
            val written = write()
            // Closed meanwhile: it may be lost without any error
            if (RadioDatabase.isOpen(library)) return written
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (library != null && RadioDatabase.isOpen(library)) throw e
        }
    }
}

/** The changes also tell when it is open again. */
internal suspend fun awaitOpen(context: Context) {
    RadioDatabase.changes.onSubscription { emit(Unit) }.first { !RadioDatabase.isLocked(context) }
}

/**
 * Whether the app was ended while a change waited for the login, or for a picture that was still copied. Then it is lost, and only the user can make it again.
 * The file can be read without the library, so it is empty and there is only one for all changes.
 */
internal object LostChange {
    private var waiting = 0
    /** Of a process before this one. Null until somebody has looked. */
    private var isLost: Boolean? = null

    private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, "change_waits")

    @Synchronized
    fun isLost(context: Context): Boolean = isLost ?: file(context).exists().also { isLost = it }

    @Synchronized
    fun told(context: Context) {
        isLost = false
        if (waiting == 0) file(context).delete()
    }

    suspend fun whileWaiting(context: Context, wait: suspend () -> Unit) {
        synchronized(this) {
            isLost(context)
            waiting++
            try {
                file(context).createNewFile()
                SealedFile.hideDate(file(context))
            } catch (e: IOException) {
                // The storage is full. The change can still be written after the login.
            }
        }
        try {
            wait()
        } finally {
            synchronized(this) { if (--waiting == 0 && isLost != true) file(context).delete() }
        }
    }
}
