package com.opensource.i2pradio.recording

import java.util.Locale

/** File formats of recordings, named by their file extension. */
object RecordingFormat {

    /**
     * Formats made of independent frames, where a player just goes on reading if
     * another connection's data follows. All others have a header that belongs to
     * one connection and would be broken by a second one in the same file.
     */
    fun canBeAppended(format: String): Boolean = format == "mp3" || format == "aac"

    /**
     * The Radio Browser codec hint is the most reliable signal, then the server's
     * Content-Type, then the URL.
     */
    fun choose(codecHint: String, contentType: String, url: String): String =
        fromCodecHint(codecHint) ?: fromContentType(contentType) ?: fromUrl(url)

    private fun fromUrl(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains(".ogg") || lower.contains("/ogg") || lower.contains("vorbis") -> "ogg"
            lower.contains(".opus") || lower.contains("/opus") -> "opus"
            lower.contains(".aac") || lower.contains("/aac") -> "aac"
            lower.contains(".flac") || lower.contains("/flac") -> "flac"
            lower.contains(".m4a") -> "m4a"
            else -> "mp3"
        }
    }

    /**
     * Null if the hint is missing or ambiguous. Containers with video are kept as
     * what they are (.ts for MPEG-TS, .mp4 for MP4) so that the file is playable.
     */
    private fun fromCodecHint(codecHint: String): String? {
        val upper = codecHint.uppercase()
        // UNKNOWN, also as in "UNKNOWN,H.264": Radio Browser doesn't trust its own probe.
        if (upper.isBlank() || upper.startsWith("UNKNOWN")) return null
        if (upper.contains("H.264") || upper.contains("H264") ||
            upper.contains("HEVC") || upper.contains("H.265")
        ) {
            return if (upper.startsWith("MP4")) "mp4" else "ts"
        }
        return when (upper.substringBefore(',').trim()) {
            "MP3" -> "mp3"
            "AAC", "AAC+" -> "aac"
            "OGG" -> "ogg"
            "FLAC" -> "flac"
            "MP4" -> "m4a"
            else -> null
        }
    }

    /** Null for unrecognised values. */
    fun fromContentType(contentType: String): String? =
        when (contentType.substringBefore(';').trim().lowercase()) {
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/aac", "audio/aacp" -> "aac"
            "audio/ogg", "application/ogg" -> "ogg"
            "audio/opus" -> "opus"
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
            "audio/webm" -> "webm"
            "video/mp4" -> "mp4"
            "video/mp2t" -> "ts"
            else -> null
        }

    /** What a file with this ending has, null if no recording has it. In a folder that the user chose, Android picks the ending. */
    fun fromEnding(ending: String): String? = when (val format = ending.lowercase(Locale.ROOT)) {
        "mp3", "aac", "ogg", "opus", "flac", "m4a", "webm", "ts", "mp4" -> format
        "mpga" -> "mp3"
        "adts" -> "aac"
        "oga" -> "ogg"
        "weba" -> "webm"
        "m2ts" -> "ts"
        else -> null
    }

    /** For one without an ending: Android knows none for Opus and WebM. */
    fun fromHead(head: ByteArray): String = when {
        String(head, Charsets.ISO_8859_1).startsWith("OggS") -> "opus"
        String(head, Charsets.ISO_8859_1).startsWith("\u001aEß£") -> "webm"
        else -> "mp3"
    }

    /** Something to read, e.g. an error message or the login page of a hotel network. */
    fun isText(contentType: String): Boolean {
        val type = contentType.substringBefore(';').trim().lowercase()
        return type.startsWith("text/") || type == "application/json" || type == "application/xhtml+xml"
    }

    fun mimeType(format: String): String = when (format) {
        "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"
        "aac" -> "audio/aac"
        "flac" -> "audio/flac"
        "m4a" -> "audio/mp4"
        "mp4" -> "video/mp4"
        "ts" -> "video/mp2t"
        "webm" -> "audio/webm"
        else -> "audio/mpeg"
    }
}
