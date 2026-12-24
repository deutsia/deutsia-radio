package com.opensource.i2pradio.utils

import com.opensource.i2pradio.utils.KeyFileStore.Found
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KeyFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store by lazy { KeyFileStore(File(folder.root, "lock")) }
    private val file by lazy { File(store.folder, "keys.json") }
    private val backup by lazy { File(store.folder, "keys.bak.json") }

    private fun bytes(size: Int, seed: Int) = ByteArray(size) { (it * 7 + seed).toByte() }
    private fun slot(memory: Int = 65536) = PasswordSlot(Cost(memory, 3, 1), bytes(16, 1), "deutsia_lock_ab", bytes(16, 2), bytes(12, 3), bytes(48, 4))
    private val full = KeyFile(
        7, LockState(true, bytes(16, 5), slot(), LeftoverKey("radio_database.rekeyed", bytes(12, 6), bytes(48, 7))),
        LockState(false, null, slot()), OldLock.FENCED, bytes(32, 8)
    )

    private fun JSONObject.edit(change: JSONObject.() -> Unit) = apply(change).toString().toByteArray()
    private fun edited(change: JSONObject.() -> Unit) = JSONObject(String(full.toBytes())).edit(change)

    @Test
    fun nothingIsLostOnTheWayToTheDiskAndBack() {
        val read = KeyFile.parse(full.toBytes())
        assertArrayEquals(full.toBytes(), read.toBytes())
        assertEquals(7, read.sequence)
        assertTrue(read.now.isEncrypted)
        assertFalse(read.next!!.isEncrypted)
        assertNull(read.next.head)
        assertArrayEquals(full.now.head, read.now.head)
        assertArrayEquals(full.now.password!!.key, read.now.password!!.key)
        assertEquals("radio_database.rekeyed", read.now.leftover!!.file)
        assertEquals(OldLock.FENCED, read.old)
        val plain = KeyFile.parse(KeyFile(1, LockState(false, null, null)).toBytes())
        assertNull(plain.now.password)
        assertNull(plain.oldMark)
        assertEquals(OldLock.NONE, plain.old)
        OldLock.entries.forEach { assertEquals(it, KeyFile.parse(plain.following(old = it).toBytes()).old) }
    }

    @Test
    fun aNewerFileIsNotTakenForADamagedOne() {
        fun isTooNew(bytes: ByteArray) = assertThrows(KeyFile.TooNewException::class.java) { KeyFile.parse(bytes) }
        isTooNew(edited { put("v", 2) })
        isTooNew(edited { getJSONObject("now").getJSONObject("password").put("kdf", "scrypt") })
        for (memory in listOf(0, 8 * 1024 - 1, 256 * 1024 + 1)) isTooNew(edited { getJSONObject("now").getJSONObject("password").put("m", memory) })
        for (memory in listOf(8 * 1024, 256 * 1024)) KeyFile.parse(edited { getJSONObject("now").getJSONObject("password").put("m", memory) })
    }

    @Test
    fun whatMakesNoSenseIsDamaged() {
        fun isDamaged(bytes: ByteArray) = assertThrows(KeyFile.DamagedException::class.java) { KeyFile.parse(bytes) }
        val whole = full.toBytes()
        for (length in listOf(0, 1, whole.size / 2, whole.size - 1)) isDamaged(whole.copyOf(length))
        isDamaged(ByteArray(300))
        isDamaged(edited { getJSONObject("now").remove("password") })
        isDamaged(edited { getJSONObject("now").put("head", "AAAA") })
        isDamaged(edited { getJSONObject("now").put("head", "not Base64!") })
        isDamaged(edited { getJSONObject("now").put("lib", "maybe") })
        isDamaged(edited { put("old", "something") })
    }

    @Test
    fun theFingerIsStoredAndOptional() {
        assertFalse("An older version finds nothing new", String(full.toBytes()).contains("biometric", ignoreCase = true))
        assertNull(KeyFile.parse(full.toBytes()).now.finger)
        val finger = FingerSlot("deutsia_finger_ab", bytes(12, 9), bytes(48, 10))
        val with = full.following(now = full.now.copy(finger = finger, offersFinger = true))
        val read = KeyFile.parse(with.toBytes()).now
        assertArrayEquals(with.toBytes(), KeyFile.parse(with.toBytes()).toBytes())
        assertEquals(finger.alias, read.finger!!.alias)
        assertArrayEquals(finger.iv, read.finger.iv)
        assertArrayEquals(finger.key, read.finger.key)
        assertTrue(read.offersFinger)

        fun isDamaged(change: JSONObject.() -> Unit) = assertThrows(KeyFile.DamagedException::class.java) {
            KeyFile.parse(JSONObject(String(with.toBytes())).edit { getJSONObject("now").getJSONObject("biometric").change() })
        }
        for (field in listOf("alias", "iv", "key")) isDamaged { remove(field) }
        isDamaged { put("iv", "AAAA") }
        isDamaged { put("key", "AAAA") }
    }

    private fun sequence() = (store.read() as Found.Valid).keys.sequence

    @Test
    fun oneOfTheTwoFilesIsEnough() {
        assertEquals(Found.Missing, store.read())
        assertTrue(store.write(full))
        assertArrayEquals(file.readBytes(), backup.readBytes())

        file.delete()
        assertEquals(7, sequence())
        assertArrayEquals("The file comes back", backup.readBytes(), file.readBytes())
        file.writeText("half")
        assertEquals(7, sequence())
        assertArrayEquals(backup.readBytes(), file.readBytes())
        backup.delete()
        assertEquals(7, sequence())
        assertArrayEquals("So does the other one", file.readBytes(), backup.readBytes())
        backup.writeText("something else")
        assertEquals(7, sequence())
        assertArrayEquals(file.readBytes(), backup.readBytes())

        file.writeText("half")
        backup.writeText("half")
        assertEquals(Found.Damaged, store.read())
        backup.delete()
        assertEquals(Found.Damaged, store.read())
    }

    /** It would still open the library with the password of before. */
    @Test
    fun theOldBackupIsGoneBeforeTheNewFileIsThere() {
        assertTrue(store.write(full))
        val part = File(store.folder, "keys.json.tmp")
        assertTrue(File(part, "in the way").mkdirs())
        assertFalse(store.write(full.following()))
        assertNotNull(store.read() as? Found.Valid)
        assertEquals("The old one still counts", 7, sequence())
        part.deleteRecursively()

        // The backup can't be written: the change counts all the same
        assertTrue(File(store.folder, "keys.bak.json.tmp/in the way").mkdirs())
        assertTrue(store.write(full.following()))
        assertEquals(8, sequence())
        assertFalse(backup.exists() && backup.readBytes().contentEquals(full.toBytes()))
    }

    /** The start has read the backup, but could not repair the file. The next change must not lose both. */
    @Test
    fun theOnlyGoodFileStaysUntilThereIsANewOne() {
        for (damage in listOf<() -> Unit>({ file.delete() }, { file.writeText("half") })) {
            assertTrue(store.write(full))
            damage()
            val inTheWay = listOf(file, backup).map { File("${it.path}.tmp") }
            inTheWay.forEach { assertTrue(File(it, "in the way").mkdirs()) }
            assertEquals(7, sequence())
            assertFalse("It could not be repaired", file.exists() && file.readBytes().contentEquals(full.toBytes()))
            assertFalse(store.write(full.following()))
            assertEquals("The old one still counts", 7, sequence())

            // There is room for the file again, but not for its backup
            inTheWay[0].deleteRecursively()
            damage()
            assertTrue(store.write(full.following()))
            assertFalse("It holds the password of before", backup.exists())
            assertEquals(8, sequence())
            inTheWay[1].deleteRecursively()
        }
    }

    @Test
    fun aNewerFileIsLeftAlone() {
        store.folder.mkdirs()
        val newer = edited { put("v", 2) }
        file.writeBytes(newer)
        backup.writeBytes(full.toBytes())
        assertEquals(Found.TooNew, store.read())
        assertArrayEquals(newer, file.readBytes())
    }
}
