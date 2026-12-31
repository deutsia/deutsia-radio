package com.opensource.i2pradio.ui.theme

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils

/** Every colour of the app. No screen names a value of its own. */
@Immutable
data class RadioColors(
    val mode: Mode,
    /** The background, also of sheets. */
    val page: Color,
    /** Cards, fields and what is not selected. */
    val panel: Color,
    /** Decoration only: too faint to carry a meaning. */
    val line: Color,
    val ink: Color,
    val ink2: Color,
    /** The radio on air, unless the station gives it a colour. */
    val body: Color,
    val on: Color,
    val on2: Color,
    /** The radio while no sound plays. */
    val off: Color,
    val offOn: Color,
    val offOn2: Color,
    val dial: Color,
    val knob: Color,
    /** The yellow of the dial handle. Only on ink, off or knob. */
    val mark: Color,
    /** Three plates, or none when plates have the station's colour. */
    val plates: List<PlateColors>,
    /** The radio takes the station's colour. */
    val fromStation: Boolean
) {
    val light get() = mode == Mode.LIGHT

    /** On the dial, the bars and the plates, which are light in every scheme. */
    val onDial get() = rgb(0x1D1D1D)

    /** Behind Tor and I2P. Green means nothing else in this app. */
    val safe get() = rgb(if (light) 0x1D6343 else 0x1F5A40)
    val onSafe get() = rgb(0xF5F0E6)
    val safeText get() = rgb(if (light) 0x1D6343 else 0x86CFA4)
    val bad get() = rgb(0xA82C18)
    val onBad get() = Color.White
    val badText get() = rgb(if (light) 0xA82C18 else 0xFF9D8A)

    /** On a blocked radio, which is dark in light mode too. */
    val offBad get() = rgb(0xFF9D8A)

    /** The outline of a blocked radio. */
    val badEdge get() = rgb(0xE8543C)
    val rec get() = rgb(0xC42F1C)
    val onRec get() = Color.White

    fun plate(station: StationColor): PlateColors =
        if (plates.isEmpty()) station.plate else plates[station.ordinal % plates.size]

    fun onAir(station: StationColor): OnAir =
        if (fromStation) {
            OnAir(
                body = station.deep,
                on = on,
                on2 = on.copy(alpha = 0.8f).compositeOver(station.deep),
                row = station.bright.copy(alpha = if (light) 0.24f else 0.17f).compositeOver(page),
                accent = if (light) station.deep else station.bright
            )
        } else {
            OnAir(body, on, on2, panel, ink)
        }

    companion object {
        /** [stationColors] is the setting "Radio takes the station's colour". It only exists in Cream. */
        fun of(scheme: Scheme, mode: Mode, stationColors: Boolean = true): RadioColors {
            val c = schemeTable.getValue(scheme to mode).map(::rgb)
            return RadioColors(
                mode, c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7], c[8], c[9], c[10], c[11], c[12], c[13],
                plates = schemePlates[scheme].orEmpty(),
                fromStation = scheme == Scheme.CREAM && stationColors
            )
        }

        /** Material You. The tones are those of the system's own palettes, which exist from Android 12. */
        @RequiresApi(Build.VERSION_CODES.S)
        fun fromWallpaper(context: Context, mode: Mode): RadioColors {
            fun tone(id: Int) = Color(ContextCompat.getColor(context, id))
            val roles = if (mode == Mode.LIGHT) dynamicLightColorScheme(context) else dynamicDarkColorScheme(context)
            val black = mode == Mode.BLACK
            return RadioColors(
                mode,
                page = if (black) Color.Black else roles.surface,
                panel = if (black) roles.surface else roles.surfaceContainerHigh,
                line = if (black) roles.surfaceContainerHigh else roles.outlineVariant,
                ink = roles.onSurface,
                ink2 = roles.onSurfaceVariant,
                body = tone(android.R.color.system_accent1_700),
                on = tone(android.R.color.system_accent1_100),
                on2 = tone(android.R.color.system_accent1_200),
                off = tone(android.R.color.system_neutral1_800).withTone(if (mode == Mode.LIGHT) 14.0 else 18.0),
                offOn = rgb(0xF1ECE4),
                offOn2 = rgb(0xBDB7AE),
                dial = tone(android.R.color.system_accent1_100),
                knob = tone(android.R.color.system_accent1_900),
                mark = tone(android.R.color.system_accent3_200),
                plates = listOf(
                    PlateColors(tone(android.R.color.system_accent1_200), tone(android.R.color.system_accent1_100)),
                    PlateColors(tone(android.R.color.system_accent2_200), tone(android.R.color.system_accent2_100)),
                    PlateColors(tone(android.R.color.system_accent3_200), tone(android.R.color.system_accent3_100))
                ),
                fromStation = false
            )
        }

        /** A Material tone is the lightness of CIE Lab. */
        private fun Color.withTone(tone: Double): Color {
            val lab = DoubleArray(3)
            ColorUtils.colorToLAB(toArgb(), lab)
            return Color(ColorUtils.LABToColor(tone, lab[1], lab[2]))
        }
    }
}

/** What a playing station changes: the radio, and its row in a list with an [accent] for "Playing". */
@Immutable
data class OnAir(val body: Color, val on: Color, val on2: Color, val row: Color, val accent: Color)

val LocalRadioColors = staticCompositionLocalOf<RadioColors> { error("Needs RadioTheme") }

/** For the few Material parts in use. The rest of the app reads [RadioColors]. */
internal fun RadioColors.material(): ColorScheme =
    (if (light) lightColorScheme() else darkColorScheme()).copy(
        primary = ink, onPrimary = page, primaryContainer = body, onPrimaryContainer = on, inversePrimary = page,
        secondary = ink, onSecondary = page, secondaryContainer = panel, onSecondaryContainer = ink,
        tertiary = mark, onTertiary = onDial, tertiaryContainer = panel, onTertiaryContainer = ink,
        background = page, onBackground = ink, surface = page, onSurface = ink,
        surfaceVariant = panel, onSurfaceVariant = ink2, surfaceTint = Color.Transparent,
        surfaceBright = page, surfaceDim = page,
        surfaceContainerLowest = page, surfaceContainerLow = page, surfaceContainer = page,
        surfaceContainerHigh = panel, surfaceContainerHighest = panel,
        inverseSurface = ink, inverseOnSurface = page,
        error = badText, onError = page, errorContainer = bad, onErrorContainer = onBad,
        outline = ink2, outlineVariant = line, scrim = Color.Black
    )
