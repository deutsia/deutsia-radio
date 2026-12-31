package com.opensource.i2pradio.ui.parts

import androidx.compose.runtime.Immutable
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.ui.theme.StationColor
import java.text.BreakIterator
import java.util.Locale

enum class PlatePattern { WAVES, BARS, AERIAL, DISC, SCALE }

/** The drawn sign of a station: the same every time, without a network and without a logo. */
@Immutable
data class PlateLook(val letters: String, val color: StationColor, val pattern: PlatePattern) {
    companion object {
        fun of(station: RadioStation) = of(station.plateId, station.name)

        fun of(id: String, name: String): PlateLook {
            val hash = spread(id.hashCode())
            return PlateLook(plateLetters(name), color(hash), PlatePattern.entries[(hash ushr 16) % PlatePattern.entries.size])
        }

        /** Only the color of the plate, without the work on its letters. */
        fun colorOf(station: RadioStation) = color(spread(station.plateId.hashCode()))

        private fun color(hash: Int) = StationColor.entries[(hash and 0xFFFF) % StationColor.entries.size]
    }
}

/** A directory's station keeps its colour when it is saved, and one of the person's own when it is renamed. */
internal val RadioStation.plateId
    get() = radioBrowserUuid?.ifBlank { null } ?: if (id != 0L) id.toString() else streamUrl

/** Ids count up, and neighbours in a list should not look alike. The last step of MurmurHash3. */
private fun spread(value: Int): Int {
    var h = value
    h = (h xor (h ushr 16)) * -0x7a143595
    h = (h xor (h ushr 13)) * -0x3d4d51cb
    return h xor (h ushr 16)
}

private val FREQUENCY = Regex("""(?<![\d.,])(\d{2,3})[.,](\d)(?![\d.,])""")
private val BETWEEN_WORDS = Regex("""[^\p{L}\p{M}\p{N}\u200C\u200D]+""")

/**
 * One or two letters, or the frequency when the name has one: "Low Tide Radio" is Lt, "Hvalur" is
 * Hv, "Eyja 91.9" is 91.9. Scripts without small letters get the first letter alone, whole:
 * in Hindi and Burmese it can be several characters long.
 */
internal fun plateLetters(name: String): String {
    FREQUENCY.find(name)?.let {
        val (whole, tenth) = it.destructured
        if (whole.toInt() in 64..108) return "$whole.$tenth"
    }
    val words = name.split(BETWEEN_WORDS).filter { word -> word.any(Char::isLetterOrDigit) }
    val first = words.firstOrNull() ?: return ""
    val start = first.codePointAt(0)
    if (!hasCase(start) && !Character.isDigit(start)) return firstCluster(first)
    val second = words.getOrNull(1)?.takeIf { hasCase(it.codePointAt(0)) }
    val letters = if (second != null) firstCluster(first) + firstCluster(second) else first.take(2)
    return letters.replaceFirstChar { it.titlecase(Locale.ROOT) }.let { it.take(1) + it.drop(1).lowercase(Locale.ROOT) }
}

private fun hasCase(code: Int) = Character.isUpperCase(code) || Character.isLowerCase(code)

private fun firstCluster(word: String): String {
    val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
    breaks.setText(word)
    breaks.first()
    return word.substring(0, breaks.next().takeIf { it != BreakIterator.DONE } ?: word.length)
}
