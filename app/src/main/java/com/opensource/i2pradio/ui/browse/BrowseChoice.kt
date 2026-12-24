package com.opensource.i2pradio.ui.browse

import androidx.compose.runtime.Immutable
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.network
import com.opensource.i2pradio.data.radiobrowser.WebOrder
import com.opensource.i2pradio.data.radiobrowser.WebSearch
import com.opensource.i2pradio.data.radioregistry.RadioRegistryStation
import java.text.Collator
import java.util.Locale

/** Whose stations are listed. The directory for Tor and I2P is one, whichever of the two is chosen. */
enum class Networks(private val shown: Set<Network>) {
    ALL(Network.entries.toSet()), WEB(setOf(Network.WEB)), HIDDEN(setOf(Network.TOR, Network.I2P)),
    TOR(setOf(Network.TOR)), I2P(setOf(Network.I2P));

    val web get() = Network.WEB in shown
    val hidden get() = this != WEB
    operator fun contains(station: RadioStation) = station.network in shown
}

/** The directories that the user has not switched off. */
@Immutable
data class Switches(val web: Boolean = true, val hidden: Boolean = true) {
    val none get() = !web && !hidden
    val offers = when {
        web && hidden -> Networks.entries.toList()
        hidden -> listOf(Networks.HIDDEN, Networks.TOR, Networks.I2P)
        web -> listOf(Networks.WEB)
        else -> emptyList()
    }
    val widest get() = offers.firstOrNull() ?: Networks.ALL
}

/** What Browse shows. Everything on its screen changes this one choice. */
@Immutable
data class BrowseChoice(
    val query: String = "",
    val networks: Networks = Networks.ALL,
    /** ISO code of a country. Null for everywhere. */
    val place: String? = null,
    /** One of the genres that the app knows, or a tag of Radio Browser. */
    val genre: String? = null,
    /** As Radio Browser writes it. */
    val language: String? = null,
    val order: WebOrder = WebOrder.POPULAR
) {
    val words = query.trim()
    val searching get() = words.isNotEmpty()

    /** Apart from the words and the order. */
    val filtered get() = place != null || genre != null || language != null

    /** Without what a switched off directory would have to answer. */
    fun within(on: Switches) = copy(
        networks = if (networks in on.offers) networks else on.widest,
        place = place.takeIf { on.web }, language = language.takeIf { on.web }
    )

    /**
     * What Radio Browser is asked, one after the other. It cannot search for words in the name or the
     * genre or the place at once, so what has them in its name comes first.
     */
    fun questions(): List<WebSearch> {
        val all = WebSearch(tag = genre?.let(::tagOf), countryCode = place, language = language, order = order, limit = PAGE)
        if (!searching) return listOf(all)
        return listOfNotNull(
            all.copy(name = words),
            if (genre == null) all.copy(tag = words.lowercase()) else null,
            all.copy(city = words),
            if (place == null) all.copy(country = words) else null
        )
    }

    companion object {
        const val PAGE = 50
    }
}

/** A tag is found by a part of it. This part is the one that most stations have. */
private fun tagOf(genre: String) = when (val word = genre.lowercase()) {
    "hip hop" -> "hip"
    "lo-fi" -> "lofi"
    "sports" -> "sport"
    else -> word
}

private fun plain(genre: String) = genre.lowercase().filter { it.isLetterOrDigit() || it == '&' }

/** Also "hip" is a part of "worship". */
internal fun hasGenre(tags: String, genre: String) = tagOf(genre).let(::plain).let { part ->
    if (part == "hip") "hiphop" in plain(tags) else part in plain(tags)
}

/** A station of a directory. */
@Immutable
class Found(
    val station: RadioStation, val tags: String, val city: String = "",
    /** Whether the directory reached it the last time. Null if it does not say. */
    val online: Boolean? = null
) {
    val key: String = station.radioBrowserUuid ?: station.streamUrl
}

internal fun RadioRegistryStation.found() = Found(toRadioStation(), genre.orEmpty(), online = isOnline)

/** Those of the Tor and I2P directory that fit. The ones that can be heard come first, then by name. */
internal fun List<Found>.fitting(choice: BrowseChoice): List<Found> {
    val words = choice.words.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val collator = Collator.getInstance(Locale.getDefault())
    return filter { found ->
        val station = found.station
        station in choice.networks &&
            (choice.place == null || station.countryCode.equals(choice.place, ignoreCase = true)) &&
            (choice.genre == null || hasGenre(found.tags, choice.genre)) &&
            "${station.name} ${found.tags} ${station.country}".lowercase().let { text -> words.all { it in text } }
    }.sortedWith(compareByDescending<Found> { it.online == true }.thenBy(collator) { it.station.name.trim() })
}

/** What a search finds in the library, by name. */
internal fun List<RadioStation>.findIn(choice: BrowseChoice): List<RadioStation> {
    if (!choice.searching) return emptyList()
    val words = choice.words.lowercase().split(Regex("\\s+"))
    val collator = Collator.getInstance(Locale.getDefault())
    return filter { station ->
        station in choice.networks &&
            (choice.place == null || station.countryCode.equals(choice.place, ignoreCase = true)) &&
            (choice.genre == null || hasGenre(station.genre, choice.genre)) &&
            "${station.name} ${station.genre} ${station.country}".lowercase().let { text -> words.all { it in text } }
    }.sortedWith(compareBy(collator) { it.name.trim() })
}
