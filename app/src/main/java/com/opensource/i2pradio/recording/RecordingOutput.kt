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
    val stream: OutputStream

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
    private val onFirstByte: () -> Unit = {}
) {
    private var format = ""
    private var segmented = false
    private var file: RecordingFile? = null
    private var bytes = 0L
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
            (file ?: createFile()).stream.write(data, 0, length)
        } catch (e: IOException) {
            throw RecordingWriteException(RecordingError(R.string.recording_error_io, e.message ?: e.javaClass.simpleName), e)
        }
        bytes += length
    }

    private fun createFile(): RecordingFile {
        val name = if (filesCreated == 0) baseName else "${baseName}_part${filesCreated + 1}"
        return store.create(name, format, segmented).also {
            file = it
            if (++filesCreated == 1) onFirstByte()
        }
    }

    /** Finish the current file. Nothing is lost if there is none. */
    fun closeFile() {
        val closing = file ?: return
        val size = bytes
        file = null
        bytes = 0
        try {
            closing.stream.close()
        } catch (e: IOException) {
            // The disk is full. What was written before is still good.
            android.util.Log.w("RecordingOutput", "Error closing a recording: ${e.javaClass.simpleName}")
        }
        if (size >= MIN_BYTES) savedFiles += SavedRecording(closing.keep(), size) else closing.discard()
    }

    private companion object {
        /** Less than this is not even a tenth of a second. */
        const val MIN_BYTES = 1024L
    }
}
