package com.opensource.i2pradio.utils

import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * An encrypted file that can be written while the library is locked: for that only the public key is needed. Never change the format.
 *
 * It has blocks of the same size. The first holds the key of the file, closed with RSA-OAEP. All others are closed with that key,
 * AES-256-GCM, and their number: a small JSON, the data, zeros up to a whole number of MiB, and the end. Without the end it was cut off,
 * and everything before is good. Whoever can write to the phone can also make such a file: it only protects from being read.
 */
internal object SealedFile {
    const val BLOCK = 65_536
    /** What a block holds besides its kind, its length and the tag. */
    const val DATA = BLOCK - 16 - 5
    private const val BLOCKS_PER_MIB = 16
    private val MAGIC = "DEUTSIA1".toByteArray(Charsets.US_ASCII)
    private val CONTEXT = "deutsia-sealed/1".toByteArray(Charsets.US_ASCII)
    private const val ID = 8
    /** So that a file does not say when it was written. */
    private const val FIXED_DATE = 1_577_836_800_000L

    private enum class Kind { META, DATA, PAD, END }

    fun idOf(key: PublicKey): String = MessageDigest.getInstance("SHA-256").digest(key.encoded).copyOf(ID).toHex()

    /** All of them stated, because the usual ones are not the same on every Android. */
    private fun oaep(mode: Int, key: java.security.Key): Cipher = Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
        init(mode, key, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
    }

    /** What is the same for all blocks of a file. */
    class Blocks(key: ByteArray, head: ByteArray) {
        private val key = SecretKeySpec(key, "AES")
        private val aad = CONTEXT + MessageDigest.getInstance("SHA-256").digest(head)

