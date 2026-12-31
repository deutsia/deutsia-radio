package com.opensource.i2pradio.alarm

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class AlarmStationTest {
    private val station = AlarmStation(
        7, "Kanal Ä", StationRoute("http://radio.example/live", ProxyType.CUSTOM, ProxySettings("proxy.example", 1080, "SOCKS5", "user", "geheim", "DIGEST", 20)),
        true, "AAC"
    )

    @Test
    fun everythingIsStored() = assertEquals(station, AlarmStation.fromJson(station.toJson()))

    /** Without its type a Tor station would look like one to connect to directly. */
    @Test
    fun nothingIsGuessed() {
        for (key in station.toJson().keys()) {
            assertThrows(key, Exception::class.java) { AlarmStation.fromJson(station.toJson().apply { remove(key) }) }
        }
        assertThrows(Exception::class.java) { AlarmStation.fromJson(station.toJson().put("proxyType", "CARRIER_PIGEON")) }
    }

    @Test
    fun itsTextNamesNothing() {
        val item = AlarmRing(setOf(1), true, 5, stationName = "Kanal Ä")
        for (secret in listOf("Kanal", "radio.example", "proxy.example", "user", "geheim")) {
            assertFalse(secret, station.toString().contains(secret))
            assertFalse(secret, item.toString().contains(secret))
        }
    }
}
