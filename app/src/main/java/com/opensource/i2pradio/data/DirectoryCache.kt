package com.opensource.i2pradio.data

import android.content.Context
import android.util.Log
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryLock
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * The last answers of the directories, for when they do not answer. Only lists, never the words of
 * a search. [allowed] is false while the library is encrypted, or if the user wants nothing to be
 * remembered: then nothing of what was looked at stays.
 */
class DirectoryCache(private val folder: File, private val allowed: () -> Boolean, private val now: () -> Long = System::currentTimeMillis) {
    class Kept(val body: String, val at: Long)

    fun put(key: String, body: String): Unit = synchronized(lock) {
        if (!allowed()) return clear()
        try {
            folder.mkdirs()
            val new = File(folder, "new")
            new.writeText(body)
            new.setLastModified(now())
            // Takes the place of the old one at once, or not at all.
            if (!new.renameTo(file(key))) throw IOException()
            folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(FILES).forEach { it.delete() }
        } catch (e: IOException) {
            Log.w("DirectoryCache", "Not kept: ${e.javaClass.simpleName}")
        }
        Unit
    }

    fun get(key: String): Kept? = synchronized(lock) {
        if (!allowed()) {
            clear()
            return null
        }
        try {
            file(key).takeIf { it.exists() }?.let { Kept(it.readText(), it.lastModified()) }
        } catch (_: IOException) {
            null
        }
    }

    fun clear() {
        synchronized(lock) { folder.deleteRecursively() }
    }

    private fun file(key: String) =
        File(folder, MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(16).joinToString("") { "%02x".format(it) })

    companion object {
        private const val FILES = 12

        /** Two lists come at the same time, and the library is encrypted from another screen. */
        private val lock = Any()

        fun of(context: Context) =
            DirectoryCache(File(context.cacheDir, "directories"), { !LibraryLock.isEncrypted(context) && PreferencesHelper.keepsHistory(context) })
    }
}
