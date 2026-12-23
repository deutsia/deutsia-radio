package com.opensource.i2pradio.data

import com.opensource.i2pradio.data.radioregistry.RadioRegistryStation
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What Browse keeps on the phone. */
class KeptListsTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `answers are kept with their time, but only a few`() {
        var now = 1_700_000_000_000
        val folder = temporary.root.resolve("directories")
        val cache = DirectoryCache(folder, { true }, { now })
        assertNull(cache.get("a"))
        cache.put("a", "one")
        now += 60_000
        cache.put("a", "two")
        assertEquals("two" to now, cache.get("a")!!.run { body to at })
        repeat(12) { now += 1_000; cache.put("list $it", "$it") }
        assertNull("the oldest goes", cache.get("a"))
        assertEquals("0", cache.get("list 0")?.body)
        assertEquals(12, folder.list()!!.size)
        assertTrue("a file does not say what was looked at", folder.list()!!.none { "list" in it })
    }

    @Test
    fun `nothing stays beside an encrypted library`() {
        var encrypted = false
        val folder = temporary.root.resolve("directories")
        val cache = DirectoryCache(folder, { !encrypted })
        cache.put("a", "one")
        encrypted = true
        assertNull(cache.get("a"))
        assertFalse(folder.exists())
        cache.put("a", "two")
        assertFalse(folder.exists())
    }

    @Test
    fun `lists that come at the same time do not mix`() {
        val folder = temporary.root.resolve("directories")
        // Two screens have two of them.
        val caches = List(2) { DirectoryCache(folder, { true }) }
        val bodies = List(8) { "$it".repeat(200_000) }
        repeat(20) {
            bodies.mapIndexed { i, body -> kotlin.concurrent.thread { caches[i % 2].put("list $i", body) } }.forEach { it.join() }
            bodies.forEachIndexed { i, body -> assertTrue("list $i", caches[0].get("list $i")?.body == body) }
        }
        assertEquals(8, folder.list()!!.size)
    }

    private fun history(url: String) = BrowseHistory(radioBrowserUuid = "u", visitedAt = 5, stationName = "A", streamUrl = url, coverArtUri = null, country = "", genre = "")

    @Test
    fun `a played station comes back on its own network`() {
        assertEquals(ProxyType.TOR.name, history("http://abc.onion/s").played().station.proxyType)
        assertEquals(ProxyType.I2P.name, history("http://abc.i2p/s").played().station.proxyType)
        history("http://abc.example/s").played().let {
            assertFalse(it.station.useProxy)
            assertEquals("Other", it.station.genre)
            assertEquals(5L, it.at)
        }
        // Its address looks like the web, so it would be played directly from the list.
        val disguised = RadioStation(name = "A", streamUrl = "http://abc.example/s", useProxy = true, proxyType = ProxyType.TOR.name)
        assertFalse(disguised.tellsItsNetwork())
        assertTrue(disguised.copy(streamUrl = "http://abc.onion/s").tellsItsNetwork())
        assertTrue(RadioStation(name = "A", streamUrl = "http://abc.example/s").tellsItsNetwork())
        // The directory of Tor and I2P stations has numbers of its own.
        val registry = RadioRegistryStation.fromJson(JSONObject("""{"id":"1","name":"A","streamUrl":"http://a.onion","network":"tor"}""")).toRadioStation()
        assertEquals("registry_1", registry.radioBrowserUuid)
        assertTrue(registry.tellsItsNetwork())
    }

    @Test
    fun `a null of the registry is not a word`() {
        val station = RadioRegistryStation.fromJson(JSONObject("""{"id":"1","name":"A","streamUrl":"http://a.onion","network":"tor","genre":null,"faviconUrl":null,"country":null}"""))
        assertNull(station.faviconUrl)
        assertEquals("Other", station.toRadioStation().genre)
        assertEquals("", station.toRadioStation().country)
    }
}
