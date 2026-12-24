package com.opensource.i2pradio.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.opensource.i2pradio.ui.theme.Mode.BLACK
import com.opensource.i2pradio.ui.theme.Mode.DARK
import com.opensource.i2pradio.ui.theme.Mode.LIGHT
import com.opensource.i2pradio.ui.theme.Scheme.BLUE
import com.opensource.i2pradio.ui.theme.Scheme.CREAM
import com.opensource.i2pradio.ui.theme.Scheme.GREEN
import com.opensource.i2pradio.ui.theme.Scheme.ORANGE
import com.opensource.i2pradio.ui.theme.Scheme.PEACH
import com.opensource.i2pradio.ui.theme.Scheme.PURPLE

/*
 * The colour tables of the design, printed from its tokens.py. RadioColorsTest measures the
 * contrast of every pair, so a changed value that nobody can read fails there.
 */

/** [key] is what the settings store. Cream was called Greyscale before. */
enum class Scheme(val key: String) {
    CREAM("classic"), BLUE("blue"), PEACH("peach"), GREEN("green"), PURPLE("purple"), ORANGE("orange");

    companion object {
        /** Old versions stored names that are gone. They showed purple for them. */
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: PURPLE
    }
}

/** Black is dark with a page that is switched off on OLED screens. */
enum class Mode { LIGHT, DARK, BLACK }

internal fun rgb(value: Long) = Color(0xFF000000 or value)

/** A drawn plate: its background and the pattern on it. */
@Immutable
data class PlateColors(val ground: Color, val pattern: Color)

/**
 * The colour a station gives the radio in Cream. No pure red or green, which mean a recording
 * and a hidden route. [deep] is the radio, [bright] the plate and [pale] the pattern on it.
 */
enum class StationColor(deep: Long, bright: Long, pale: Long) {
    TIDE(0x164A66, 0x62B1D6, 0x8ECBE8),
    ULTRAMARINE(0x2C3A99, 0x93A3F2, 0xB5C0F8),
    PLUM(0x5A2C62, 0xC793D2, 0xDBB3E3),
    BERRY(0x85274F, 0xEE8FB4, 0xF6B2CC),
    COPPER(0x7A3914, 0xEF9D66, 0xF7BB91),
    OCHRE(0x6B4A08, 0xE8B93C, 0xF2CE6C),
    TEAL(0x0D5659, 0x5CBFBC, 0x8AD5D2),
    SLATE(0x3F4A57, 0xA3B3C2, 0xBFCCD8);

    val deep = rgb(deep)
    val bright = rgb(bright)
    val plate = PlateColors(this.bright, rgb(pale))
}

