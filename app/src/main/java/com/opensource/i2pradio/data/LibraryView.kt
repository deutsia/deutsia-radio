package com.opensource.i2pradio.data

import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamRouter
import java.text.Collator
import java.util.Locale

enum class SortOrder {
    DEFAULT,         // Liked first, then presets, then by added time
    NAME,
    RECENTLY_PLAYED,
    GENRE,           // By genre, then by name
    CUSTOM,          // The order the user has made
    RANDOM           // The same until it is chosen again
}

/** Where a station is at home. A rule of the app may still send it another way. */
enum class Network { WEB, TOR, I2P }

val RadioStation.network: Network
    get() = when (StreamRouter.pinToNetwork(getProxyTypeEnum(), ProxySettings(), streamUrl).first) {
        ProxyType.TOR -> Network.TOR
        ProxyType.I2P -> Network.I2P
        ProxyType.CUSTOM, ProxyType.NONE -> Network.WEB
    }

/**
 * What the library shows, and in which order. The list on the screen, the dial and the skip
 * buttons all ask here, so that they cannot differ.
 */
data class LibraryView(
    val liked: Boolean = false,
    /** Empty for all. */
    val networks: Set<Network> = emptySet(),
    /** As they are written in the library. Empty for all. */
    val genres: Set<String> = emptySet(),
    val sort: SortOrder = SortOrder.DEFAULT,
    /** Another number is another random order. */
    val seed: Long = 0,
    val query: String = ""
) {
    /** Apart from the heart and the search, which have their own places on the screen. */
    val filters get() = networks.isNotEmpty() || genres.isNotEmpty()

    /** Only then a place in the list is a place in the user's order. */
    val whole get() = !liked && !filters && query.isBlank()

    fun withoutFilters() = copy(networks = emptySet(), genres = emptySet())

    /** Whether filters and search let [station] through, whatever its heart says. */
    private fun matcher(): (RadioStation) -> Boolean {
        val wantedGenres = genres.mapTo(HashSet(), ::genreKey)
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return { station ->
            (networks.isEmpty() || station.network in networks) &&
                (wantedGenres.isEmpty() || genreKey(station.genre) in wantedGenres) &&
                (words.isEmpty() || "${station.name} ${station.genre} ${station.country} ${station.countryCode}".lowercase()
                    .let { text -> words.all { it in text } })
        }
    }

    /** The stations that pass the filters and the search, in order. The heart is not looked at. */
    fun matching(stations: List<RadioStation>): List<RadioStation> = stations.filter(matcher()).sorted()

    fun of(stations: List<RadioStation>): List<RadioStation> =
        matching(stations).let { if (liked) it.filter(RadioStation::isLiked) else it }

    private fun List<RadioStation>.sorted(): List<RadioStation> = when (sort) {
        SortOrder.DEFAULT -> sortedWith(
            compareByDescending<RadioStation> { it.isLiked }.thenByDescending { it.isPreset }.thenBy { it.addedTimestamp }.thenBy { it.id }
        )
        SortOrder.NAME -> byWords { listOf(it.name) }
        SortOrder.GENRE -> byWords { listOf(it.genre, it.name) }
        SortOrder.RECENTLY_PLAYED -> sortedWith(compareByDescending<RadioStation> { it.lastPlayedAt }.thenBy { it.addedTimestamp }.thenBy { it.id })
        SortOrder.CUSTOM -> sortedWith(compareBy<RadioStation> { it.displayOrder }.thenBy { it.id })
        SortOrder.RANDOM -> sortedWith(compareBy<RadioStation> { shuffled(it.id) }.thenBy { it.id })
    }

    /** As the language of the app sorts: Ä beside A, and no difference between a and A. */
    private fun List<RadioStation>.byWords(words: (RadioStation) -> List<String>): List<RadioStation> {
        val collator = Collator.getInstance(Locale.getDefault())
        return map { station -> station to words(station).map { collator.getCollationKey(it.trim()) } }
            .sortedWith { (a, x), (b, y) ->
                x.indices.firstNotNullOfOrNull { i -> x[i].compareTo(y[i]).takeIf { it != 0 } } ?: a.id.compareTo(b.id)
            }.map { it.first }
    }

    /** Depends on nothing but the station, so one that comes or goes leaves the others in their order. */
    private fun shuffled(id: Long): Long {
        var x = (id + seed) * -0x61c8864680b583ebL
        x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
        x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
        return x xor (x ushr 31)
    }
}

/** "Jazz" and "jazz " are one genre. */
fun genreKey(genre: String): String = genre.trim().lowercase()
