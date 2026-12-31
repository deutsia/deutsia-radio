package com.opensource.i2pradio.ui.browse

import com.opensource.i2pradio.data.Answer
import com.opensource.i2pradio.data.Directories
import com.opensource.i2pradio.data.Kept
import com.opensource.i2pradio.data.radiobrowser.CountryInfo
import com.opensource.i2pradio.data.radiobrowser.LanguageInfo
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserStation
import com.opensource.i2pradio.data.radiobrowser.TagInfo
import com.opensource.i2pradio.data.radiobrowser.WebOrder
import com.opensource.i2pradio.data.radiobrowser.WebPage
import com.opensource.i2pradio.data.radiobrowser.WebSearch
import com.opensource.i2pradio.data.radioregistry.RadioRegistryStation
import com.opensource.i2pradio.ui.state.Way
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun web(id: String, tags: String = "", name: String = id) = RadioBrowserStation.fromJson(
    JSONObject().put("stationuuid", id).put("name", name).put("url", "http://$id.example/s").put("tags", tags)
)

internal fun hidden(name: String, network: String = "tor", online: Boolean = true, genre: String = "") = RadioRegistryStation.fromJson(
    JSONObject().put("id", name).put("name", name).put("streamUrl", "http://$name.${if (network == "tor") "onion" else "i2p"}/s")
        .put("network", network).put("lastCheckOk", online).put("genre", genre)
)

internal fun page(vararg stations: RadioBrowserStation, received: Int = stations.size) = Answer.Got(WebPage(stations.toList(), received, ""))

