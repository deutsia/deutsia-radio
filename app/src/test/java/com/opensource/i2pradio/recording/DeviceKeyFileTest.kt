package com.opensource.i2pradio.recording

import android.content.Context
import android.content.SharedPreferences
import com.opensource.i2pradio.utils.OldSettings
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The shared key of the phone is lost: what needs it can neither be read nor made anew. */
class DeviceKeyFileTest {

    private val files = mutableMapOf<String, MutableMap<String, String?>>()
    private var isFull = false
    private val context = mockk<Context> {
        every { getSharedPreferences(any(), any()) } answers { prefs(firstArg()) }
        every { deleteSharedPreferences(any()) } answers { files.remove(firstArg<String>()); true }
    }

    private fun prefs(name: String): SharedPreferences = mockk {
        every { getString(any(), any()) } answers { files[name]?.get(firstArg()) ?: secondArg() }
        every { edit() } answers {
            val changes = mutableMapOf<String, String?>()
            mockk<SharedPreferences.Editor> {
                every { putString(any(), any()) } answers { changes[firstArg()] = secondArg(); this@mockk }
                every { commit() } answers {
                    files.getOrPut(name) { mutableMapOf() } += changes
                    !isFull
                }
            }
        }
    }

    @Before
    fun setUp() {
        files["schedules"] = mutableMapOf("a" to "old")
        mockkObject(OldSettings)
        val lost = OldSettings.UnreadableException("lost")
        every { OldSettings.canReplace(any(), any()) } returns false
        every { OldSettings.open(any(), any(), any()) } answers {
            if (secondArg<String>() == "schedules") throw lost
            prefs(secondArg()).takeIf { secondArg<String>() in files }
        }
        every { OldSettings.openOrCreate(any(), any(), any(), any()) } answers {
            // Only a key of its own can be made.
            if (secondArg<String>() == "schedules" || arg<List<String>>(3).isNotEmpty() || thirdArg<String>() != secondArg<String>()) throw lost
            prefs(secondArg())
        }
    }

    @After
    fun tearDown() = unmockkAll()

    private fun file() = DeviceKeyFile(context, "schedules", "a")

    @Test
    fun aFileWithAKeyOfItsOwnTakesOver() {
        assertThrows(OldSettings.UnreadableException::class.java) { file().read() }
        assertTrue(file().write("new"))
        assertEquals("new", file().read())
        assertFalse("It would block the others", "schedules" in files)
        assertTrue(file().write("newer"))
        assertEquals("newer", file().read())
        assertEquals("Only the settings and the new file", 2, files.size)
    }

    @Test
    fun withoutRoomTheOldFileStays() {
        isFull = true
        assertFalse(file().write("new"))
        assertEquals("old", files["schedules"]!!["a"])
        assertThrows(OldSettings.UnreadableException::class.java) { file().read() }
        isFull = false
        assertTrue(file().write("new"))
        assertEquals("new", file().read())
    }
}
