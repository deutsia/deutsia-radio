package com.opensource.i2pradio.ui.theme

import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The contrasts of RadioColorsTest with the palette that this device has now. */
class WallpaperColorsTest {

    private fun contrast(a: Color, b: Color): Double {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    @Test
    fun thePaletteOfThisDeviceCanBeRead() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val problems = mutableListOf<String>()
        for (mode in Mode.entries) {
            val c = RadioColors.fromWallpaper(context, mode)
            fun check(least: Double, what: String, a: Color, b: Color) {
                if (contrast(a, b) < least) problems += "%s %s %.2f, needs %.2f".format(mode, what, contrast(a, b), least)
            }
            check(7.0, "ink on page", c.ink, c.page)
            check(7.0, "ink on panel", c.ink, c.panel)
            check(4.5, "ink2 on page", c.ink2, c.page)
            check(4.5, "ink2 on panel", c.ink2, c.panel)
            check(7.0, "on on body", c.on, c.body)
            check(4.5, "on2 on body", c.on2, c.body)
            check(7.0, "offOn on off", c.offOn, c.off)
            check(4.5, "offOn2 on off", c.offOn2, c.off)
            check(1.45, "body to off", c.body, c.off)
            check(4.5, "mark on the handle", c.mark, c.onDial)
            check(7.0, "onDial on dial", c.onDial, c.dial)
            check(7.0, "knob on dial", c.knob, c.dial)
            check(4.5, "safeText on page", c.safeText, c.page)
            check(4.5, "badText on page", c.badText, c.page)
            c.plates.forEach { check(4.5, "letters on a plate", c.onDial, it.ground) }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
