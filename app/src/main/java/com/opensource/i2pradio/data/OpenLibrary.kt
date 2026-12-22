package com.opensource.i2pradio.data

import android.content.Context

/**
 * The library, for whoever holds on to it. An encrypted one is closed whenever the app is left, and
 * opened anew after the login. What is written to the closed one is lost, without any error.
 */
internal class OpenLibrary(context: Context) {
    private val app = context.applicationContext

    @Volatile
    private var last: RadioDao? = null

    /** @throws IllegalStateException if it is locked and never was open for this holder */
    val dao: RadioDao
        get() = try {
            RadioDatabase.getDatabase(app).radioDao().also { last = it }
        } catch (e: IllegalStateException) {
            // Work that was under way when the app was left ends with the library it began with.
            last ?: throw e
        }
}
