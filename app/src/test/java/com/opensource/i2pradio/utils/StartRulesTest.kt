package com.opensource.i2pradio.utils

import com.opensource.i2pradio.data.LibraryTrouble
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Every row of both tables in the plan, with real files. */
class StartRulesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val library by lazy { File(folder.root, "databases/radio_database") }
    private val converted by lazy { LibraryFile.converted(library) }
    private val wal by lazy { File("${library.path}-wal") }
    private val store by lazy { KeyFileStore(File(folder.root, "lock")) }

    private val headA = ByteArray(16) { 1 }
    private val headB = ByteArray(16) { 2 }
    private val headC = ByteArray(16) { 3 }
    private val plainHead = "SQLite format 3\u0000".toByteArray()

    private var wasMade = true
    private var oldCounts = false
    private var old: OldValues? = null
    private var isOldUnreadable = false
    private var hasAsked = false

    private fun slot() = PasswordSlot(PasswordSlots.STRONG, ByteArray(16), "alias", ByteArray(16), ByteArray(12), ByteArray(48))
    private val plain = LockState(false, null, slot())
    private fun encrypted(head: ByteArray?) = LockState(true, head, slot())
    private fun oldValues(isEncrypted: Boolean, mark: Int = 9) = OldValues(isEncrypted, ByteArray(32), "hash", ByteArray(32) { mark.toByte() })

    private fun File.has(head: ByteArray, rest: String = "the rest") = writeBytes(head + rest.toByteArray())

    @Before
    fun setUp() {
        library.parentFile!!.mkdirs()
    }

    private fun rules() = StartRules(library, store, wasMade, oldCounts, { old != null || isOldUnreadable }, {
        hasAsked = true
        if (isOldUnreadable) throw OldSettings.UnreadableException("For the test")
        old
    })

    private fun start(keys: KeyFile? = null): Start {
        if (keys != null) assertTrue(store.write(keys))
        return rules().run()
    }

    private fun stored() = (store.read() as KeyFileStore.Found.Valid).keys
    private fun Start.isBlocked(trouble: LibraryTrouble) = assertEquals(trouble, (this as Start.Blocked).trouble)
    private fun Start.isOpen() = assertTrue("$this", this is Start.Open)
    private fun Start.isLocked() = assertTrue("$this", this is Start.Locked)
    private fun Start.isUpgrade() = assertTrue("$this", this is Start.Upgrade)

    // ===== A change is announced =====

    private fun changed(now: LockState = encrypted(headA), next: LockState = encrypted(headB)) = KeyFile(4, now, next)

    private fun isDone(head: ByteArray) {
        assertNull(stored().next)
        assertArrayEquals(head, LibraryFile.headOf(library))
        assertFalse(converted.exists())
    }

    @Test
    fun aRenamedCopyBecomesValid() {
        for ((next, head) in listOf(encrypted(headB) to headB, plain to plainHead)) {
            library.has(head)
            start(changed(next = next)).run { if (next.isEncrypted) isLocked() else isOpen() }
            assertEquals(next.isEncrypted, stored().now.isEncrypted)
            isDone(head)
        }
    }

    @Test
    fun aCompleteCopyIsPutInItsPlace() {
        for (isThere in listOf(true, false)) for (now in listOf(encrypted(headA) to headA, plain to plainHead)) {
            library.delete()
            if (isThere) library.has(now.second)
            wal.writeBytes(ByteArray(0))
            converted.has(headB, "new")
            start(changed(now.first)).isLocked()
            assertArrayEquals(headB, stored().now.head)
            isDone(headB)
            assertFalse(wal.exists())
        }
    }

    @Test
    fun withoutACompleteCopyNothingHasChanged() {
        library.has(headA)
        start(changed()).isLocked()
        assertArrayEquals(headA, stored().now.head)
        isDone(headA)

        converted.has(headC)
        start(changed()).isLocked()
        isDone(headA)

        converted.has(headB)
        wal.writeText("something new")
        start(changed()).isLocked()
        assertArrayEquals(headA, stored().now.head)
        isDone(headA)
        assertEquals("The journal belongs to the library", "something new", wal.readText())
    }

    @Test
    fun whatFitsNeitherStateIsLeftAlone() {
        library.has(headC)
        converted.has(headB)
        start(changed()).isBlocked(LibraryTrouble.MISMATCH)
        assertArrayEquals(headC, LibraryFile.headOf(library))
        assertTrue(converted.exists())
        assertEquals(4, stored().sequence)

        library.delete()
        converted.has(headC)
        start(changed()).isBlocked(LibraryTrouble.MISMATCH)
        assertTrue(converted.exists())
        assertEquals(4, stored().sequence)
    }

    /** While a copy counts, nobody may open the library: what is added to it would be missing in the copy. */
    @Test
    fun ifTheKeyFileCantBeWrittenNothingIsOpened() {
        library.has(headA)
        store.write(changed())
        assertTrue(File(store.folder, "keys.json.tmp/in the way").mkdirs())
        rules().run().isBlocked(LibraryTrouble.OTHER)
        converted.has(headB)
        rules().run().isBlocked(LibraryTrouble.OTHER)
        File(store.folder, "keys.json.tmp").deleteRecursively()
        rules().run().isLocked()
        isDone(headB)
    }

    @Test
    fun aRenameThatFailsIsTakenBack() {
        library.has(headA)
        converted.has(headB)
        assertTrue(library.parentFile!!.setWritable(false))
        try {
            start(changed()).isLocked()
        } finally {
            library.parentFile!!.setWritable(true)
        }
        assertNull(stored().next)
        assertArrayEquals(headA, stored().now.head)
        assertArrayEquals(headA, LibraryFile.headOf(library))
        // Only a copy that counts for nothing is left, and the next start deletes it
        rules().run().isLocked()
        isDone(headA)
    }

    @Test
    fun aLibraryThatCantBeReadIsLeftAlone() {
        assertTrue(File(library, "in the way").mkdirs())
        converted.has(headB)
        start(changed()).isBlocked(LibraryTrouble.OTHER)
        assertTrue(converted.exists())
    }

    // ===== Nothing is announced =====

    @Test
    fun aPlainLibraryOpens() {
        start(KeyFile(1, plain)).isOpen()
        library.has(plainHead)
        converted.has(headB)
        start(KeyFile(1, plain)).isOpen()
        assertFalse("It never became valid", converted.exists())
        assertFalse("The old settings are not asked", hasAsked)
    }

    @Test
    fun anEncryptedFileInThePlaceOfAPlainOne() {
        library.has(headA)
        start(KeyFile(1, plain)).isBlocked(LibraryTrouble.MISMATCH)
        old = oldValues(isEncrypted = false)
        start(KeyFile(1, plain)).isBlocked(LibraryTrouble.MISMATCH)
        old = oldValues(isEncrypted = true)
        start(KeyFile(1, plain)).isUpgrade()
        isOldUnreadable = true
        start(KeyFile(1, plain)).isBlocked(LibraryTrouble.KEY_STORE)
    }

    @Test
    fun theEncryptedLibraryIsLocked() {
        library.has(headA)
        old = oldValues(true)
        start(KeyFile(1, encrypted(headA))).isLocked()
        start(KeyFile(1, encrypted(null))).isLocked()
        library.has(plainHead)
        start(KeyFile(1, encrypted(headA))).isLocked()
        library.delete()
        converted.has(headB)
        start(KeyFile(1, encrypted(headA))).isLocked()
        assertTrue("It could be all there is", converted.exists())
        assertFalse(hasAsked)
    }

    @Test
    fun anotherEncryptedLibraryIsOnlyTakenFromAnOldVersion() {
        library.has(headB)
        start(KeyFile(1, encrypted(headA))).isBlocked(LibraryTrouble.MISMATCH)
        old = oldValues(true, mark = 9)
        start(KeyFile(1, encrypted(headA), old = OldLock.FENCED, oldMark = old!!.mark)).isBlocked(LibraryTrouble.MISMATCH)
        val keys = KeyFile(1, encrypted(headA), old = OldLock.FENCED, oldMark = ByteArray(32) { 8 })
        assertArrayEquals(headA, (start(keys) as Start.Upgrade).keys!!.now.head)
    }

    // ===== No key file =====

    @Test
    fun aLostKeyFileIsNoNewInstallation() {
        for (head in listOf(null, plainHead, headA)) {
            library.delete()
            head?.let { library.has(it) }
            start().isBlocked(LibraryTrouble.LOCK_LOST)
            old = oldValues(true)
            start().isBlocked(LibraryTrouble.LOCK_LOST)
            // Until the old settings are fenced they still open it
            oldCounts = true
            start().isUpgrade()
            oldCounts = false
            old = null
        }
        // Damaged without the mark: the mark may have been lost too
        wasMade = false
        store.folder.mkdirs()
        File(store.folder, "keys.json").writeText("half")
        start().isBlocked(LibraryTrouble.LOCK_LOST)
    }

    @Test
    fun withoutAnythingItIsANewInstallation() {
        wasMade = false
        assertSame(Start.New, start())
        library.has(plainHead)
        assertSame(Start.New, start())
        old = oldValues(false)
        start().isUpgrade()
        library.has(headA)
        start().isUpgrade()
        old = null
        start().isBlocked(LibraryTrouble.LOCK_LOST)
    }

    @Test
    fun aKeyFileOfANewerAppWaitsForIt() {
        store.folder.mkdirs()
        File(store.folder, "keys.json").writeText("{\"v\": 2}")
        library.has(plainHead)
        start().isBlocked(LibraryTrouble.TOO_NEW)
    }
}
