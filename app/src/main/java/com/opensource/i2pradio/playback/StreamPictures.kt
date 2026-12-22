package com.opensource.i2pradio.playback

/** Where the picture of a song comes from. */
sealed class PictureSource {
    /** It came with the sound. Nothing has to be requested. */
    class Embedded(val bytes: ByteArray) : PictureSource() {
        // The same picture is often sent again and again.
        override fun equals(other: Any?) = other is Embedded && bytes.contentEquals(other.bytes)
        override fun hashCode() = bytes.contentHashCode()
    }

    /**
     * An address in the metadata of the stream. With the number of the song, because
     * many stations have one address for the picture of whatever is playing.
     */
    data class Linked(val url: String, val song: Int) : PictureSource() {
        // The generated version would print the address, which can be of a Tor or I2P station.
        override fun toString() = "Linked($song)"
    }
}

/**
 * Collects what a stream says about pictures, and forgets it when the song changes.
 * The player itself keeps the last picture for ever. Not thread-safe.
 */
class StreamPictures {
    private var title: String? = null
    private var song = 0
    private var embedded: PictureSource.Embedded? = null
    private var link: String? = null

    /** One piece of metadata. Every part of it can be missing. */
    fun add(newTitle: String?, picture: ByteArray?, url: String?) {
        // As for the title on the screen, an empty one changes nothing.
        val trimmed = newTitle?.trim()?.ifEmpty { null }
        if (trimmed != null && trimmed != title) {
            // What came before the first title belongs to the song that was playing.
            if (title != null) {
                song++
                embedded = null
                link = null
            }
            title = trimmed
        }
        if (picture != null && picture.isNotEmpty()) embedded = PictureSource.Embedded(picture)
        url?.trim()?.ifEmpty { null }?.let { link = it }
    }

    /** What to show for the current song. [allowsLink]: whether an address may be used. */
    fun current(allowsLink: (String) -> Boolean): PictureSource? =
        embedded ?: link?.takeIf(allowsLink)?.let { PictureSource.Linked(it, song) }

    fun clear() {
        title = null
        song++
        embedded = null
        link = null
    }
}
