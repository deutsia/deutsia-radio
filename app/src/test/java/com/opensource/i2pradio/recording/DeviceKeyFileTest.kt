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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The shared key of the phone is lost: what needs it can neither be read nor made anew. */
class DeviceKeyFileTest {

    private val files = mutableMapOf<String, MutableMap<String, String?>>()
    private var isFull = false
    private val context = mockk<Context> {
        every { getSharedPreferences(any(), any()) } answers { prefs(firstArg()) }
        every { deleteSharedPreferences(any()) } answers { files.remove(firstArg<String>()); true }
    }

    @get:Rule
    val folder = TemporaryFolder()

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

    /** The list decides whether a new key may be made, which would shut all others. */
    @Test
    fun everyFileIsInTheList() {
        val sources = java.io.File("src/main/java").walkTopDown().filter { it.extension == "kt" }.map { it.readText() }.toList()
        val list = sources.single { "object OldSettings" in it }.substringAfter("private val FILES = listOf(").substringBefore(")")
        val users = sources.filter { Regex("""DeviceKeyFile\(\w""").containsMatchIn(it.replace("class DeviceKeyFile(", "")) }
        assertTrue(users.size >= 4)
        for (text in users) for (file in Regex("""const val FILE = "(\w+)"""").findAll(text)) if (file.groupValues[1] != "alarms") assertTrue(file.value, "\"${file.groupValues[1]}\"" in list)
    }

    @Before
    fun setUp() {
        every { context.dataDir } returns folder.root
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

    /** The app has died while one took the place of another. */
    @Test
    fun whatNobodyReadsAnyMoreGoes() {
        val orphan = "schedules_0123abcd"
        fun onDisk(vararg names: String) = names.forEach { java.io.File(folder.root, "shared_prefs/$it.xml").apply { parentFile!!.mkdirs() }.writeText("") }
        val others = listOf("schedules_log", "schedules_log_0123abcd", "schedules_0123abcdef", "other")
        for (name in others + orphan) files[name] = mutableMapOf("a" to "secret")
        onDisk("schedules", orphan, *others.toTypedArray())
        // Nothing is stored now, so there is nothing else to delete
        every { OldSettings.exists(any(), any()) } answers { false }
        file().delete()
        assertFalse(orphan in files)
        assertTrue(files.keys.containsAll(others + "schedules"))

        assertTrue(file().write("new"))
        val own = files["DeutsiaRadioPrefs"]!!["schedules_file"]!!
        files["schedules"] = mutableMapOf("a" to "old")
        files[orphan] = mutableMapOf("a" to "secret")
        DeviceKeyFile.sweep(context, "schedules")
        assertFalse(orphan in files)
        assertTrue("the new one is not on the disk", "schedules" in files)
        onDisk(own)
        DeviceKeyFile.sweep(context, "schedules")
        assertFalse("schedules" in files)
        assertEquals("new", file().read())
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
