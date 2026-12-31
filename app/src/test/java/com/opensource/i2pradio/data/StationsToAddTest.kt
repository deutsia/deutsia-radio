package com.opensource.i2pradio.data

import org.junit.Assert.assertEquals
import org.junit.Test

class StationsToAddTest {

    private fun station(name: String, url: String) = RadioStation(name = name, streamUrl = url)

    private fun namesToAdd(existing: Collection<String>, vararg stations: RadioStation) =
        stationsToAdd(stations.toList(), existing).map { it.name }

    @Test
    fun `an address that occurs twice in the file is added once`() {
        assertEquals(
            listOf("first", "other"),
            namesToAdd(
                emptyList(),
                station("first", "http://a.example/live"),
                station("other", "http://b.example/live"),
                station("again", "http://a.example/live")
            )
        )
    }

    @Test
    fun `stations that are in the library already are left out`() {
        assertEquals(
            listOf("new"),
            namesToAdd(
                listOf("http://a.example/live"),
                station("known", "http://a.example/live"),
                station("new", "http://b.example/live")
            )
        )
    }

    @Test
    fun `stations may share a name and keep their order`() {
        assertEquals(
            listOf("same", "same"),
            namesToAdd(emptyList(), station("same", "http://b.example/2"), station("same", "http://a.example/1"))
        )
    }

    @Test
    fun `the same address over another way is another station`() {
        val direct = station("direct", "http://a.example/live")
        val tor = direct.copy(name = "tor", useProxy = true, proxyType = "TOR", proxyHost = "127.0.0.1", proxyPort = 9050)
        assertEquals(listOf("direct", "tor"), namesToAdd(emptyList(), direct, tor, tor))
        assertEquals(emptyList<String>(), namesToAdd(listOf(direct.streamUrl), direct, tor))
    }
}