/** page, panel, line, ink, ink2, body, on, on2, off, offOn, offOn2, dial, knob, mark */
internal val schemeTable: Map<Pair<Scheme, Mode>, LongArray> = mapOf(
    CREAM to LIGHT to longArrayOf(0xF5F0E6, 0xE9E1CF, 0xD5CAB4, 0x1D1D1D, 0x5A5347, 0x1D1D1D, 0xF5F0E6, 0xBFB6A5, 0x1D1D1D, 0xF5F0E6, 0xBFB6A5, 0xF5F0E6, 0x1D1D1D, 0xF2B61F),
    CREAM to DARK to longArrayOf(0x141311, 0x26231F, 0x3A362F, 0xF1EADB, 0xB0A797, 0x2D2A25, 0xF1EADB, 0xBCB3A2, 0x2D2A25, 0xF1EADB, 0xBCB3A2, 0xECE4D4, 0x1D1D1D, 0xF2B61F),
    CREAM to BLACK to longArrayOf(0x000000, 0x171717, 0x2E2E2E, 0xF1EADB, 0xB0A797, 0x22201C, 0xF1EADB, 0xBCB3A2, 0x22201C, 0xF1EADB, 0xBCB3A2, 0xD8D0C0, 0x1D1D1D, 0xF2B61F),
    BLUE to LIGHT to longArrayOf(0xE9EFF4, 0xD4DFE8, 0xBCCBD7, 0x14222E, 0x475866, 0x1A4F80, 0xE9EFF4, 0xC0D3E4, 0x22262A, 0xF1ECE4, 0xBDB7AE, 0xE9EFF4, 0x17324A, 0xFFB74A),
    BLUE to DARK to longArrayOf(0x0D141A, 0x1B2731, 0x2E3D4A, 0xE2EAF1, 0x9FB0BE, 0x1B5487, 0xF1F6FA, 0xCBDBE9, 0x2C3135, 0xF1ECE4, 0xBDB7AE, 0xDDE6EE, 0x17324A, 0xFFB74A),
    BLUE to BLACK to longArrayOf(0x000000, 0x0D141A, 0x1B2731, 0xE2EAF1, 0x9FB0BE, 0x1B5487, 0xF1F6FA, 0xCBDBE9, 0x2C3135, 0xF1ECE4, 0xBDB7AE, 0xDDE6EE, 0x17324A, 0xFFB74A),
    PEACH to LIGHT to longArrayOf(0xFBECE4, 0xF3D9CB, 0xE2BFAD, 0x33190F, 0x74503F, 0xF0AE95, 0x2C140B, 0x5A2F1E, 0x2A2422, 0xF1ECE4, 0xBDB7AE, 0xFBECE4, 0x5A2618, 0xFF9D7A),
    PEACH to DARK to longArrayOf(0x1A110D, 0x30211A, 0x48342B, 0xF7E4DA, 0xC7A798, 0xE3A18A, 0x2C140B, 0x54291A, 0x38302D, 0xF1ECE4, 0xBDB7AE, 0xF1DFD5, 0x5A2618, 0xFF9D7A),
    PEACH to BLACK to longArrayOf(0x000000, 0x1A110D, 0x30211A, 0xF7E4DA, 0xC7A798, 0xE3A18A, 0x2C140B, 0x54291A, 0x38302D, 0xF1ECE4, 0xBDB7AE, 0xF1DFD5, 0x5A2618, 0xFF9D7A),
    GREEN to LIGHT to longArrayOf(0xEDF2E6, 0xDAE4CD, 0xC1CFB1, 0x1A2414, 0x4D5C42, 0xC3CD5C, 0x1A2008, 0x424B16, 0x23261F, 0xF1ECE4, 0xBDB7AE, 0xF4F6E6, 0x24391F, 0xD8E04A),
    GREEN to DARK to longArrayOf(0x0F140C, 0x1F281A, 0x333F2C, 0xE6EDDD, 0xA5B39A, 0xB9C454, 0x1A2008, 0x3F4814, 0x2F332A, 0xF1ECE4, 0xBDB7AE, 0xEEF0DC, 0x24391F, 0xD8E04A),
    GREEN to BLACK to longArrayOf(0x000000, 0x0F140C, 0x1F281A, 0xE6EDDD, 0xA5B39A, 0xB9C454, 0x1A2008, 0x3F4814, 0x2F332A, 0xF1ECE4, 0xBDB7AE, 0xEEF0DC, 0x24391F, 0xD8E04A),
    PURPLE to LIGHT to longArrayOf(0xF2EDF5, 0xE2D8E8, 0xCDBED6, 0x241A2C, 0x5F5068, 0x663B8C, 0xF2EDF5, 0xD9C9E4, 0x27242A, 0xF1ECE4, 0xBDB7AE, 0xF2EDF5, 0x3A2549, 0xF0A6D8),
    PURPLE to DARK to longArrayOf(0x141017, 0x261E2C, 0x3C3144, 0xEBE2F0, 0xB0A0BA, 0x643A8A, 0xF2EDF5, 0xDCCDE7, 0x332F37, 0xF1ECE4, 0xBDB7AE, 0xE6DEEB, 0x3A2549, 0xF0A6D8),
    PURPLE to BLACK to longArrayOf(0x000000, 0x141017, 0x261E2C, 0xEBE2F0, 0xB0A0BA, 0x643A8A, 0xF2EDF5, 0xDCCDE7, 0x332F37, 0xF1ECE4, 0xBDB7AE, 0xE6DEEB, 0x3A2549, 0xF0A6D8),
    ORANGE to LIGHT to longArrayOf(0xF8EFE1, 0xEFDCBD, 0xDDC398, 0x2A1B0C, 0x695137, 0xF0902F, 0x231405, 0x4F2B08, 0x28241F, 0xF1ECE4, 0xBDB7AE, 0xF8EFE1, 0x2A1B0C, 0xFF8A2A),
    ORANGE to DARK to longArrayOf(0x17110A, 0x2B2116, 0x433525, 0xF3E6D3, 0xBDA88D, 0xEC9034, 0x231405, 0x482606, 0x36302A, 0xF1ECE4, 0xBDB7AE, 0xEEE2CF, 0x2A1B0C, 0xFF8A2A),
    ORANGE to BLACK to longArrayOf(0x000000, 0x17110A, 0x2B2116, 0xF3E6D3, 0xBDA88D, 0xEC9034, 0x231405, 0x482606, 0x36302A, 0xF1ECE4, 0xBDB7AE, 0xEEE2CF, 0x2A1B0C, 0xFF8A2A)
)

/** Outside Cream a plate has one of three tones of the scheme. */
internal val schemePlates: Map<Scheme, List<PlateColors>> = mapOf(
    BLUE to listOf(plate(0x8FBFE6, 0xB4D6F1), plate(0xA9B8D6, 0xC6D1E6), plate(0x7FCBD0, 0xA9DEE1)),
    PEACH to listOf(plate(0xFBDCCD, 0xF2B79F), plate(0xF7D3CF, 0xE8A7A4), plate(0xF6E0C4, 0xECC296)),
    GREEN to listOf(plate(0xE8EFB6, 0xBFCB58), plate(0xD9E8C8, 0xA8C48A), plate(0xF1E8B0, 0xD9C664)),
    PURPLE to listOf(plate(0xC9A4E0, 0xDEC5ED), plate(0xE0A3CD, 0xEEC5E1), plate(0xAEB0E6, 0xCBCCF1)),
    ORANGE to listOf(plate(0xFFDCAB, 0xF3B05C), plate(0xF6E3A8, 0xE0BF55), plate(0xFBD3BD, 0xEA9F78))
)

private fun plate(ground: Long, pattern: Long) = PlateColors(rgb(ground), rgb(pattern))
