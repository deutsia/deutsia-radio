package com.opensource.i2pradio.playback

/** The one line a station sends about its song, as artist and title. */
object SongTitle {
    private val DELIMITERS = listOf(" - ", " – ", " — ", " | ", " / ", " • ", " : ")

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
