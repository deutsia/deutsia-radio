package com.opensource.i2pradio.utils

import android.content.Context
import org.junit.Assert.assertTrue
import java.io.File

/** Runs [block] while no settings file can be written, as with full storage. They still change in memory. */
fun <T> withoutRoomForSettings(context: Context, block: () -> T): T {
    val folder = File(context.dataDir, "shared_prefs")
    assertTrue(folder.setWritable(false))
    return try {
        block()
    } finally {
        assertTrue(folder.setWritable(true))
    }
}

/** What an object keeps in memory, as at a new start of the app. */
fun forget(owner: Any, vararg fields: Pair<String, Any?>) = fields.forEach { (name, value) ->
    owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(null, value)
}

/** Runs [block] as if no password of a proxy had ever been stored. Afterwards they are as before. */
fun withoutStoredPasswords(context: Context, block: () -> Unit) {
    fun file() = context.getSharedPreferences(OldSettings.PROXY, Context.MODE_PRIVATE)
    fun restart() = forget(PasswordEncryptionUtil, "cachedPrefs" to null, "customProxyPassword" to null)
    val entries = file().all
    try {
        context.deleteSharedPreferences(OldSettings.PROXY)
        restart()
        block()
    } finally {
        file().edit().clear().apply { entries.forEach { (key, value) -> putString(key, value as String) } }.commit()
        restart()
    }
}
