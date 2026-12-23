package com.opensource.i2pradio.utils

import com.opensource.i2pradio.utils.LibraryFile.Kind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryFileTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun kindOf(content: ByteArray) = LibraryFile.kindOf(folder.newFile().apply { writeBytes(content) })

    @Test
    fun theFileTellsWhetherItIsEncrypted() {
        assertEquals(Kind.MISSING, LibraryFile.kindOf(File(folder.root, "none")))
        assertEquals(Kind.MISSING, kindOf(ByteArray(0)))
        assertEquals(Kind.PLAIN, kindOf("SQLite format 3\u0000and more".toByteArray()))
        assertEquals(Kind.PLAIN, kindOf("SQLite format 3\u0000".toByteArray()))
        // Never taken for a plain or a missing one, which would be opened and written to
        assertEquals(Kind.ENCRYPTED, kindOf("SQLite format 3".toByteArray()))
        assertEquals(Kind.ENCRYPTED, kindOf("SQLite format 3 and more".toByteArray()))
        assertEquals(Kind.ENCRYPTED, kindOf(ByteArray(16)))
        assertEquals(Kind.ENCRYPTED, kindOf(ByteArray(4096) { (it * 31).toByte() }))
    }

    /** What every version added, in the order of the migrations. */
    @Test
    fun theColumnsTellTheVersion() {
        val tables = mutableSetOf("radio_stations")
        val columns = mutableSetOf("id", "name")
        fun version() = LibraryFile.versionOf(tables, columns)
        assertEquals(1, version())
        columns += "proxyType"
        assertEquals(2, version())
        columns += "isLiked"
        assertEquals(3, version())
        columns += "source"
        assertEquals(4, version())
        tables += "browse_history"
        assertEquals(5, version())
        columns += "customProxyProtocol"
        assertEquals(6, version())
        columns += "hlsHint"
        assertEquals(9, version())
        columns += "displayOrder"
        assertEquals(10, version())
        tables += "scheduled_recordings"
        assertEquals(11, version())
    }
}