        fun cipher(mode: Int, number: Long): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(number).array()))
            updateAAD(aad)
        }
    }

    /**
     * There is one writer for a file, from the beginning to the end. After an error it writes nothing more, or a number could be used twice.
     * @param isRecording every block is on the disk before the next one
     */
    class Writer(private val file: File, key: PublicKey, meta: JSONObject, private val isRecording: Boolean = false) : Closeable {
        private val out: FileOutputStream
        private val blocks: Blocks
        private var number = 0L
        private val buffer = ByteArray(DATA)
        private var filled = 0
        /** What is in whole blocks. */
        var bytes = 0L
            private set
        private var isDead = false

        init {
            if (!file.createNewFile()) throw IOException("There is such a file")
            out = FileOutputStream(file)
            try {
                val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
                val closed = oaep(Cipher.ENCRYPT_MODE, key).doFinal(secret)
                val head = ByteBuffer.allocate(BLOCK).put(MAGIC).put(idOf(key).hexToBytes()).putShort(closed.size.toShort()).put(closed).array()
                blocks = Blocks(secret, head)
                out.write(head)
                put(Kind.META, meta.toString().toByteArray())
                // Without this a crash can take the name of the file
                if (isRecording) syncFolder(file.parentFile!!)
            } catch (e: Exception) {
                out.close()
                file.delete()
                throw e as? IOException ?: IOException("The file can't be begun", e)
            }
        }

        fun write(data: ByteArray, offset: Int = 0, length: Int = data.size) {
            var from = offset
            while (from < offset + length) {
                val count = minOf(DATA - filled, offset + length - from)
                data.copyInto(buffer, filled, from, from + count)
                filled += count
                from += count
                if (filled == DATA) flush()
            }
        }

        private fun flush() {
            if (filled == 0) return
            put(Kind.DATA, buffer, filled)
            bytes += filled
            filled = 0
        }

        private fun put(kind: Kind, data: ByteArray, length: Int = data.size) {
            if (isDead) throw IOException("The file was given up")
            require(length <= DATA)
            isDead = true
            val plain = ByteBuffer.allocate(BLOCK - 16).put(kind.ordinal.toByte()).putInt(length).put(data, 0, length).array()
            out.write(blocks.cipher(Cipher.ENCRYPT_MODE, number).doFinal(plain))
            if (isRecording) out.fd.sync()
            number++
            isDead = false
        }

        /** Only with this the file is whole. */
        fun finish(millis: Long = 0) {
            flush()
            // The first block, and the end
            while ((number + 2) % BLOCKS_PER_MIB != 0L) put(Kind.PAD, ByteArray(0))
            put(Kind.END, JSONObject().put("bytes", bytes).put("millis", millis).toString().toByteArray())
            isDead = true
            out.fd.sync()
            close()
            syncFolder(file.parentFile!!)
        }

        /** Everything so far is on the disk, and the file stays one that was cut off. */
        fun cutOff() {
            flush()
            isDead = true
            out.fd.sync()
            close()
        }

        /** Without [finish] it is one that was cut off. */
        override fun close() {
            isDead = true
            out.close()
            hideDate(file)
        }

        /** What was written, read from the disk. The private key is not needed for that. */
        fun reader() = Reader(file, blocks) { null }
    }

    fun hideDate(file: File) = file.setLastModified(FIXED_DATE)

    /** Of the key that [file] is closed with. Null if it is not such a file. @throws IOException if nobody can tell */
    fun idOf(file: File): String? = RandomAccessFile(file, "r").use { input ->
        if (input.length() < MAGIC.size + ID) return null
        val front = ByteArray(MAGIC.size + ID).also(input::readFully)
        front.copyOfRange(MAGIC.size, front.size).toHex().takeIf { front.copyOf(MAGIC.size).contentEquals(MAGIC) }
    }

    /** Whether it can hold anything. It was cut off right at its beginning if not. */
    fun hasBegun(file: File) = file.length() >= 2L * BLOCK

    private fun blocksOf(head: ByteArray, keyOf: (String) -> PrivateKey?): Blocks {
        val front = ByteBuffer.wrap(head)
        if (!ByteArray(MAGIC.size).also { front.get(it) }.contentEquals(MAGIC)) throw IOException("Not such a file")
        val key = keyOf(ByteArray(ID).also { front.get(it) }.toHex()) ?: throw NoKeyException()
        val length = front.short.toInt()
        if (length !in 1..1024) throw IOException("Damaged")
        return Blocks(oaep(Cipher.DECRYPT_MODE, key).doFinal(ByteArray(length).also { front.get(it) }), head)
    }

    /**
     * @param known if its key is known already
     * @param keyOf the private key for an id, null if there is none
     * @throws IOException if it can't be opened
     */
    class Reader(file: File, known: Blocks? = null, keyOf: (String) -> PrivateKey?) : Closeable {
        private val input = RandomAccessFile(file, "r")
        private val blocks: Blocks
        /** Whole blocks after the first. A torn one at the end does not count. */
        private val count = input.length() / BLOCK - 1
        val meta: JSONObject
        /** False if it was cut off. */
        val isWhole: Boolean
        /** How much data there is. */
        val size: Long
        val millis: Long

        init {
            try {
                if (count < 1) throw IOException("Too short")
                val head = ByteArray(BLOCK).also { input.seek(0); input.readFully(it) }
                blocks = known ?: blocksOf(head, keyOf)
                val first = get(0)
                if (first?.kind != Kind.META) throw IOException("Damaged")
                meta = JSONObject(String(first.data))
                val end = get(count - 1)?.takeIf { it.kind == Kind.END }?.let { JSONObject(String(it.data)) }
                val whole = end?.getLong("bytes")
                // One before the data, one after it
                if (whole != null && (whole < 0 || partsOf(whole) + 2 > count || (count + 1) % BLOCKS_PER_MIB != 0L)) throw IOException("Damaged")
                isWhole = whole != null
                millis = end?.getLong("millis") ?: 0
                size = whole ?: countedSize()
            } catch (e: Exception) {
                input.close()
                throw e as? IOException ?: IOException("The file can't be opened", e)
            }
        }

        private fun partsOf(bytes: Long) = (bytes + DATA - 1) / DATA

        /** Every block was on the disk before the next one, so only the last ones can be wrong. The whole file would take long. */
        private fun countedSize(): Long {
            for (number in count - 1 downTo 1) {
                val block = get(number)?.takeIf { it.kind == Kind.DATA } ?: continue
                return (number - 1) * DATA + block.data.size
            }
            return 0
        }

        private class Block(val kind: Kind, val data: ByteArray)

        /** Null if it is wrong. */
        private fun get(number: Long): Block? {
            val closed = ByteArray(BLOCK)
            input.seek((number + 1) * BLOCK)
            input.readFully(closed)
            val plain = try {
                ByteBuffer.wrap(blocks.cipher(Cipher.DECRYPT_MODE, number).doFinal(closed))
            } catch (e: GeneralSecurityException) {
                return null
            }
            val kind = Kind.entries.getOrNull(plain.get().toInt()) ?: return null
            val length = plain.int
            if (length !in 0..DATA) return null
            return Block(kind, ByteArray(length).also { plain.get(it) })
        }

        private var lastNumber = -1L
        private var last = ByteArray(0)

        /** @return how much was read, or -1 at the end */
        fun readAt(position: Long, into: ByteArray, offset: Int = 0, length: Int = into.size): Int {
            if (position >= size) return -1
            val number = 1 + position / DATA
            if (number != lastNumber) {
                val block = get(number)
                if (block?.kind != Kind.DATA || block.data.size.toLong() != minOf(DATA.toLong(), size - (number - 1) * DATA)) throw IOException("Damaged")
                last = block.data
                lastNumber = number
            }
            val from = (position % DATA).toInt()
            val count = minOf(length, last.size - from)
            last.copyInto(into, offset, from, from + count)
            return count
        }

        fun readAll(onData: (ByteArray, Int) -> Unit) {
            val buffer = ByteArray(DATA)
            var position = 0L
            while (true) {
                val count = readAt(position, buffer)
                if (count < 0) return
                onData(buffer, count)
                position += count
            }
        }

        override fun close() = input.close()
    }

    class NoKeyException : IOException("The key belongs to another library")

    /**
     * [plain] as [sealed], which was read again and is the same. [plain] stays.
     * @throws IOException if not. Nothing is left of it then.
     */
    fun seal(plain: File, sealed: File, public: PublicKey, private: PrivateKey, meta: JSONObject) {
        val unfinished = File(sealed.path + UNFINISHED).apply { delete() }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            Writer(unfinished, public, meta).use { writer ->
                plain.inputStream().use { input ->
                    val buffer = ByteArray(DATA)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                        writer.write(buffer, 0, count)
                    }
                }
                writer.finish()
            }
            val written = digest.digest()
            val read = Reader(unfinished) { private }.use { reader ->
                if (!reader.isWhole) throw IOException("It is not whole")
                MessageDigest.getInstance("SHA-256").also { reader.readAll { data, count -> it.update(data, 0, count) } }.digest()
            }
            // The source once more: it may have been changed meanwhile
            if (!written.contentEquals(read) || !written.contentEquals(digestOf(plain))) throw IOException("It is not the same")
            if (!unfinished.renameTo(sealed)) throw IOException("It can't get its name")
            syncFolder(sealed.parentFile!!)
        } finally {
            unfinished.delete()
        }
    }

    /**
     * [from] closed with another key, in [to], which was read again and is the same. One that was cut off stays so.
     * @throws IOException if that is not possible. Nothing is left of [to] then.
     */
    fun closeAnew(from: File, to: File, keyOf: (String) -> PrivateKey?, public: PublicKey, private: PrivateKey) {
        try {
            Reader(from, keyOf = keyOf).use { old ->
                val digest = MessageDigest.getInstance("SHA-256")
                Writer(to, public, old.meta).use { writer ->
                    old.readAll { data, count ->
                        digest.update(data, 0, count)
                        writer.write(data, 0, count)
                    }
                    if (old.isWhole) writer.finish(old.millis) else writer.cutOff()
                }
                Reader(to) { private }.use { new ->
                    val read = MessageDigest.getInstance("SHA-256").also { new.readAll { data, count -> it.update(data, 0, count) } }.digest()
                    fun about(it: Reader) = listOf(it.meta.toString(), it.isWhole, it.size, it.millis)
                    if (about(old) != about(new) || !digest.digest().contentEquals(read)) throw IOException("It is not the same")
                }
            }
        } catch (e: Exception) {
            to.delete()
            throw e
        }
    }

    /** The other way of [seal]. A file that is there already is only replaced by the same. @throws IOException [sealed] stays then */
    fun unseal(sealed: File, plain: File, keyOf: (String) -> PrivateKey?) {
        val unfinished = File(plain.path + UNFINISHED).apply { delete() }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            Reader(sealed, keyOf = keyOf).use { reader ->
                if (!reader.isWhole) throw IOException("It is not whole")
                unfinished.outputStream().use { out ->
                    reader.readAll { data, count ->
                        digest.update(data, 0, count)
                        out.write(data, 0, count)
                    }
                    out.fd.sync()
                }
            }
            val wanted = digest.digest()
            if (!digestOf(unfinished).contentEquals(wanted)) throw IOException("It is not the same")
            if (plain.exists() && !digestOf(plain).contentEquals(wanted)) throw IOException("There is another file of this name")
            if (!unfinished.renameTo(plain)) throw IOException("It can't get its name")
            syncFolder(plain.parentFile!!)
        } finally {
            unfinished.delete()
        }
    }

    fun isSame(one: File, other: File) = digestOf(one).contentEquals(digestOf(other))

    private fun digestOf(file: File): ByteArray = MessageDigest.getInstance("SHA-256").also { digest ->
        file.inputStream().use { input ->
            val buffer = ByteArray(DATA)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
    }.digest()

    const val ENDING = ".sealed"
    const val UNFINISHED = ".part"
}
