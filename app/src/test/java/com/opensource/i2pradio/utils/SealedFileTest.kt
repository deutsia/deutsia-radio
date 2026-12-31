package com.opensource.i2pradio.utils

import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.KeyPair
import java.security.KeyPairGenerator
import kotlin.random.Random

class SealedFileTest {

    @get:Rule val folder = TemporaryFolder()

    @Before
    fun setUp() {
        mockkStatic("com.opensource.i2pradio.utils.KeyFileKt")
        every { syncFolder(any()) } returns true
    }

    @After fun tearDown() = unmockkAll()

    private fun bytes(count: Int) = Random(count).nextBytes(count)
    private fun file(name: String = "a") = File(folder.root, name).apply { delete() }

    private fun written(data: ByteArray, file: File = file(), keys: KeyPair = KEYS, isWhole: Boolean = true): File {
        SealedFile.Writer(file, keys.public, JSONObject().put("name", "Ä")).use {
            it.write(data)
            if (isWhole) it.finish(7)
        }
        return file
    }

    private fun reader(file: File) = SealedFile.Reader(file) { id -> KEYS.private.takeIf { id == SealedFile.idOf(KEYS.public) } }
    private fun read(file: File): ByteArray = reader(file).use { reader -> ByteArrayOutputStream().also { out -> reader.readAll { data, count -> out.write(data, 0, count) } }.toByteArray() }

    @Test
    fun everySizeComesBack() {
        for (size in listOf(0, 1, PART - 1, PART, PART + 1, 13 * PART, 13 * PART + 1, 14 * PART, 14 * PART + 1, 30 * PART + 5)) {
            val data = bytes(size)
            val file = written(data)
            assertEquals("$size", 0L, file.length() % (1 shl 20))
            assertArrayEquals("$size", data, read(file))
            reader(file).use {
                assertTrue(it.isWhole)
                assertEquals(size.toLong(), it.size)
                assertEquals(7L, it.millis)
                assertEquals("Ä", it.meta.getString("name"))
            }
        }
    }

    @Test
    fun jumps() {
        val data = bytes(5 * PART + 100)
        reader(written(data)).use { reader ->
            val random = Random(1)
            repeat(200) {
                val from = random.nextInt(data.size)
                val into = ByteArray(300)
                val count = reader.readAt(from.toLong(), into)
                assertArrayEquals(data.copyOfRange(from, from + count), into.copyOf(count))
            }
            assertEquals(-1, reader.readAt(data.size.toLong(), ByteArray(1)))
        }
    }

    @Test
    fun whatWasCutOffIsGoodUpToThere() {
        val data = bytes(4 * PART + 9)
        val whole = written(data).readBytes()
        val file = file("b")
        for (blocks in 2..7) for (more in listOf(-1, 0, 1)) {
            file.writeBytes(whole.copyOf(blocks * SealedFile.BLOCK + more))
            val good = ((if (more < 0) blocks - 1 else blocks) - 2) * PART
            if (good < 0) assertThrows(IOException::class.java) { reader(file) } else {
                reader(file).use { assertFalse(it.isWhole) }
                assertArrayEquals("$blocks $more", data.copyOf(minOf(good, data.size)), read(file))
            }
        }
        for (length in listOf(0, 1, SealedFile.BLOCK)) {
            file.writeBytes(whole.copyOf(length))
            assertThrows(IOException::class.java) { reader(file) }
        }
        assertArrayEquals("never finished", data.copyOf(4 * PART), read(written(data, isWhole = false)))
    }

    /** Whatever was changed, nothing wrong is ever given out. */
    @Test
    fun noChangeStaysUnnoticed() {
        val data = bytes(3 * PART)
        val whole = written(data).readBytes()
        val file = file("b")
        val places = listOf(0, 8, 16, 18, 300, 500, SealedFile.BLOCK - 1) + (1..15).flatMap { listOf(it * SealedFile.BLOCK, it * SealedFile.BLOCK + 5, (it + 1) * SealedFile.BLOCK - 1) }
        for (place in places) {
            file.writeBytes(whole.copyOf().also { it[place] = (it[place].toInt() xor 1).toByte() })
            val result = try { read(file) } catch (e: IOException) { continue }
            assertArrayEquals("$place", data.copyOf(result.size), result)
        }
    }

    @Test
    fun blocksStayWhereTheyBelong() {
        val whole = written(bytes(3 * PART)).readBytes()
        val other = written(bytes(3 * PART), file("c")).readBytes()
        val size = SealedFile.BLOCK
        fun check(what: String, change: (ByteArray) -> Unit) {
            val file = file("b").apply { writeBytes(whole.copyOf().also(change)) }
            assertThrows(what, IOException::class.java) { read(file) }
        }
        check("swapped") { whole.copyInto(it, 2 * size, 3 * size, 4 * size); whole.copyInto(it, 3 * size, 2 * size, 3 * size) }
        check("of another file") { other.copyInto(it, 2 * size, 2 * size, 3 * size) }
        check("the head of another file") { other.copyInto(it, 0, 0, size) }
    }

