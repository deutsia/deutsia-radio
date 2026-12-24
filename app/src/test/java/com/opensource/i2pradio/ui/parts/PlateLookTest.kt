package com.opensource.i2pradio.ui.parts

import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.encrypts
import com.opensource.i2pradio.ui.theme.StationColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateLookTest {

    @Test
    fun letters() {
        val expected = mapOf(
            "Low Tide Radio" to "Lt", "Hvalur" to "Hv", "WKLM The Basement" to "Wt", "(Radio) X" to "Rx",
            "Радио Маяк" to "Рм", "ísland" to "Ís", "A" to "A", "" to "", "!!!" to "",
            "Eyja 91.9" to "91.9", "FM 104,9" to "104.9", "Version 1.2.3" to "Vv", "Mix 24.7" to "Mi",
            "راديو الجزر" to "ر", "夜の波" to "夜", "क्षितिज" to "क्षि"
        )
        // How much of a Hindi syllable is one character depends on the Java runtime.
        for ((name, letters) in expected) {
            if (name == "क्षितिज") assertTrue(letters.startsWith(plateLetters(name)))
            else if (name == "Version 1.2.3") assertEquals(2, plateLetters(name).length)
            else assertEquals(name, letters, plateLetters(name))
        }
    }

    @Test
    fun theLookIsStableAndUsesEverything() {
        val looks = (1..2000).map { PlateLook.of(it.toString(), "Radio") }
        assertEquals(looks, (1..2000).map { PlateLook.of(it.toString(), "Radio") })
        val count = looks.groupingBy { it.color to it.pattern }.eachCount()
        assertEquals(StationColor.entries.size * PlatePattern.entries.size, count.size)
        assertTrue("One look is far too common: $count", count.values.max() < 100)
    }

    @Test
    fun savingOrRenamingAStationKeepsItsColour() {
        val found = RadioStation(name = "One", streamUrl = "https://a.invalid/", radioBrowserUuid = "abc")
        assertEquals(PlateLook.of(found), PlateLook.of(found.copy(id = 7)))
        assertEquals(PlateLook.of(found).color, PlateLook.colorOf(found))
        val own = RadioStation(id = 7, name = "One", streamUrl = "https://a.invalid/")
        assertEquals(PlateLook.of(own).color, PlateLook.of(own.copy(name = "Two", streamUrl = "https://b.invalid/")).color)
    }

    @Test
    fun openPadlockOnlyWhereTheStreamCanBeRead() {
        fun open(url: String, way: Way) = isOpenHttp(RadioStation(name = "S", streamUrl = url), way)
        assertTrue(open("http://a.invalid/", Way.DIRECT))
        assertTrue(open("HTTP://a.invalid/", Way.TOR))
        assertTrue(open("http://a.invalid/", Way.PROXY))
        assertEquals(false, open("https://a.invalid/", Way.DIRECT))
        assertEquals(false, open("http://a.onion/", Way.TOR))
        assertEquals(false, open("http://a.i2p/", Way.I2P))
        assertEquals(false, open("http://a.i2p/", Way.NEEDS_I2P))
        // The outproxy of I2P reads it, and the other network does not cover the address either.
        assertTrue(open("http://a.invalid/", Way.I2P))
        assertTrue(open("http://a.onion/", Way.PROXY))
        // Nobody knows, so nothing is said.
        assertEquals(null, Way.DIRECT.encrypts("rtsp://a.invalid/"))
        assertEquals(null, Way.I2P.encrypts("mms://a.invalid/"))
        assertEquals(null, Way.BLOCKED.encrypts("https://a.invalid/"))
        assertEquals(true, Way.I2P.encrypts("https://a.invalid/"))
        assertEquals(true, Way.TOR.encrypts("http://a.onion/"))
    }

    @Test
    fun aLogoGivesTheNearestStationColour() {
        fun colour(argb: Long) = LogoOnTile.stationColorOf(IntArray(24 * 24) { argb.toInt() })
        assertEquals(StationColor.SLATE, colour(0xFF808080))
        assertEquals(StationColor.SLATE, colour(0xFFFFFFFF))
        assertEquals(StationColor.SLATE, colour(0x00FF0000))
        assertEquals(StationColor.OCHRE, colour(0xFFF7E600))
        assertEquals(StationColor.ULTRAMARINE, colour(0xFF1030E0))
    }

    @Test
    fun theTileTakesTheEdgeOfTheLogo() {
        val red = 0xFFFF0000.toInt()
        val white = 0xFFFFFFFF.toInt()
        val side = 24
        val framed = IntArray(side * side) { i -> if (i / side in 1..22 && i % side in 1..22) red else white }
        assertEquals(white, LogoOnTile.edgeColor(framed, side))
        // A clear logo gets what it can be seen on.
        assertEquals(white, LogoOnTile.edgeColor(IntArray(side * side) { i -> if (i / side in 5..18) 0xFF101010.toInt() else 0 }, side))
        assertEquals(0xFF1D1D1D.toInt(), LogoOnTile.edgeColor(IntArray(side * side) { i -> if (i / side in 5..18 && i % side in 5..18) white else 0 }, side))
    }
}
