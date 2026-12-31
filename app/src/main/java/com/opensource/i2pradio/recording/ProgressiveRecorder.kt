package com.opensource.i2pradio.recording

import okhttp3.Response
import okhttp3.ResponseBody
import okio.ByteString
import java.io.EOFException

/** Records an ordinary stream: one response that goes on for as long as the station does. */
class ProgressiveRecorder(
    private var source: RecordingSource,
    private val session: RecordingSession,
    private val connection: RecordingConnection,
    private val output: RecordingOutput,
    private val retry: RecordingRetry
) : StreamReader {

    // How much of a file on demand was read. 0 for live streams.
    private var position = 0L
    /** Whether the server can send only the rest of it. */
    private var canResume = false
    private var length = -1L
    /** What the server says about the version of a stored file. Null for most live streams. */
    private var version: String? = null
    /** How it begins. */
    private var head = ByteString.EMPTY
    private var lastContentType: String? = null
    private var format = ""

    override val isOnDemand get() = position > 0 && canResume
    override val goesOnInSameFile get() = isOnDemand || RecordingFormat.canBeAppended(format)

    override fun follow(source: RecordingSource): Boolean {
        this.source = source
        return true
    }

    override fun read() {
        val headers = mutableMapOf("Icy-MetaData" to "0")
        if (isOnDemand) headers["Range"] = "bytes=$position-"
        val response = try {
            connection.open(source, source.url, headers)
        } catch (e: HttpStatusException) {
            if (e.code == RANGE_NOT_SATISFIABLE) position = 0
            throw e
        }
        response.use { copy(it) }
    }

    private fun copy(response: Response) {
        val body = response.body ?: throw EOFException()
        val isRest = isOnDemand && response.code == PARTIAL_CONTENT
        val isFile = body.contentLength() >= 0
        retry.connected()
        if (!isRest) {
            canResume = isFile && response.header("Accept-Ranges").equals("bytes", ignoreCase = true)
            // A live stream can have a length and always the same beginning too, and what is skipped of it is lost
            val isSame = position > 0 && version != null && versionOf(response) == version && body.contentLength() == length && headOf(body) == head
            if (isSame) body.source().skip(position) else {
                begin(response.header("Content-Type").orEmpty(), body)
                position = 0
                length = body.contentLength()
                version = versionOf(response)
                head = if (isFile) headOf(body) else ByteString.EMPTY
            }
        }

        val input = body.byteStream()
        val buffer = ByteArray(8192)
        while (!session.isInterrupted) {
            val count = input.read(buffer)
            if (count == -1) {
                // OkHttp has already failed if less than the announced length came.
                if (isFile || isStoredFile(response)) return
                throw EOFException()
            }
            output.write(buffer, count)
            retry.received()
            session.received()
            if (isFile || isRest) position += count
        }
    }

    /** Takes nothing from [body]. */
    private fun headOf(body: ResponseBody): ByteString = body.source().run {
        request(HEAD)
        buffer.snapshot(minOf(buffer.size, HEAD).toInt())
    }

    private fun begin(contentType: String, body: ResponseBody) {
        val before = lastContentType
        // The type alone proves nothing: some stations call their audio text, or even HTML.
        if (RecordingFormat.isText(contentType) && isWritten(body) ||
            before != null && RecordingFormat.isText(contentType) && !RecordingFormat.isText(before)
        ) {
            throw NoStreamException("A web page instead of the stream")
        }
        lastContentType = contentType
        format = RecordingFormat.choose(source.codecHint, contentType, source.url)
        output.begin(
            format,
            codecChanged = before != null &&
                RecordingFormat.fromContentType(before) != RecordingFormat.fromContentType(contentType)
        )
    }

    /**
     * Whether it is a web page, a message like "Stream offline", or nothing. All audio has a control
     * character or FF near its start, and text has neither. Takes nothing from [body].
     */
    private fun isWritten(body: ResponseBody): Boolean {
        val start = body.source().peek()
        var isBlank = true
        repeat(MAX_START) {
            if (!start.request(1)) return true
            val byte = start.readByte()
            if (byte in BLANKS) return@repeat
            if (isBlank && byte == '<'.code.toByte()) return true
            isBlank = false
            if (byte in 0..31 || byte == 0xFF.toByte()) return false
        }
        return true
    }

    /** Sent without a length, but by headers that make no sense for a live stream. */
    private fun isStoredFile(response: Response) = versionOf(response) != null

    private fun versionOf(response: Response): String? = response.header("ETag") ?: response.header("Last-Modified")

    private companion object {
        const val PARTIAL_CONTENT = 206
        const val RANGE_NOT_SATISFIABLE = 416
        const val MAX_START = 1000
        const val HEAD = 4096L
        /** White space and the byte order mark of UTF-8. */
        val BLANKS = " \t\r\n\uFEFF".toByteArray().toSet()
    }
}
