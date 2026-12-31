package com.opensource.i2pradio.recording

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

class ScheduleCopyMarkTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "current") }
    private fun mark() = ScheduleCopyMark(file)

    private fun current() = mark().apply { clear(beforeReading()) }

    @Test
    fun nothingIsCurrentBeforeTheFirstCopy() {
        assertTrue(mark().isSet)
        current()
        assertFalse(mark().isSet)
    }

    @Test
    fun aChangeSetsItUntilItIsCopied() = runTest {
        val mark = current()
        mark.during {
            // Already before the write, and also for the next start of the app
            assertTrue(mark.isSet)
            assertTrue(mark().isSet)
        }
        assertTrue(mark().isSet)
        mark.clear(mark.beforeReading())
        assertFalse(mark().isSet)
    }

    @Test
    fun aCopyThatMayHaveMissedAChangeDoesNotClearIt() = runTest {
        val mark = current()
        mark.during {
            val step = mark.beforeReading()
            assertNull(step)
            mark.clear(step)
        }
        assertTrue(mark.isSet)
        val step = mark.beforeReading()
        mark.during { }
        mark.clear(step)
        assertTrue(mark.isSet)
    }

    @Test
    fun aFailedChangeEndsToo() = runTest {
        val mark = current()
        try {
            mark.during { throw IOException() }
        } catch (expected: IOException) {
        }
        mark.clear(mark.beforeReading())
        assertFalse(mark.isSet)
    }

    /** As when the storage is full. */
    @Test
    fun staysSetIfItCannotBeTakenBack() {
        val mark = ScheduleCopyMark(File(folder.root, "missing/current"))
        mark.clear(mark.beforeReading())
        assertTrue(mark.isSet)
    }

    @Test
    fun waitsOnlyForAWhile() {
        val mark = current()
        assertTrue(mark.awaitCurrent(0))
        mark.set()
        assertFalse(mark.awaitCurrent(20))
        val copy = thread {
            Thread.sleep(50)
            mark.clear(mark.beforeReading())
        }
        assertEquals(true, mark.awaitCurrent(10_000))
        copy.join()
    }

    /** The file system notes when a file was made. If that was at each change, it would tell when a station was edited. */
    @Test
    fun theFileIsNeverMadeAnewAndHasNoDate() = runTest {
        fun number() = java.nio.file.Files.getAttribute(file.toPath(), "unix:ino")
        val mark = current()
        val before = number()
        folder.root.setLastModified(5_000)
        mark.during { assertTrue(mark().isSet) }
        assertEquals(before, number())
        assertEquals(1_577_836_800_000L, file.lastModified())
        mark.clear(mark.beforeReading())
        assertFalse(mark().isSet)
        assertEquals(before, number())
        assertEquals(1_577_836_800_000L, file.lastModified())
        assertEquals("nor does the folder tell", 5_000L, folder.root.lastModified())
    }

    /** As the older versions left it. */
    @Test
    fun aFileThatCannotBeChangedGoes() {
        file.createNewFile()
        assertTrue(file.setWritable(false))
        val mark = mark()
        assertFalse(mark.isSet)
        mark.set()
        assertTrue(mark.isSet)
        assertTrue(mark().isSet)
    }

}
