package com.opensource.i2pradio.data

import android.util.Log
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * The last answers of the directories, for when they do not answer. Only lists, never the words of
 * a search. [allowed] is false while the library is encrypted: then nothing of what was looked at stays.
 */
class DirectoryCache(private val folder: File, private val allowed: () -> Boolean, private val now: () -> Long = System::currentTimeMillis) {
    class Kept(val body: String, val at: Long)

    fun put(key: String, body: String) {
        if (!allowed()) return clear()
        try {
            folder.mkdirs()
            val new = File(folder, "new")
            new.writeText(body)
            file(key).let { it.delete(); new.renameTo(it); it.setLastModified(now()) }
            folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(FILES).forEach { it.delete() }
        } catch (e: IOException) {
            Log.w("DirectoryCache", "Not kept: ${e.javaClass.simpleName}")
        }
    }

    fun get(key: String): Kept? {
        if (!allowed()) {
            clear()
            return null
        }
        return try {
            file(key).takeIf { it.exists() }?.let { Kept(it.readText(), it.lastModified()) }
        } catch (_: IOException) {
            null
        }
    }

    fun clear() {
        folder.deleteRecursively()
    }

    private fun file(key: String) =
        File(folder, MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(16).joinToString("") { "%02x".format(it) })

    private companion object {
        const val FILES = 12
    }
}
