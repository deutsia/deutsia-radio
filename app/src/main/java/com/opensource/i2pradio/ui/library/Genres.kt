package com.opensource.i2pradio.ui.library

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.genreKey
import java.text.Collator
import java.util.Locale

/** The genres that the app knows in every language. The library keeps what was written on the station. */
private val KNOWN = mapOf(
    "Alternative" to R.string.genre_alternative, "Ambient" to R.string.genre_ambient, "Blues" to R.string.genre_blues,
    "Christian" to R.string.genre_christian, "Classical" to R.string.genre_classical, "Comedy" to R.string.genre_comedy,
    "Country" to R.string.genre_country, "Dance" to R.string.genre_dance, "EDM" to R.string.genre_edm,
    "Electronic" to R.string.genre_electronic, "Folk" to R.string.genre_folk, "Funk" to R.string.genre_funk,
    "Gospel" to R.string.genre_gospel, "Hip Hop" to R.string.genre_hip_hop, "Indie" to R.string.genre_indie,
    "Jazz" to R.string.genre_jazz, "K-Pop" to R.string.genre_k_pop, "Latin" to R.string.genre_latin,
    "Lo-Fi" to R.string.genre_lo_fi, "Metal" to R.string.genre_metal, "News" to R.string.genre_news,
    "Oldies" to R.string.genre_oldies, "Pop" to R.string.genre_pop, "Punk" to R.string.genre_punk,
    "R&B" to R.string.genre_r_and_b, "Reggae" to R.string.genre_reggae, "Rock" to R.string.genre_rock,
    "Soul" to R.string.genre_soul, "Sports" to R.string.genre_sports, "Talk" to R.string.genre_talk,
    "World" to R.string.genre_world, "Other" to R.string.genre_other
)

private val BY_KEY = KNOWN.mapKeys { genreKey(it.key) }

/** Those that can be asked for in a directory. */
internal val KNOWN_GENRES: Set<String> = KNOWN.keys - "Other"

/** What a station without a genre has. */
const val OTHER = "Other"

/** One genre as it is shown. In a German app "Folk" and "folk" are one, and so are "News" and "Nachrichten". */
@Immutable
data class Genre(val name: String, val written: Set<String>, val stations: Int) {
    val isOther get() = written.any { genreKey(it) == "other" }
}

internal fun Resources.genreName(written: String): String = BY_KEY[genreKey(written)]?.let(::getString) ?: written.trim()

/** What is written on a station for a genre that is called [shown] here. The known ones are the same in every language. */
internal fun Resources.genreToWrite(shown: String): String =
    KNOWN.entries.firstOrNull { getString(it.value).equals(shown.trim(), ignoreCase = true) }?.key ?: shown.trim()

/** By name. [counts] says how many stations have a genre, as it is written there. */
private fun Resources.genres(counts: Map<String, Int>): List<Genre> = counts.keys.filter { it.isNotBlank() }
    .groupBy { genreName(it).lowercase() }.values
    .map { same -> Genre(genreName(same.maxBy { counts.getValue(it) }), same.toSet(), same.sumOf { counts.getValue(it) }) }
    .byName()

private fun List<Genre>.byName(): List<Genre> = Collator.getInstance(Locale.getDefault()).let { words -> sortedWith { a, b -> words.compare(a.name, b.name) } }

@Composable
private fun resources(): Resources = LocalContext.current.resources

@Composable
fun genresOf(counts: Map<String, Int>): List<Genre> {
    val resources = resources()
    return remember(counts, LocalConfiguration.current) { resources.genres(counts) }
}

/** The genres to choose from for a station: the known ones and those of the library. */
@Composable
fun genresToPick(counts: Map<String, Int>): List<String> {
    val resources = resources()
    return remember(counts, LocalConfiguration.current) {
        val own = resources.genres(counts).map { it.name }
        val known = KNOWN.values.map(resources::getString)
        (known + own).distinctBy { it.lowercase() }.map { Genre(it, emptySet(), 0) }.byName().map { it.name }
    }
}

/** What stands on a chip that takes these genres away again. */
@Composable
fun genreNames(written: Set<String>): List<String> {
    val resources = resources()
    return remember(written, LocalConfiguration.current) {
        written.map { resources.genreName(it) }.distinctBy { it.lowercase() }.sorted()
    }
}
