package com.opensource.i2pradio.playback

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyInfo

/** The one line a station sends about its song, as artist and title. */
object SongTitle {
    private val DELIMITERS = listOf(" - ", " – ", " — ", " | ", " / ", " • ", " : ")

    /** The lines in what the player found in a stream. A station may send empty ones between its songs. */
    @OptIn(UnstableApi::class)
    fun linesOf(metadata: Metadata): List<String> =
        (0 until metadata.length()).mapNotNull { (metadata.get(it) as? IcyInfo)?.title?.trim()?.ifEmpty { null } }

    /** The artist is null if [line] names none. Some stations then still send the dash: `- "Song"`. */
    fun split(line: String): Pair<String?, String> {
        for (delimiter in DELIMITERS) {
            val index = line.indexOf(delimiter)
            if (index <= 0) continue
            val artist = line.substring(0, index).trim()
            val title = line.substring(index + delimiter.length).trim()
            if (artist.isNotEmpty() && title.isNotEmpty()) return artist to title
        }
        return null to line.trim().removePrefix("- ").trim().ifEmpty { line }
    }
}
