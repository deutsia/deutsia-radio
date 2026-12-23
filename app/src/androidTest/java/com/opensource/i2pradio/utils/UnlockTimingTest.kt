package com.opensource.i2pradio.utils

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
        assertFalse(LibraryLock.hasPassword(context))
        runBlocking {
            val library = RadioRepository(context)
            repeat(STATIONS - library.getAllStationsSync().size) {
                library.insertStation(RadioStation(name = "Station $it", streamUrl = "http://127.0.0.1:9/$it", genre = GENRE))
            }
        }
        LibraryLock.setPassword(context, PASSWORD.toCharArray())
        switchTo(true)
        lock()
    }

    private var current = PASSWORD

    private fun repeatAll() {
        try {
            measure("login") { login() }
            measure("wrong password") {
                assertThrows(RefusedException::class.java) { LibraryLock.unlock(context, "wrong".toCharArray()) }
            }
            parts()
            measure("password change") {
                val next = if (current == PASSWORD) OTHER else PASSWORD
                LibraryLock.changePassword(context, current.toCharArray(), next.toCharArray()) {}
                current = next
            }
            measure("encryption off", prepare = { switchTo(true) }) { switchTo(false) }
            measure("encryption on", prepare = { switchTo(false) }) { switchTo(true) }
            switchTo(false)
            measure("password change, not encrypted") {
                val next = if (current == PASSWORD) OTHER else PASSWORD
                LibraryLock.changePassword(context, current.toCharArray(), next.toCharArray()) {}
                current = next
            }
        } finally {
            clean()
        }
        upgrade()
    }

    /** Up to the restart of the app. */
    private fun switchTo(encrypted: Boolean) {
        if (LibraryLock.isEncrypted(context) != encrypted) LibraryLock.setEncrypted(context, current.toCharArray(), encrypted) {}
        assertEquals(encrypted, LibraryLock.isEncrypted(context))
    }

    /** What the user waits for: the key, the open library and its stations. */
    private fun login(name: String? = null) {
        val start = System.nanoTime()
        val unlocked = LibraryLock.unlock(context, current.toCharArray())
        assertTrue(LibraryLock.publish(context, unlocked))
        val stations = runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }
        if (name != null) log(name, listOf(System.nanoTime() - start))
        assertTrue("Only ${stations.size} stations", stations.size >= STATIONS)
    }

    private fun parts() {
        val salt = ByteArray(16)
        measure("part K, Argon2id") { Argon2.stretch(PASSWORD.toByteArray(), salt, PasswordSlots.STRONG) }
        val slots = PasswordSlots.of(context)
        val opened = slots.create(PASSWORD.toCharArray(), newSecret())
        measure("part Keystore, opening the slot") { slots.unwrap(opened.slot!!, opened.stretched) }
    }

    /** The first login after the update from 1.8.1. */
    private fun upgrade() {
        val own = OwnLibrary(context)
        val names = List(STATIONS) { "Station $it" }
        own.begin()
        try {
            own.makeOld(10, names)
            own.oldSettings(true, PASSWORD)
            own.encryptOld(PASSWORD)
            val before = own.Moment("before")
            measure("first login after the update", prepare = { before.comeBack() }) { login() }
        } finally {
            own.end()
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

    private fun lock() {
        runBlocking { LibraryLock.tidying?.join() }
        LibraryLock.lock(context)
        RadioDatabase.closeDatabase()
    }

    private fun clean() {
        lock()
        runBlocking {
            if (LibraryLock.isEncrypted(context)) switchTo(false)
            RadioRepository(context).run { getAllStationsSync().filter { it.genre == GENRE }.forEach { deleteStation(it) } }
        }
        RadioDatabase.closeDatabase()
        // The app offers no way back to no password
        LibraryLock.forgetEverything()
        java.io.File(context.noBackupFilesDir, "lock").deleteRecursively()
        context.getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE).edit().remove("lock_file_made").remove("old_lock_counts").commit()
        LibraryLock.start(context)
        assertFalse(LibraryLock.hasPassword(context))
    }

    private companion object {
        const val STATIONS = 200
        const val PASSWORD = "nur ein Test"
        const val OTHER = "noch ein Test"
        const val GENRE = "Timing test"
    }
}
