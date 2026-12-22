package com.opensource.i2pradio.data

import android.content.Context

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
