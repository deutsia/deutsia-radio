package com.opensource.i2pradio.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class NoThirdPartyAppsTest {
    @Test
    fun onlyTheStationItselfIsMeant() {
        val urls = listOf(
            "https://ice6.somafm.com/groovesalad-128-mp3" to true, "http://somafm.com/groovesalad.pls" to true, "https://ICE2.SomaFM.com/x" to true,
            "https://notsomafm.com/x" to false, "https://somafm.com.example/x" to false, "https://example.org/?u=somafm.com" to false, "nonsense" to false, null to false
        )
        for ((url, owned) in urls) assertEquals("$url", owned, NoThirdPartyApps.owns(url))
    }
}