/** Every directory fails, is refused or answers alone, and only the latest question decides what is shown. */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseListsTest {
    private val ask = object : Directories {
        val asked = mutableListOf<WebSearch>()
        var hiddenAsked = 0
        var countriesAsked = 0
        var onWeb: suspend (WebSearch) -> Answer<WebPage> = { page() }
        var onHidden: suspend () -> Answer<List<RadioRegistryStation>> = { Answer.Got(emptyList()) }
        var countries: Answer<List<CountryInfo>> = Answer.None
        var keptWeb: Kept<WebPage>? = null
        var keptHidden: Kept<List<RadioRegistryStation>>? = null
        var offline = false

        override suspend fun web(ask: WebSearch, keep: Boolean): Answer<WebPage> {
            asked += ask
            return onWeb(ask)
        }

        override suspend fun keptWeb(ask: WebSearch) = keptWeb
        override suspend fun hidden(): Answer<List<RadioRegistryStation>> {
            hiddenAsked++
            return onHidden()
        }

        override suspend fun keptHidden() = keptHidden
        override suspend fun countries() = countries.also { countriesAsked++ }
        override suspend fun tags(): Answer<List<TagInfo>> = Answer.None
        override suspend fun languages(): Answer<List<LanguageInfo>> = Answer.None
        override fun isOffline() = offline
    }

    private fun test(what: suspend TestScope.(BrowseLists) -> Unit) = runTest(UnconfinedTestDispatcher()) { what(BrowseLists(this, ask)) }
    private fun BrowseLists.search(words: String) = show(choice.copy(query = words))
    private fun BrowseLists.only(networks: Networks) = show(BrowseChoice(networks = networks))
    private val Shelf.names get() = stations.map { it.station.name }

    /** Answers of the searches by name, tag, city and country. */
    private fun answers(name: Answer<WebPage> = page(), tag: Answer<WebPage> = page(), city: Answer<WebPage> = page(), country: Answer<WebPage> = page()) {
        ask.onWeb = { if (it.name != null) name else if (it.tag != null) tag else if (it.city != null) city else country }
    }

    @Test
    fun `nothing is asked before browse is opened`() = test {
        it.show(BrowseChoice(place = "DE"))
        it.routeChanged()
        it.online()
        assertEquals(0, ask.asked.size + ask.hiddenAsked + ask.countriesAsked)
        it.start()
        assertEquals(listOf("DE"), ask.asked.map { it.countryCode })
        assertEquals(1, ask.hiddenAsked)
        assertEquals(1, ask.countriesAsked)
    }

    @Test
    fun `the first real trouble is reported when every search failed`() = test {
        it.start()
        answers(Answer.Refused, Answer.None, Answer.None, Answer.None)
        it.search("jazz")
        assertEquals(Trouble.BLOCKED, it.web.trouble)
    }

    @Test
    fun `one failed search is reported when the others found nothing`() = test {
        it.start()
        answers(tag = Answer.None)
        it.search("jazz")
        assertEquals(Trouble.NO_ANSWER, it.web.trouble)
        assertFalse(it.web.loading)
    }

    @Test
    fun `stations that were found are shown although a search failed`() = test {
        it.start()
        answers(name = Answer.None, tag = page(web("a")))
        it.search("jazz")
        assertEquals(listOf("a"), it.web.names)
        assertFalse("not all of it was seen", it.web.ended)
        // Only what failed is asked again.
        ask.asked.clear()
        answers(name = page(web("b")))
        it.retryWeb()
        assertEquals(listOf("jazz"), ask.asked.map { it.name })
        assertEquals(listOf("a", "b"), it.web.names)
        assertTrue(it.web.ended)
        assertNull(it.web.trouble)
    }

    @Test
    fun `no such station is not an error`() = test {
        it.start()
        it.search("jazz")
        assertEquals(Shelf(ended = true), it.web)
    }

    @Test
    fun `the next search clears the error`() = test {
        it.start()
        answers(name = Answer.None)
        it.search("jazz")
        answers()
        it.search("rock")
        assertNull(it.web.trouble)
    }

    @Test
    fun `a late list does not replace the search that came after it`() = test {
        val late = CompletableDeferred<Answer<WebPage>>()
        ask.onWeb = { if (it == WebSearch()) late.await() else page(web("found")) }
        it.start()
        it.search("jazz")
        late.complete(page(web("late1"), web("late2")))
        assertEquals(listOf("found"), it.web.names)
    }

    @Test
    fun `a late failure does not end or fail the search that came after it`() = test {
        val late = CompletableDeferred<Answer<WebPage>>()
        val found = CompletableDeferred<Answer<WebPage>>()
        ask.onWeb = { if (it == WebSearch()) late.await() else if (it.name != null) found.await() else page() }
        it.start()
        it.search("jazz")
        late.complete(Answer.None)
        assertTrue(it.web.loading)
        assertNull(it.web.trouble)
        found.complete(page())
        assertFalse(it.web.loading)
        assertNull(it.web.trouble)
    }

    @Test
    fun `the two directories load and fail alone`() = test {
        val late = CompletableDeferred<Answer<List<RadioRegistryStation>>>()
        ask.onHidden = { late.await() }
        ask.onWeb = { page(web("a")) }
        it.start()
        assertEquals(listOf("a"), it.web.names)
        assertTrue(it.hidden.waits)
        late.complete(Answer.None)
        assertEquals(Trouble.NO_ANSWER, it.hidden.trouble)
        assertEquals(listOf("a"), it.web.names)
        assertNull(it.web.trouble)
    }

    @Test
    fun `a refused load ends the one before it`() = test {
        val late = CompletableDeferred<Answer<WebPage>>()
        ask.onWeb = { late.await() }
        it.start()
        ask.onWeb = { Answer.Refused }
        it.show(BrowseChoice(genre = "Jazz"))
        assertEquals(Trouble.BLOCKED, it.web.trouble)
        late.complete(page(web("late", "jazz")))
        assertEquals(emptyList<String>(), it.web.names)
        assertFalse(it.web.loading)
    }

    @Test
    fun `refused lists load once more when tor is back`() = test {
        ask.onWeb = { Answer.Refused }
        ask.onHidden = { Answer.Refused }
        it.start()
        assertEquals(Trouble.BLOCKED, it.web.trouble)
        assertEquals(Trouble.BLOCKED, it.hidden.trouble)
        ask.onWeb = { page(web("a")) }
        ask.onHidden = { Answer.Got(listOf(hidden("h"))) }
        it.routeChanged()
        assertEquals(listOf("a"), it.web.names)
        assertEquals(listOf("h"), it.hidden.names)
        assertEquals(2, ask.asked.size)
        assertEquals(2, ask.hiddenAsked)
    }

    @Test
    fun `a retry that was missed is made up for when the web is chosen again`() = test {
        ask.onWeb = { Answer.Refused }
        it.start()
        assertEquals(Trouble.BLOCKED, it.web.trouble)
        it.only(Networks.TOR)
        ask.onWeb = { page(web("a")) }
        val before = ask.asked.size
        it.routeChanged()
        assertEquals("Not while it is not chosen", before, ask.asked.size)
        it.only(Networks.ALL)
        assertNull(it.web.trouble)
        assertEquals(listOf("a"), it.web.names)
        it.only(Networks.TOR)
        it.only(Networks.ALL)
        assertEquals("Only once", before + 1, ask.asked.size)
    }

    @Test
    fun `nothing loads twice when nothing was refused`() = test {
        ask.countries = Answer.Got(listOf(CountryInfo("Germany", "DE", 5)))
        it.start()
        it.routeChanged()
        it.start()
        it.online()
        assertEquals(1, ask.asked.size)
        assertEquals(1, ask.hiddenAsked)
        assertEquals(1, ask.countriesAsked)
    }

    @Test
    fun `what is under way is asked for again on the new route`() = test {
        val old = CompletableDeferred<Answer<WebPage>>()
        ask.onWeb = { old.await() }
        it.start()
        ask.onWeb = { page(web("new")) }
        it.routeChanged()
        old.complete(page(web("old")))
        assertEquals(listOf("new"), it.web.names)
    }

    @Test
    fun `stations stay in the list until the answer comes`() = test {
        ask.onWeb = { page(web("a")) }
        ask.onHidden = { Answer.Got(listOf(hidden("h"))) }
        it.start()
        val web = CompletableDeferred<Answer<WebPage>>()
        ask.onWeb = { web.await() }
        ask.onHidden = { Answer.Refused }
        it.refresh()
        assertEquals(listOf("a"), it.web.names)
        assertTrue(it.refreshing)
        assertEquals("a refusal takes nothing away", listOf("h"), it.hidden.names)
        assertEquals(Trouble.BLOCKED, it.hidden.trouble)
        web.complete(page(web("b")))
        assertEquals(listOf("b"), it.web.names)
        assertFalse(it.refreshing)
    }

    @Test
    fun `a failed refresh takes nothing away, also from a search`() = test {
        ask.onWeb = { page(web("a", name = "jazz a")) }
        it.start()
        for (words in listOf("", "jazz")) for ((answer, trouble) in listOf(Answer.None to Trouble.NO_ANSWER, Answer.Refused to Trouble.BLOCKED)) {
            it.search(words)
            it.refresh()
            assertEquals(listOf("jazz a"), it.web.names)
            assertNull(it.web.trouble)
            val before = ask.onWeb
            ask.onWeb = { answer }
            it.refresh()
            assertEquals("$words $trouble", listOf("jazz a"), it.web.names)
            assertEquals(trouble, it.web.trouble)
            assertFalse(it.web.loading || it.web.ended || it.refreshing)
            // Nothing from another question stays.
            it.search("other")
            assertEquals(emptyList<String>(), it.web.names)
            ask.onWeb = before
        }
    }

    @Test
    fun `a genre and a search are kept when tor is back`() = test {
        it.start()
        ask.onWeb = { Answer.Refused }
        it.show(BrowseChoice(genre = "Jazz"))
        ask.asked.clear()
        it.routeChanged()
        assertEquals(listOf("jazz"), ask.asked.map { it.tag })
        it.show(BrowseChoice(query = "news", genre = "Jazz"))
        ask.asked.clear()
        it.routeChanged()
        assertTrue(ask.asked.all { it.tag == "jazz" })
        assertEquals("news", ask.asked.first().name)
        assertEquals("Jazz", it.choice.genre)
    }

    @Test
    fun `a search in the tor and i2p directory sends no words anywhere`() = test {
        ask.onHidden = { Answer.Got(listOf(hidden("Night news"), hidden("Garlic", "i2p"))) }
        it.start()
        ask.asked.clear()
        it.show(BrowseChoice(query = "news", networks = Networks.TOR))
        assertEquals(0, ask.asked.size)
        assertEquals(1, ask.hiddenAsked)
        assertEquals(listOf("Night news"), it.hidden.stations.fitting(it.choice).map { it.station.name })
    }

    @Test
    fun `the end of a list asks for the next page until there is none`() = test {
        ask.onWeb = { ask ->
            when (ask.offset) {
                0 -> page(*Array(50) { web("a$it") })
                50 -> page(web("a49"), web("b"), received = 50)
                else -> page(web("c"))
            }
        }
        it.start()
        assertEquals(50, it.web.stations.size)
        assertFalse(it.web.ended)
        it.more()
        assertEquals("known ones are not shown twice, and too few new ones ask for more", 52, it.web.stations.size)
        assertTrue(it.web.ended)
        assertEquals(listOf(0, 50, 100), ask.asked.map { it.offset })
        it.more()
        assertEquals(3, ask.asked.size)
    }

    @Test
    fun `a next page that fails keeps what is there and is asked for again`() = test {
        ask.onWeb = { if (it.offset == 0) page(*Array(50) { web("a$it") }) else Answer.None }
        it.start()
        it.more()
        assertEquals(50, it.web.stations.size)
        assertEquals(Trouble.NO_ANSWER, it.web.trouble)
        it.more()
        assertEquals("scrolling does not hammer it", 2, ask.asked.size)
        ask.onWeb = { page(web("z")) }
        it.retryWeb()
        assertEquals(51, it.web.stations.size)
        assertEquals(50, ask.asked.last().offset)
        assertTrue(it.web.ended)
    }

    @Test
    fun `a directory that does not answer gives way to what was kept`() = test {
        ask.onWeb = { Answer.None }
        ask.onHidden = { Answer.None }
        ask.keptWeb = Kept(WebPage(listOf(web("old")), 1, ""), 123)
        it.start()
        assertEquals(Shelf(it.web.stations, trouble = Trouble.NO_ANSWER, keptAt = 123), it.web)
        assertEquals(listOf("old"), it.web.names)
        assertNull(it.hidden.keptAt)
        // A search never shows an old list, and neither does a route that is blocked.
        it.search("jazz")
        assertEquals(emptyList<String>(), it.web.names)
        ask.onWeb = { Answer.Refused }
        it.search("")
        assertEquals(Shelf(trouble = Trouble.BLOCKED), it.web)
    }

    @Test
    fun `without a network the lists come when it is back`() = test {
        ask.onWeb = { Answer.None }
        ask.offline = true
        it.start()
        assertEquals(Trouble.OFFLINE, it.web.trouble)
        ask.onWeb = { page(web("a")) }
        ask.offline = false
        it.online()
        assertEquals(listOf("a"), it.web.names)
    }

    @Test
    fun `a directory that is switched off is never asked and shows nothing`() = test {
        ask.onWeb = { page(web("a")) }
        ask.onHidden = { Answer.Got(listOf(hidden("h"))) }
        it.start()
        it.show(BrowseChoice(place = "DE", language = "german"))
        ask.asked.clear()
        ask.countriesAsked = 0
        it.switched(Switches(web = false))
        assertEquals(BrowseChoice(networks = Networks.HIDDEN), it.choice)
        assertEquals(Shelf(), it.web)
        it.loadTags()
        it.loadLanguages()
        it.refresh()
        it.routeChanged()
        it.search("jazz")
        assertEquals(Surprise.Nothing, it.surprise().pick(null, null) { Way.TOR })
        assertEquals(0, ask.asked.size + ask.countriesAsked)
        it.switched(Switches(web = false, hidden = false))
        ask.hiddenAsked = 0
        it.refresh()
        assertEquals(0, ask.asked.size + ask.countriesAsked + ask.hiddenAsked)
        assertEquals(Shelf(), it.hidden)
        it.switched(Switches())
        assertEquals(1, ask.hiddenAsked)
    }

    @Test
    fun `words are asked for when they rest`() = test {
        it.start()
        ask.asked.clear()
        for (words in listOf("j", "ja", "jazz")) {
            it.show(BrowseChoice(query = words), 500)
            advanceTimeBy(100)
        }
        assertEquals(0, ask.asked.size)
        assertTrue(it.web.waits)
        advanceTimeBy(500)
        runCurrent()
        assertEquals("jazz", ask.asked.first().name)
        assertTrue(ask.asked.none { it.name == "ja" })
    }

    private suspend fun BrowseLists.surpriseOver(now: Way?, ways: Map<String, Way>, current: String? = null) =
        surprise().pick(current, now) { ways[it.station.name] ?: Way.DIRECT }

    @Test
    fun `a surprise is never less protected than what plays without a question`() = test {
        ask.onWeb = { page(web("direct"), web("proxied")) }
        it.start()
        val ways = mapOf("proxied" to Way.PROXY)
        fun name(what: Surprise) = when (what) {
            is Surprise.Plays -> "plays " + what.found.station.name
            is Surprise.Asks -> "asks " + what.found.station.name
            else -> "$what"
        }
        assertEquals("plays direct", name(it.surpriseOver(null, ways)))
        assertEquals("plays direct", name(it.surpriseOver(Way.DIRECT, ways)))
        assertEquals("plays proxied", name(it.surpriseOver(Way.PROXY, ways)))
        assertEquals("asks direct", name(it.surpriseOver(Way.TOR, ways)))
        assertEquals("plays direct", name(it.surpriseOver(Way.TOR, mapOf("direct" to Way.TOR))))
        assertEquals("not the one that plays", "plays proxied", name(it.surpriseOver(null, ways, "http://direct.example/s")))
        assertEquals("what cannot be reached is not played", Surprise.Nothing, it.surpriseOver(null, mapOf("direct" to Way.BLOCKED, "proxied" to Way.BLOCKED)))
    }

    @Test
    fun `a surprise follows the choice and says why there is none`() = test {
        ask.onWeb = { page(web("rock", "rock"), web("jazz", "smooth jazz")) }
        ask.onHidden = { Answer.Got(listOf(hidden("off", online = false, genre = "Jazz"), hidden("on", genre = "Jazz"))) }
        it.start()
        it.show(BrowseChoice(place = "DE", genre = "Jazz", order = WebOrder.VOTED))
        ask.asked.clear()
        assertEquals("jazz", (it.surpriseOver(null, emptyMap()) as Surprise.Plays).found.station.name)
        assertEquals(listOf(Triple("DE", "jazz", WebOrder.RANDOM)), ask.asked.map { Triple(it.countryCode, it.tag, it.order) })
        it.show(BrowseChoice(networks = Networks.HIDDEN))
        ask.asked.clear()
        assertEquals("on", (it.surpriseOver(Way.TOR, mapOf("on" to Way.TOR)) as Surprise.Plays).found.station.name)
        assertEquals(0, ask.asked.size)
        it.only(Networks.WEB)
        ask.onWeb = { Answer.Refused }
        assertEquals(Surprise.Failed(Trouble.BLOCKED), it.surpriseOver(null, emptyMap()))
    }

    @Test
    fun `what fails right after tor appeared is asked for twice more`() = test {
        ask.onWeb = { Answer.None }
        ask.onHidden = { Answer.None }
        it.start()
        it.torAppeared()
        ask.asked.clear()
        ask.hiddenAsked = 0
        testScheduler.advanceTimeBy(60_000)
        assertEquals(2, ask.asked.size)
        assertEquals(2, ask.hiddenAsked)
        testScheduler.advanceTimeBy(600_000)
        assertEquals("not for ever", 2, ask.hiddenAsked)
    }

    @Test
    fun `tor without a rule brings only its own directory`() = test {
        ask.onWeb = { Answer.None }
        ask.onHidden = { Answer.None }
        it.torBeside(isNew = true)
        assertEquals("not before browse is opened", 0, ask.hiddenAsked)
        it.start()
        ask.asked.clear()
        ask.hiddenAsked = 0
        it.torBeside(isNew = true)
        assertEquals("at once", 1, ask.hiddenAsked)
        ask.onHidden = { Answer.Got(listOf(hidden("a"))) }
        testScheduler.advanceTimeBy(600_000)
        assertEquals("until it came", 2, ask.hiddenAsked)
        assertEquals(listOf("a"), it.hidden.names)
        it.torBeside(isNew = false)
        testScheduler.advanceTimeBy(600_000)
        assertEquals(2, ask.hiddenAsked)
        assertEquals(0, ask.asked.size)
    }

    @Test
    fun `a new tor is asked again also if browse is opened after it, but not once the library is locked`() = test {
        ask.onHidden = { Answer.None }
        it.torBeside(isNew = true)
        it.start()
        assertEquals(1, ask.hiddenAsked)
        testScheduler.advanceTimeBy(30_000)
        assertEquals(2, ask.hiddenAsked)
        it.forget()
        testScheduler.advanceTimeBy(600_000)
        assertEquals(2, ask.hiddenAsked)
    }

    @Test
    fun `tor without a rule is asked again only for a minute`() = test {
        ask.onHidden = { Answer.None }
        it.start()
        it.torBeside(isNew = true)
        testScheduler.advanceTimeBy(600_000)
        assertEquals(1 + 1 + 2, ask.hiddenAsked)
        it.torBeside(isNew = false)
        testScheduler.advanceTimeBy(600_000)
        assertEquals(5, ask.hiddenAsked)
    }

    @Test
    fun `what came is not asked for again when tor appears`() = test {
        ask.onWeb = { page(web("a")) }
        ask.countries = Answer.Got(listOf(CountryInfo("Germany", "DE", 1)))
        it.start()
        it.torAppeared()
        testScheduler.advanceTimeBy(60_000)
        assertEquals(1, ask.asked.size)
        assertEquals(1, ask.hiddenAsked)
        assertEquals(1, ask.countriesAsked)
    }

    @Test
    fun stationsFromTheCopyOfTheDirectorySaySoUntilItAnswersAgain() = runTest(UnconfinedTestDispatcher()) {
        val lists = BrowseLists(this, ask)
        ask.onWeb = { Answer.Got(WebPage(listOf(web("copied")), 1, "", copyAt = 5)) }
        lists.start()
        assertEquals(listOf("copied"), lists.web.stations.map { it.station.name })
        assertEquals(5L, lists.web.copyAt)
        assertNull(lists.web.trouble)
        ask.onWeb = { page(web("live")) }
        lists.refresh()
        assertEquals(listOf("live"), lists.web.stations.map { it.station.name })
        assertNull(lists.web.copyAt)
    }
}