    @Test
    fun anotherKeyDoesNotOpenIt() {
        val file = written(bytes(10), keys = OTHER)
        assertThrows(SealedFile.NoKeyException::class.java) { reader(file) }
        assertThrows(IOException::class.java) { SealedFile.Reader(file) { KEYS.private } }
    }

    /** The private key is not there while the library is locked. */
    @Test
    fun theWriterReadsWithoutThePrivateKey() {
        val data = bytes(200_000)
        val file = file()
        val writer = SealedFile.Writer(file, KEYS.public, JSONObject().put("station", "x"))
        writer.write(data)
        assertEquals("only what is on the disk", 200_000L / SealedFile.DATA * SealedFile.DATA, writer.bytes)
        writer.finish(5)
        writer.reader().use { reader ->
            val out = ByteArrayOutputStream()
            reader.readAll { part, count -> out.write(part, 0, count) }
            assertArrayEquals(data, out.toByteArray())
            assertTrue(reader.isWhole)
            assertEquals(5L, reader.millis)
        }
        assertEquals(SealedFile.idOf(KEYS.public), SealedFile.idOf(file))
        assertThrows("nobody can tell", IOException::class.java) { SealedFile.idOf(File(folder.root, "none")) }
        assertEquals(null, SealedFile.idOf(file("b").apply { writeBytes(ByteArray(100)) }))
    }

    @Test
    fun nothingIsWrittenAfterTheEnd() {
        val writer = SealedFile.Writer(file(), KEYS.public, JSONObject())
        writer.finish()
        assertThrows(IOException::class.java) { writer.write(bytes(PART)) }
        assertThrows("never two in one file", IOException::class.java) { SealedFile.Writer(File(folder.root, "a"), KEYS.public, JSONObject()) }
    }

    @Test
    fun sealedAndBack() {
        val plain = File(folder.root, "plain").apply { writeBytes(bytes(200_000)) }
        val before = plain.readBytes()
        val sealed = File(folder.root, "plain.sealed")
        SealedFile.seal(plain, sealed, KEYS.public, KEYS.private, JSONObject())
        assertTrue("whoever asked for it deletes it", plain.exists())
        SealedFile.unseal(sealed, plain) { KEYS.private }
        plain.delete()
        SealedFile.unseal(sealed, plain) { KEYS.private }
        assertArrayEquals(before, plain.readBytes())
        plain.appendText("changed")
        assertThrows(IOException::class.java) { SealedFile.unseal(sealed, plain) { KEYS.private } }
        assertEquals("another file is not replaced", 200_007L, plain.length())
        RandomAccessFile(sealed, "rw").use { it.setLength(it.length() - 1) }
        plain.delete()
        assertThrows(IOException::class.java) { SealedFile.unseal(sealed, plain) { KEYS.private } }
        assertEquals(listOf("plain.sealed"), folder.root.list()!!.toList())
    }

    @Test
    fun closedAnewItIsTheSameForAnotherKey() {
        val new = KeyPairGenerator.getInstance("RSA").run { initialize(3072); generateKeyPair() }
        val keyOf = { id: String -> KEYS.private.takeIf { id == SealedFile.idOf(KEYS.public) } }
        for (isWhole in listOf(true, false)) {
            val data = bytes(3 * PART)
            val old = written(data, isWhole = isWhole)
            val before = old.readBytes()
            val copy = file("b")
            SealedFile.closeAnew(old, copy, keyOf, new.public, new.private)
            assertArrayEquals(before, old.readBytes())
            assertEquals(old.length(), copy.length())
            assertEquals(SealedFile.idOf(new.public), SealedFile.idOf(copy))
            assertThrows(IOException::class.java) { SealedFile.Reader(copy) { KEYS.private } }
            SealedFile.Reader(copy) { new.private }.use { reader ->
                val out = ByteArrayOutputStream()
                reader.readAll { part, count -> out.write(part, 0, count) }
                assertArrayEquals(data, out.toByteArray())
                assertEquals(listOf(isWhole, "Ä", if (isWhole) 7L else 0L), listOf(reader.isWhole, reader.meta.getString("name"), reader.millis))
            }
        }
        // A damaged one stays, and leaves nothing
        val old = written(bytes(3 * PART))
        RandomAccessFile(old, "rw").use { it.seek(SealedFile.BLOCK * 3L); it.write(1) }
        val copy = file("b")
        assertThrows(IOException::class.java) { SealedFile.closeAnew(old, copy, keyOf, new.public, new.private) }
        assertFalse(copy.exists())
        assertTrue(old.exists())
    }

    private companion object {
        const val PART = SealedFile.DATA
        val KEYS: KeyPair by lazy { make() }
        val OTHER: KeyPair by lazy { make() }
        fun make(): KeyPair = KeyPairGenerator.getInstance("RSA").run { initialize(3072); generateKeyPair() }
    }
}
