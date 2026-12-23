package com.opensource.i2pradio.ui.browse

import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.radiobrowser.CountryInfo
import com.opensource.i2pradio.data.radiobrowser.WebOrder
import com.opensource.i2pradio.data.radiobrowser.WebSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class BrowseChoiceTest {
    @Test
    fun `one choice becomes the questions for radio browser`() {
        assertEquals(listOf(WebSearch()), BrowseChoice().questions())
        assertEquals(
            listOf(WebSearch(tag = "hip", countryCode = "DE", language = "german", order = WebOrder.VOTED)),
            BrowseChoice(place = "DE", genre = "Hip Hop", language = "german", order = WebOrder.VOTED).questions()
        )
        assertEquals(
            listOf(WebSearch(name = "Köln"), WebSearch(tag = "köln"), WebSearch(city = "Köln"), WebSearch(country = "Köln")),
            BrowseChoice(query = " Köln ").questions()
        )
        assertEquals(
            "a place and a genre that are chosen are not searched for in the words",
            listOf(WebSearch(name = "a", tag = "jazz", countryCode = "DE"), WebSearch(city = "a", tag = "jazz", countryCode = "DE")),
            BrowseChoice(query = "a", place = "DE", genre = "Jazz").questions()
        )
    }

    @Test
    fun `a genre is recognised however it is written`() {
        for (tags in listOf("hiphop", "Hip-Hop", "rap,hip hop")) assertTrue(tags, hasGenre(tags, "Hip Hop"))
        assertFalse(hasGenre("worship,hip", "Hip Hop"))
        assertTrue(hasGenre("lofi beats", "Lo-Fi"))
        assertTrue(hasGenre("sport", "Sports"))
        assertTrue(hasGenre("r&b", "R&B"))
        assertFalse(hasGenre("rock", "Jazz"))
        assertFalse(hasGenre("", "Jazz"))
    }

    private val shelf = listOf(
        hidden("zebra", genre = "Jazz"), hidden("Off", online = false, genre = "Jazz"), hidden("alpha", "i2p", genre = "Lo-Fi")
    ).map { it.found() }

    private fun names(choice: BrowseChoice) = shelf.fitting(choice).map { it.station.name }

    @Test
    fun `the tor and i2p directory is filtered on the phone, online ones first`() {
        assertEquals(listOf("alpha", "zebra", "Off"), names(BrowseChoice()))
        assertEquals(listOf("alpha"), names(BrowseChoice(networks = Networks.I2P)))
        assertEquals(listOf("zebra", "Off"), names(BrowseChoice(networks = Networks.TOR)))
        assertEquals(listOf("zebra", "Off"), names(BrowseChoice(genre = "Jazz")))
        assertEquals(listOf("zebra"), names(BrowseChoice(query = "JAZZ zeb")))
        assertEquals("none of them says where it is", emptyList<String>(), names(BrowseChoice(place = "DE")))
    }

    @Test
    fun `a search also looks into the library`() {
        val library = listOf(
            RadioStation(name = "Jazz am Rhein", streamUrl = "http://a.example/s", genre = "Jazz", countryCode = "DE"),
            RadioStation(name = "Garlic", streamUrl = "http://g.i2p/s", genre = "Jazz")
        )
        fun names(choice: BrowseChoice) = library.findIn(choice).map { it.name }
        assertEquals("only a search", emptyList<String>(), names(BrowseChoice()))
        assertEquals(listOf("Garlic", "Jazz am Rhein"), names(BrowseChoice(query = "jazz")))
        assertEquals(listOf("Garlic"), names(BrowseChoice(query = "jazz", networks = Networks.HIDDEN)))
        assertEquals(listOf("Jazz am Rhein"), names(BrowseChoice(query = "rhein jazz", place = "de")))
    }

    @Test
    fun `what a switched off directory would answer leaves the choice`() {
        val choice = BrowseChoice("a", Networks.ALL, "DE", "Jazz", "german", WebOrder.VOTED)
        assertEquals(choice, choice.within(Switches()))
        assertEquals(choice.copy(networks = Networks.HIDDEN, place = null, language = null), choice.within(Switches(web = false)))
        assertEquals(choice.copy(networks = Networks.WEB), choice.copy(networks = Networks.TOR).within(Switches(hidden = false)))
        assertTrue(Switches(web = false, hidden = false).offers.isEmpty())
    }

    @Test
    fun `countries stand by their name in the language of the app`() {
        val known = listOf(CountryInfo("Austria", "AT", 2), CountryInfo("Germany", "de", 3), CountryInfo("Germany", "DE", 4), CountryInfo("Zimbabwe", "ZW", 1), CountryInfo("?", "", 9))
        assertEquals(
            listOf(Country("DE", "Deutschland", 7), Country("AT", "Österreich", 2), Country("ZW", "Simbabwe", 1)), countries(known, Locale.GERMAN)
        )
        assertEquals("what is chosen never leaves the list", Country("IS", "Island", 0), countries(known, Locale.GERMAN, "IS")[1])
        val all = countries(null, Locale.ENGLISH)
        assertTrue(all.size > 200 && all.all { it.stations == null })
        assertEquals("The one of the API", countryName("XQ", Locale.ENGLISH, "The one of the API"))
        assertEquals("52,100", grouped(52100))
    }
}
