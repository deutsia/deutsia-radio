package com.opensource.i2pradio.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** check() of the design's tokens.py, for every scheme in light, dark and black. */
class RadioColorsTest {

    private val problems = mutableListOf<String>()

    private fun atLeast(least: Double, what: String, a: Color, b: Color) {
        val light = maxOf(a.luminance(), b.luminance())
        val dark = minOf(a.luminance(), b.luminance())
        val contrast = (light + 0.05) / (dark + 0.05)
        if (contrast < least) problems += "%s: %.2f, needs %.2f".format(what, contrast, least)
    }

    private fun checkRoles(c: RadioColors, name: String) {
        atLeast(7.0, "$name ink on page", c.ink, c.page)
        atLeast(7.0, "$name ink on panel", c.ink, c.panel)
        atLeast(4.5, "$name ink2 on page", c.ink2, c.page)
        atLeast(4.5, "$name ink2 on panel", c.ink2, c.panel)
        atLeast(7.0, "$name on on body", c.on, c.body)
        atLeast(4.5, "$name on2 on body", c.on2, c.body)
        atLeast(7.0, "$name offOn on off", c.offOn, c.off)
        atLeast(4.5, "$name offOn2 on off", c.offOn2, c.off)
        atLeast(4.5, "$name offBad on a box on off", c.offBad, c.offOn.copy(alpha = 0.1f).compositeOver(c.off))
        atLeast(4.5, "$name mark on the handle", c.mark, c.onDial)
        atLeast(7.0, "$name onDial on dial", c.onDial, c.dial)
        atLeast(7.0, "$name knob on dial", c.knob, c.dial)
        atLeast(4.5, "$name safeText on page", c.safeText, c.page)
        atLeast(4.5, "$name onSafe on safe", c.onSafe, c.safe)
        atLeast(4.5, "$name onBad on bad", c.onBad, c.bad)
        atLeast(4.5, "$name onRec on rec", c.onRec, c.rec)
        atLeast(4.5, "$name badText on page", c.badText, c.page)
    }

    private fun forAll(check: (RadioColors, String) -> Unit) {
        for (scheme in Scheme.entries) for (mode in Mode.entries) check(RadioColors.of(scheme, mode), "$scheme $mode")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun everythingCanBeRead() = forAll(::checkRoles)

    @Test
    fun aSchemesRadioAndPlatesCanBeToldApartAndRead() = forAll { c, name ->
        if (c.fromStation) return@forAll
        atLeast(1.45, "$name on air to off air", c.body, c.off)
        assertEquals(3, c.plates.size)
        c.plates.forEach { atLeast(4.5, "$name letters on a plate", c.onDial, it.ground) }
        val row = c.onAir(StationColor.TIDE)
        atLeast(4.5, "$name accent on playing row", row.accent, row.row)
    }

    @Test
    fun everyStationColourCanBeRead() = forAll { c, name ->
        if (!c.fromStation) return@forAll
        for (station in StationColor.entries) {
            val onAir = c.onAir(station)
            atLeast(1.1, "$name $station to off air", onAir.body, c.off)
            atLeast(6.7, "$name on on $station", onAir.on, onAir.body)
            atLeast(4.5, "$name on2 on $station", onAir.on2, onAir.body)
            atLeast(4.5, "$name letters on the plate of $station", c.onDial, c.plate(station).ground)
            atLeast(7.0, "$name ink on the row of $station", c.ink, onAir.row)
            atLeast(4.5, "$name ink2 on the row of $station", c.ink2, onAir.row)
            atLeast(4.5, "$name accent on the row of $station", onAir.accent, onAir.row)
        }
    }

    @Test
    fun aStationColoursTheRadioOnlyInCreamAndOnlyIfWanted() {
        assertEquals(StationColor.PLUM.deep, RadioColors.of(Scheme.CREAM, Mode.LIGHT).onAir(StationColor.PLUM).body)
        val plain = RadioColors.of(Scheme.CREAM, Mode.LIGHT, stationColors = false)
        assertEquals(plain.body, plain.onAir(StationColor.PLUM).body)
        val blue = RadioColors.of(Scheme.BLUE, Mode.LIGHT)
        assertEquals(blue.body, blue.onAir(StationColor.PLUM).body)
    }

    @Test
    fun theStoredSchemeIsKept() {
        assertEquals(
            listOf("classic", "blue", "peach", "green", "purple", "orange"),
            Scheme.entries.map { it.key }
        )
        assertEquals(Scheme.CREAM, Scheme.of("classic"))
        assertEquals(Scheme.PURPLE, Scheme.of(null))
    }
}
