package com.opensource.i2pradio.utils

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How long the user waits for the encryption, with 200 stations. The times are in the log, tag
 * "UnlockTiming". Without arguments it only checks once that every step works. To measure, in a
 * cleared test app, each in a process of its own:
 * - `-e stage prepare` encrypts the library
 * - `-e stage first` logs in once, as after a start of the app
 * - `-e stage repeat -e runs 10` measures all the steps and leaves nothing behind
 */
class UnlockTimingTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val arguments: Bundle = InstrumentationRegistry.getArguments()
    private val runs = arguments.getString("runs")?.toInt() ?: 1
    private val warmUps = if (runs > 1) 2 else 0

    @Test
    fun measure() = when (arguments.getString("stage")) {
        "prepare" -> prepare()
        "first" -> login("first login").also { lock() }
        "repeat" -> repeatAll()
        else -> {
            prepare()
            repeatAll()
        }
    }

    private fun prepare() {
        // Otherwise the settings of another test would be lost.
        assertFalse(BiometricAuthManager.hasPassword(context))
        assertFalse(DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context))
        DatabaseEncryptionManager.initializeSQLCipher(context)
        runBlocking {
            val library = RadioRepository(context)
            repeat(STATIONS - library.getAllStationsSync().size) {
                library.insertStation(RadioStation(name = "Station $it", streamUrl = "http://127.0.0.1:9/$it", genre = GENRE))
            }
        }
        assertTrue(BiometricAuthManager.setPassword(context, PASSWORD))
        convert(null, PASSWORD)
        lock()
    }

    private fun repeatAll() {
        try {
            measure("login") { login() }
            measure("wrong password", prepare = {}) { assertFalse(BiometricAuthManager.verifyPassword(context, "wrong")) }
            parts()

            var current = PASSWORD
            measure("password change") {
                val next = if (current == PASSWORD) OTHER else PASSWORD
                assertTrue(BiometricAuthManager.verifyPassword(context, current))
                convert(current, next, PasswordHashUtil.hashPassword(next))
                current = next
            }
            var isEncrypted = true
            fun switchTo(encrypted: Boolean) {
                if (isEncrypted == encrypted) return
                assertTrue(BiometricAuthManager.verifyPassword(context, current))
                convert(current.takeUnless { encrypted }, current.takeIf { encrypted })
                isEncrypted = encrypted
            }
            measure("encryption off", prepare = { switchTo(true) }) { switchTo(false) }
            measure("encryption on", prepare = { switchTo(false) }) { switchTo(true) }
        } finally {
            clean()
        }
    }

    /** What the user waits for: the check of the password, the key, the open library and its stations. */
    private fun login(name: String? = null) {
        val start = System.nanoTime()
        assertTrue(BiometricAuthManager.verifyPassword(context, PASSWORD))
        RadioDatabase.setSessionPassword(PASSWORD.toCharArray())
        val stations = runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }
        if (name != null) log(name, listOf(System.nanoTime() - start))
        assertTrue("Only ${stations.size} stations", stations.size >= STATIONS)
    }

    private fun parts() {
        val salt = PasswordHashUtil.generateSalt()
        measure("part A, PBKDF2 of the app") { PasswordHashUtil.deriveKey(PASSWORD, salt) }
        val key = DatabaseEncryptionManager.getDatabasePassphrase(context, PASSWORD)!!
        measure("part B, SQLCipher opens the file") {
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(RadioDatabase.NAME).path, key, null, null).run {
                rawQuery("SELECT count(*) FROM radio_stations", null).use { it.moveToFirst() }
                close()
            }
        }
    }

    private fun measure(name: String, prepare: () -> Unit = ::lock, block: () -> Unit) {
        log(name, List(warmUps + runs) {
            prepare()
            val start = System.nanoTime()
            block()
            System.nanoTime() - start
        }.drop(warmUps))
        lock()
    }

    private fun log(name: String, nanos: List<Long>) {
        val times = nanos.map { it / 1_000_000 }.sorted()
        val median = (times[(times.size - 1) / 2] + times[times.size / 2]) / 2
        Log.i("UnlockTiming", "$name: median $median ms, slowest ${times.last()} ms, runs ${times.size}")
    }

    /** Up to the restart of the app. */
    private fun convert(from: String?, to: String?, hash: String? = null) {
        var isDone = false
        DatabaseEncryptionManager.convertDatabase(context, RadioDatabase.NAME, from, to, hash) { isDone = true }
        assertTrue(isDone)
    }

    private fun lock() {
        RadioDatabase.clearSessionPassword()
        RadioDatabase.closeDatabase()
    }

    private fun clean() {
        lock()
        if (DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context)) {
            convert(listOf(PASSWORD, OTHER).single { BiometricAuthManager.verifyPassword(context, it) }, null)
        }
        BiometricAuthManager.clearPassword(context)
        // The process ends at once, before that is on the disk.
        context.getSharedPreferences("encrypted_auth", Context.MODE_PRIVATE).edit().commit()
        runBlocking {
            RadioRepository(context).run { getAllStationsSync().filter { it.genre == GENRE }.forEach { deleteStation(it) } }
        }
        assertEquals(false, BiometricAuthManager.hasPassword(context))
    }

    private companion object {
        const val STATIONS = 200
        const val PASSWORD = "nur ein Test"
        const val OTHER = "noch ein Test"
        const val GENRE = "Timing test"
    }
}
