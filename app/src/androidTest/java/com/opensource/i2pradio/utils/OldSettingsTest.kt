package com.opensource.i2pradio.utils

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyStore

/** With a key of its own, because without the real one the settings of the installed app are lost. */
class OldSettingsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Before
    @After
    fun clean() {
        listOf(FILE, OTHER).forEach(context::deleteSharedPreferences)
        keys.deleteEntry(ALIAS)
    }

    private fun onDisk(name: String) = File(context.dataDir, "shared_prefs/$name.xml")
    private fun open(name: String) = OldSettings.open(context, name, ALIAS)
    private fun openOrCreate(name: String, vararg others: String) = OldSettings.openOrCreate(context, name, ALIAS, others.toList())
    private fun isRefused(block: () -> Unit) = assertThrows(OldSettings.UnreadableException::class.java) { block() }

    @Test
    fun lookingForAFileMakesNeitherItNorAKey() {
        assertNull(open(FILE))
        assertFalse(onDisk(FILE).exists())
        assertFalse(keys.containsAlias(ALIAS))
    }

    @Test
    fun keepsWhatIsWritten() {
        openOrCreate(FILE).edit().putString("salt", SECRET).commit()
        assertFalse(onDisk(FILE).readText().contains(SECRET))
        assertEquals(SECRET, open(FILE)!!.getString("salt", null))
        assertEquals(SECRET, openOrCreate(FILE).getString("salt", null))
    }

    /** The Keystore says that there is no key. A new one would replace it, if it is only out of reach. */
    @Test
    fun aMissingKeyIsNeverReplaced() {
        openOrCreate(FILE).edit().putString("salt", "abc").commit()
        val before = onDisk(FILE).readText()
        keys.deleteEntry(ALIAS)

        isRefused { open(FILE) }
        isRefused { openOrCreate(FILE) }
        isRefused { openOrCreate(OTHER, FILE) }

        assertFalse("A new key was made", keys.containsAlias(ALIAS))
        assertEquals(before, onDisk(FILE).readText())
        assertNull(open(OTHER))
    }

    /** For passwords that are typed again after the shared key was lost. */
    @Test
    fun aFileWithAKeyOfItsOwnNeedsNoOther() {
        openOrCreate(FILE).edit().putString("salt", "abc").commit()
        val before = onDisk(FILE).readText()
        keys.deleteEntry(ALIAS)
        try {
            OldSettings.openOrCreate(context, OTHER, OTHER, others = emptyList()).edit().putString("password", SECRET).commit()
            assertEquals(SECRET, OldSettings.open(context, OTHER, OTHER)!!.getString("password", null))
            assertFalse(onDisk(OTHER).readText().contains(SECRET))
            assertFalse("The lost key was replaced", keys.containsAlias(ALIAS))
            assertEquals(before, onDisk(FILE).readText())
        } finally {
            keys.deleteEntry(OTHER)
        }
    }

    @Test
    fun anotherFileUsesTheSameKey() {
        openOrCreate(FILE).edit().putString("salt", "abc").commit()
        openOrCreate(OTHER, FILE).edit().putString("hash", "def").commit()
        assertEquals("abc", open(FILE)!!.getString("salt", null))
        assertEquals("def", open(OTHER)!!.getString("hash", null))
    }

    /** They would get new keysets, and what is in the file could never be read again. */
    @Test
    fun aFileWithoutItsKeysetsIsNotOpened() {
        openOrCreate(FILE).edit().putString("salt", "abc").commit()
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val keyset = raw.all.keys.first { it.endsWith("value_keyset__") }
        raw.edit().remove(keyset).commit()
        isRefused { open(FILE) }
        isRefused { openOrCreate(FILE) }
        assertFalse(raw.contains(keyset))
    }

    /** The app ended while the file was made. Nothing can be lost, and it must not stay shut for ever. */
    @Test
    fun aFileWithOnlyOneKeysetIsMadeAnew() {
        for (left in listOf("key_keyset__", "value_keyset__")) {
            clean()
            openOrCreate(FILE).edit().putString("salt", "abc").commit()
            val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            raw.edit().apply { raw.all.keys.filterNot { it.endsWith(left) }.forEach(::remove) }.commit()
            assertEquals(1, raw.all.size)

            assertNull(open(FILE))
            openOrCreate(FILE).edit().putString("salt", "def").commit()
            assertEquals("def", open(FILE)!!.getString("salt", null))
        }
    }

    /** With full storage neither keyset can be written. */
    @Test
    fun aFileThatCannotBeMadeLeavesNothingBehind() {
        withoutRoomForSettings(context) { isRefused { openOrCreate(FILE) } }
        assertTrue(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).all.isEmpty())
        assertNull(open(FILE))
        openOrCreate(FILE).edit().putString("salt", SECRET).commit()
        assertEquals(SECRET, open(FILE)!!.getString("salt", null))
    }

    @Test
    fun aFileThatAndroidCannotReadIsNotTakenForAnEmptyOne() {
        onDisk(FILE).writeText("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n<string name=\"a\">b</str")
        isRefused { open(FILE) }
        isRefused { openOrCreate(FILE) }
        assertTrue(onDisk(FILE).readText().endsWith("</str"))
    }

    @Test
    fun anEmptyFileIsNone() {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt("a", 1).commit()
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().commit()
        assertTrue(onDisk(FILE).exists())
        assertNull(open(FILE))
        assertNotNull(openOrCreate(FILE))
    }

    private companion object {
        /** Not three letters: those can turn up in what encrypted text looks like. */
        const val SECRET = "a salt that nobody may see"
        const val ALIAS = "old_settings_test"
        const val FILE = "old_settings_test"
        const val OTHER = "old_settings_test_other"
    }
}
