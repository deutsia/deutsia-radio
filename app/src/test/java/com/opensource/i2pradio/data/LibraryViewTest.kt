package com.opensource.i2pradio.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryViewTest {
    private fun station(id: Long, name: String, genre: String = "Other", url: String = "https://$id.example/live") =
        RadioStation(id = id, name = name, streamUrl = url, genre = genre, addedTimestamp = id, displayOrder = (100 - id).toInt())

    private val zebra = station(1, "zebra", "Jazz")
    private val apple = station(2, "Äpfel", "jazz ").copy(lastPlayedAt = 5, country = "Germany", countryCode = "DE")
    private val beat = station(3, "Beat", "Ambient").copy(isLiked = true, lastPlayedAt = 9)
    private val onion = station(4, "Onion", url = "http://abc.onion/live")
    private val garlic = station(5, "Garlic", "Ambient").copy(proxyType = "I2P", useProxy = true, isPreset = true)
    private val all = listOf(zebra, apple, beat, onion, garlic)

    private fun LibraryView.ids() = of(all).map { it.id }

    @Test
    fun `every order`() {
        assertEquals(listOf(3L, 5, 1, 2, 4), LibraryView().ids())
        assertEquals("capitals and dots do not matter", listOf(2L, 3, 5, 4, 1), LibraryView(sort = SortOrder.NAME).ids())
        assertEquals("the heart does not matter", listOf(3L, 2, 1, 4, 5), LibraryView(sort = SortOrder.RECENTLY_PLAYED).ids())
        assertEquals(listOf(3L, 5, 2, 1, 4), LibraryView(sort = SortOrder.GENRE).ids())
        assertEquals(listOf(5L, 4, 3, 2, 1), LibraryView(sort = SortOrder.CUSTOM).ids())
    }

    @Test
    fun `random stays the same until it is chosen again`() {
        val many = (1L..200).map { station(it, "$it") }
        fun ids(seed: Long, of: List<RadioStation> = many) = LibraryView(sort = SortOrder.RANDOM, seed = seed).of(of).map { it.id }
        assertEquals(ids(7), ids(7, many.reversed()))
        assertNotEquals(ids(7), ids(8))
        assertNotEquals(many.map { it.id }, ids(0))
        assertEquals("a station that goes leaves the others in order", ids(7) - 50L, ids(7, many.filter { it.id != 50L }))
        assertEquals(many.size, ids(7).distinct().size)
    }

    @Test
    fun `networks go by the type and by the address`() {
        assertEquals(listOf(4L), LibraryView(networks = setOf(Network.TOR)).ids())
        assertEquals(listOf(5L, 4), LibraryView(networks = setOf(Network.TOR, Network.I2P)).ids())
        assertEquals(listOf(3L, 1, 2), LibraryView(networks = setOf(Network.WEB)).ids())
        assertEquals("its own proxy is no network", Network.WEB, zebra.copy(proxyType = "CUSTOM", useProxy = true).network)
    }

    @Test
    fun `a genre is found however it is written, and several add up`() {
        assertEquals(listOf(1L, 2), LibraryView(genres = setOf("JAZZ")).ids())
        assertEquals(listOf(3L, 5, 1, 2), LibraryView(genres = setOf("Jazz", "Ambient")).ids())
        assertEquals(emptyList<Long>(), LibraryView(genres = setOf("Opera")).ids())
    }

    @Test
    fun `all words of a search must match somewhere`() {
        assertEquals(listOf(2L), LibraryView(query = " jazz  GERM").ids())
        assertEquals(listOf(2L), LibraryView(query = "de äpf").ids())
        assertEquals(emptyList<Long>(), LibraryView(query = "zebra germany").ids())
        assertEquals("the address is not searched", emptyList<Long>(), LibraryView(query = "onion/live").ids())
    }

    @Test
    fun `the heart comes on top of the filters`() {
        val view = LibraryView(liked = true, genres = setOf("Ambient"))
        assertEquals(listOf(3L), view.ids())
        assertEquals("both are counted", 2, view.matching(all).size)
    }

    @Test
    fun `the user's order can only be changed where nothing is hidden`() {
        assertTrue(LibraryView(sort = SortOrder.CUSTOM).whole)
        listOf(LibraryView(liked = true), LibraryView(networks = setOf(Network.TOR)), LibraryView(genres = setOf("Jazz")), LibraryView(query = "a"))
            .forEach { assertFalse("$it", it.whole) }
        assertEquals(LibraryView(liked = true, query = "a"), LibraryView(true, setOf(Network.TOR), setOf("Jazz"), query = "a").withoutFilters())
    }
}
