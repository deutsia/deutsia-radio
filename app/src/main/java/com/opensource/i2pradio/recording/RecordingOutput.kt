package com.opensource.i2pradio.recording

import com.opensource.i2pradio.R
import java.io.IOException
import java.io.OutputStream

/** Where recordings are kept. */
interface RecordingStore {
    /**
     * Never opens a file that exists already.
     * @param segmented made from the pieces of an HLS or DASH stream
     */
    @Throws(IOException::class, RecordingWriteException::class)
    fun create(name: String, format: String, segmented: Boolean): RecordingFile
}

interface RecordingFile {
    /** [RecordingOutput] buffers it, unless [isBuffered]. */
    val stream: OutputStream
    val isBuffered: Boolean get() = false

    /** How much of it is there, after [written] bytes went into the [stream]. */
    fun sizeOf(written: Long): Long = written

    /** Make the closed file visible to the user. Returns its path or name. */
    fun keep(): String

    fun discard()
}

data class SavedRecording(val path: String, val bytes: Long)

/**
 * The files of one recording. Usually one: another is started only when the new
 * data can't follow what is already there, see [RecordingFormat.canBeAppended].
 *
 * A file is created with its first byte, so a recording that never connects
 * leaves nothing behind.
 */
class RecordingOutput(
    private val baseName: String,
    private val store: RecordingStore,
    private val bufferBytes: Int = 64 * 1024,
    private val onFirstByte: () -> Unit = {},
    /** Something arrived. It may stay in the buffer for a while. */
    private val onData: () -> Unit = {}
) {
    private var format = ""
    private var segmented = false
    private var file: OpenFile? = null
    private var filesCreated = 0
    private val savedFiles = mutableListOf<SavedRecording>()

    /** The finished files. Those with next to nothing in them are deleted. */
    val saved: List<SavedRecording> get() = savedFiles

    /**
     * What is written next comes from a new connection and has this [format].
     * @param codecChanged the server says it is not the same as before
     */
    fun begin(format: String, segmented: Boolean = false, codecChanged: Boolean = false) {
        val fits = format == this.format && segmented == this.segmented && !codecChanged
        if (!fits || !RecordingFormat.canBeAppended(format)) closeFile()
        this.format = format
        this.segmented = segmented
    }

    fun write(data: ByteArray, length: Int = data.size) {
        if (length == 0) return
        try {
            (file ?: createFile()).buffer.write(data, 0, length)
        } catch (e: IOException) {
            throw writeError(e)
        }
        onData()
    }

    private fun writeError(e: IOException) =
        RecordingWriteException(RecordingError(R.string.recording_error_io, e.message ?: e.javaClass.simpleName), e)

    private fun createFile(): OpenFile {
        val name = if (filesCreated == 0) baseName else "${baseName}_part${filesCreated + 1}"
        return OpenFile(store.create(name, format, segmented), bufferBytes).also {
            file = it
            if (++filesCreated == 1) onFirstByte()
        }
    }

    /**
     * Finish the current file, if there is one.
     * @throws RecordingWriteException if its end could not be written. What was
     *   written before is still good, and kept.
     */
    fun closeFile() {
        val closing = file ?: return
        file = null
        val error = try {
            closing.buffer.close()
            null
        } catch (e: IOException) {
            e
        }
        val size = closing.file.sizeOf(closing.written.count)
        if (size >= MIN_BYTES) savedFiles += SavedRecording(closing.file.keep(), size) else closing.file.discard()
        if (error != null) throw writeError(error)
    }

    private class OpenFile(val file: RecordingFile, bufferBytes: Int) {
        val written = CountingStream(file.stream)
        val buffer: OutputStream = if (file.isBuffered) written else written.buffered(bufferBytes)
    }

    /** Knows what has really left the buffer. */
    private class CountingStream(private val target: OutputStream) : OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            target.write(b, off, len)
            count += len
        }

        override fun flush() = target.flush()
        override fun close() = target.close()
    }

    internal companion object {
        /** Less than this is not even a tenth of a second. */
        const val MIN_BYTES = 1024L
    }
}
