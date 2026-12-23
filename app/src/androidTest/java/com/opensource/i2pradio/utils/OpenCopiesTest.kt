package com.opensource.i2pradio.utils

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Encryption does not cover what lies beside the library, so the app has to find it. */
class OpenCopiesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = OwnLibrary(context)

    @Before
    fun setUp() = own.begin()

    @After
    fun tearDown() = own.end()

    private fun folders() = own.lock.listFiles()!!.filter { it.isDirectory }
    private fun found() = OpenCopies.find(context).map { it.name }

    private fun putAside(password: String? = null) {
        assertTrue(LibraryLock.publish(context, LibraryLock.startNew(context, password?.toCharArray())))
        runBlocking { LibraryLock.tidying?.join() }
    }

    @Test
    fun aPlainLibraryThatWasPutAsideIsFoundAndDeleted() {
        own.restart()
        assertFalse(OpenCopies.mayExist(context))
        own.add("A", "B")
        own.close()
        putAside()
        own.add("New")
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        assertTrue(OpenCopies.mayExist(context))
        assertEquals(listOf(own.file.name), found())
        OpenCopies.keep(context, OpenCopies.undecided(context))
        assertEquals("The user has decided", emptyList<Any>(), OpenCopies.undecided(context))
        assertEquals("It is still there", listOf(own.file.name), found())

        OpenCopies.delete(context, OpenCopies.find(context))
        assertEquals(emptyList<Any>(), folders())
        own.opensWith(OLD, true, listOf("New"))
    }

    /** It is why a library is put aside at all. Its beginning says nothing then. */
    @Test
    fun aDamagedPlainLibraryIsNoEncryptedOne() {
        own.restart()
        own.add(*Array(200) { "Station $it" })
        own.close()
        val bytes = own.file.readBytes()
        LibraryLock.forgetEverything()
        own.clear()
        for (i in 0 until 8192) bytes[i] = (i * 31 + i / 7).toByte()
        val leftover = File("${own.file.path}.decrypted")
        leftover.writeBytes(bytes)
        LibraryLock.start(context)
        assertEquals(LibraryFile.Kind.ENCRYPTED, LibraryFile.kindOf(leftover))
        assertEquals(listOf(leftover.name), found())
        // One that ends in the middle, with its journal beside it
        leftover.writeBytes(bytes.copyOf(bytes.size - 5000))
        File("${leftover.path}-wal").writeText("http://a.example")
        assertEquals(listOf(leftover.name, "${leftover.name}-wal"), found().sorted())
        OpenCopies.delete(context, OpenCopies.find(context))
        assertFalse(OpenCopies.mayExist(context))
    }

    @Test
    fun anEncryptedCopyIsLeftAlone() {
        own.setPassword(OLD)
        own.add(*Array(50) { "Station $it" })
        own.setEncrypted(OLD, true)
        own.restart()
        putAside(NEW)
        val kept = File(folders().single(), own.file.name)
        val before = kept.readBytes()
        assertTrue(OpenCopies.mayExist(context))
        assertEquals(emptyList<Any>(), found())

        // Only what is open goes, and the keys of the other stay
        File(kept.parentFile, "${own.file.name}.decrypted").writeText("SQLite format 3\u0000")
        OpenCopies.delete(context, OpenCopies.find(context))
        assertArrayEquals(before, kept.readBytes())
        assertTrue(File(kept.parentFile, "keys.json").exists())
        assertEquals(emptyList<Any>(), found())
    }

    private companion object {
        const val OLD = "old password"
        const val NEW = "neues Paßwort"
    }
}
