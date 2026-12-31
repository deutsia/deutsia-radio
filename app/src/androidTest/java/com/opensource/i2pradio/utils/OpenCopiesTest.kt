package com.opensource.i2pradio.utils

import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.recording.SealedRecordings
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
    private val prefs = context.getSharedPreferences("DeutsiaRadioPrefs", 0)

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

        assertTrue(prefs.contains("open_copies_kept"))
        OpenCopies.delete(context, OpenCopies.find(context))
        assertFalse(prefs.contains("open_copies_kept"))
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

    /** A plain library that was put aside, with a journal, and an encrypted one in its place. Its content before. */
    private fun keptCopy(): Map<String, ByteArray> {
        own.restart()
        own.add("A", "B")
        own.close()
        putAside()
        own.add("New")
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        val folder = folders().single { own.file.name in it.list().orEmpty() }
        File(folder, "${own.file.name}-wal").writeText("http://journal.example")
        own.restart()
        own.logIn(OLD)
        OpenCopies.keep(context, OpenCopies.undecided(context))
        return folder.listFiles()!!.filter { it.name.startsWith(own.file.name) }.associate { it.path to it.readBytes() }
    }

    private fun isSealed(before: Map<String, ByteArray>, step: String) {
        assertEquals(step, emptyList<String>(), found())
        for (path in before.keys) {
            assertFalse(step, File(path).exists())
            val sealed = File(path + SealedFile.ENDING).readBytes()
            assertFalse(step, "http" in String(sealed, Charsets.ISO_8859_1) || "CREATE TABLE" in String(sealed, Charsets.ISO_8859_1))
        }
    }

    @Test
    fun aKeptCopyIsEncryptedAndComesBackWithTheOthers() {
        val before = keptCopy()
        assertEquals(2, before.size)
        OpenCopies.seal(context, except = before.keys.map(::File))
        assertEquals("somebody is asked about it", 2, found().size)
        OpenCopies.seal(context, except = emptyList())
        isSealed(before, "sealed")
        assertFalse("its name has a date", prefs.contains("open_copies_kept"))
        assertEquals("nobody is asked again", emptyList<Any>(), OpenCopies.undecided(context))
        own.changePassword(OLD, NEW)
        own.setEncrypted(NEW, false)
        for ((path, bytes) in before) {
            assertArrayEquals(bytes, File(path).readBytes())
            assertFalse(File(path + SealedFile.ENDING).exists())
        }
        own.restart()
        assertEquals(listOf("New"), own.names())
        assertEquals(emptyMap<String, String>(), LibraryRows.all(com.opensource.i2pradio.data.RadioDatabase.getDatabase(context).openHelper.writableDatabase, "recording_key"))
        assertEquals(null, RecordingKeys.publicKey(context))
    }

    @Test
    fun aCopyIsNeverLostWhileItIsEncrypted() {
        val before = keptCopy()
        for (step in listOf("copies sealed", "open copies gone")) {
            LibraryLock.afterStep = { if (it == step) throw IllegalStateException("The app has ended") }
            OpenCopies.seal(context, except = emptyList())
            LibraryLock.afterStep = {}
            for (path in before.keys) assertTrue(step, File(path).exists() || File(path + SealedFile.ENDING).exists())
            own.restart()
            own.logIn(OLD)
        }
        OpenCopies.seal(context, except = emptyList())
        isSealed(before, "in the end")
        // Left while it works: nothing goes without a key that is stored
        LibraryLock.lock(context)
        File(before.keys.first()).writeText("CREATE TABLE")
        OpenCopies.seal(context, except = emptyList())
        assertTrue(File(before.keys.first()).delete())
    }

    /** The question about recordings can come up twice, and each time the copies are sealed. */
    @Test
    fun twoThatSealTheSameCopyLoseNothing() {
        val before = keptCopy()
        val copy = File(before.keys.first { it.endsWith(own.file.name) })
        val bytes = ByteArray(24 * 1024 * 1024).also { java.util.Random(5).nextBytes(it) }
        copy.appendBytes(bytes)
        OpenCopies.keep(context, OpenCopies.undecided(context))
        val content = copy.readBytes()
        val unfinished = File(copy.path + SealedFile.ENDING + SealedFile.UNFINISHED)
        val key = RecordingKeys.now(com.opensource.i2pradio.data.RadioDatabase.getDatabase(context))!!.private
        var isWhole: Boolean? = null
        LibraryLock.afterStep = {
            // From here on it is the only one
            if (it == "open copies gone" && isWhole == null) isWhole = try {
                SealedFile.Reader(File(copy.path + SealedFile.ENDING)) { key }.use { reader -> reader.isWhole && reader.size == content.size.toLong() }
            } catch (_: Exception) { false }
        }
        val first = kotlin.concurrent.thread { OpenCopies.seal(context, except = emptyList()) }
        while (first.isAlive && unfinished.length() < content.size) Thread.sleep(1)
        // While that is read again
        Thread.sleep(150)
        assertTrue("It was too quick for this test", first.isAlive)
        OpenCopies.seal(context, except = emptyList())
        first.join()
        LibraryLock.afterStep = {}
        assertEquals(true, isWhole)
        val out = java.io.ByteArrayOutputStream()
        SealedFile.Reader(File(copy.path + SealedFile.ENDING)) { key }.use { it.readAll { data, count -> out.write(data, 0, count) } }
        assertArrayEquals(content, out.toByteArray())
    }

    /** Only the copy can open a recording. If the user lets it go, that must not be lost with it. */
    @Test
    fun theKeysOfRecordingsAreTakenOutOfACopyBeforeItGoes() {
        own.restart()
        own.add("A")
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        val open = SealedRecordings.begin(context, RecordingKeys.publicKey(context)!!, SealedRecordings.metaOf("A", "", "mp3", false, 1), isRecording = false)
        open.writer.write(ByteArray(1000) { 3 }, 0, 1000)
        open.writer.finish()
        open.close(keeps = true)
        own.setEncrypted(OLD, false)
        own.restart()
        own.names()
        own.close()
        putAside()
        own.add("New")
        assertEquals("the new library can't open it", 1, SealedRecordings.list(context).others)
        val before = OpenCopies.find(context).associateWith { it.readBytes() to it.lastModified() }
        assertEquals(0, OpenCopies.takeKeys(context, before.keys.toList()))
        for ((file, old) in before) {
            assertArrayEquals(old.first, file.readBytes())
            assertEquals(old.second, file.lastModified())
        }
        OpenCopies.delete(context, before.keys.toList())
        assertEquals(1, SealedRecordings.list(context).recordings.size)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        SealedRecordings.list(context).let { assertEquals(1 to 0, it.recordings.size to it.others) }
    }

    /** What is closed for a library that nobody can open would be lost, and nobody would notice. */
    @Test
    fun anotherLibraryGetsAnotherKey() {
        own.restart()
        own.add("A")
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.logIn(OLD)
        val first = RecordingKeys.publicKey(context)
        assertTrue(first != null)
        own.restart()
        own.logIn(OLD)
        assertEquals("the same for the same library", first, RecordingKeys.publicKey(context))
        own.changePassword(OLD, NEW)
        val second = RecordingKeys.publicKey(context)
        assertFalse(first == second)
        own.restart()
        assertEquals("before the login", second, RecordingKeys.publicKey(context))
        LibraryLock.afterStep = { if (it == "moved") assertEquals(null, RecordingKeys.publicKey(context)) }
        putAside(NEW)
        LibraryLock.afterStep = {}
        assertFalse(second == RecordingKeys.publicKey(context))
        File(context.filesDir, "sealed/public").writeText("damaged")
        own.restart()
        own.logIn(NEW)
        assertTrue(RecordingKeys.publicKey(context) != null)
    }

    private companion object {
        const val OLD = "old password"
        const val NEW = "neues Paßwort"
    }
}
