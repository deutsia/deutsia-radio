package com.opensource.i2pradio.recording

import androidx.annotation.StringRes
import com.opensource.i2pradio.R
import com.opensource.i2pradio.net.BlockReason
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketTimeoutException

/** Why a recording ended or could not start, as a message for the user. */
data class RecordingError(@StringRes val messageId: Int, val detail: String? = null) {
    companion object {
        fun of(e: IOException): RecordingError = when (e) {
            is RouteBlockedException -> RecordingError(R.string.recording_error_proxy_blocked)
            is HttpStatusException -> RecordingError(R.string.recording_error_generic, e.message)
            is PlaylistException -> RecordingError(R.string.recording_error_hls_playlist)
            is SocketTimeoutException -> RecordingError(R.string.recording_error_connection_timeout)
            is ConnectException -> RecordingError(R.string.recording_error_connection_refused)
            is NoStreamException, is EOFException, is ProtocolException -> RecordingError(R.string.recording_error_connection_failed)
            else -> e.message?.let { RecordingError(R.string.recording_error_io, it) }
                ?: RecordingError(R.string.recording_error_connection_failed)
        }
    }
}

/** The required proxy is missing, so nothing was sent. */
class RouteBlockedException(val reason: BlockReason) : IOException("No permitted route")

class HttpStatusException(val code: Int) : IOException("HTTP $code") {
    /** The server is fine but won't give us this one. */
    val isRefusal: Boolean get() = code in 400..499
}

/** There is no stream at this address. The [message] is only for the log. */
class NoStreamException(message: String) : IOException(message)

/** The answer is not a playlist or manifest that can be recorded. */
class PlaylistException(message: String) : IOException(message)

/**
 * The file can't be created or written. Not an [IOException], so that it can't
 * be taken for a network problem: trying again would not help.
 */
class RecordingWriteException(val error: RecordingError, cause: Exception? = null) : RuntimeException(cause)
