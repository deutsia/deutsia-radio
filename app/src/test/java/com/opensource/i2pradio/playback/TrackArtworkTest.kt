package com.opensource.i2pradio.playback

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.util.TrackArtworkLoader.Result
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrackArtworkTest {

    private class Request(val station: StationRoute, val url: String, val answer: CompletableDeferred<Result>)

    private val scope = TestScope()
    private val requests = mutableListOf<Request>()
    private var allowed = true
    private var shown: String? = null
    private val history = mutableListOf<String?>()
    private val station = StationRoute("http://radio.example/", ProxyType.NONE, ProxySettings())
    private val other = StationRoute("http://abc.onion/", ProxyType.TOR, ProxySettings())

    private val artwork = TrackArtwork(
        scope.backgroundScope,
        linksAllowed = { allowed },
        fetch = { from, url -> Request(from, url, CompletableDeferred()).also { requests += it }.answer.await() },
        decode = { bytes -> bytes.decodeToString().takeIf { it != "broken" } },
        show = { shown = it; history += it }
    )

    private fun image(name: String) = Result.Image(name.encodeToByteArray())
    private fun add(title: String?, url: String? = null, picture: String? = null) {
        artwork.add(title, picture?.encodeToByteArray(), url)
        scope.runCurrent()
    }
    private fun answer(index: Int, result: Result) {
        requests[index].answer.complete(result)
        scope.runCurrent()
    }

    @Test
    fun `switched off means no request but embedded pictures are shown`() = scope.runTest {
        allowed = false
        artwork.begin(station)
        add("One", "http://a.example/1")
        assertEquals(0, requests.size)
        add("Two", "http://a.example/2", picture = "two")
        assertEquals("two", shown)
        assertEquals(0, requests.size)
    }

    @Test
    fun `follows the songs and falls back to the logo`() = scope.runTest {
        artwork.begin(station)
        add("One", "http://a.example/1")
        answer(0, image("one"))
        assertEquals("one", shown)
        add("Two", "http://a.example/2")
        assertNull(shown)
        answer(1, image("two"))
        add("Three")
        assertEquals(listOf("one", null, "two", null), history)
    }

    @Test
    fun `a picture that comes after its song is dropped`() = scope.runTest {
        artwork.begin(station)
        add("One", "http://a.example/1")
        add("Two", "http://a.example/2")
        answer(1, image("two"))
        answer(0, image("one"))
        assertEquals(listOf<String?>("two"), history)
    }

    @Test
    fun `a picture that comes after its station is dropped`() = scope.runTest {
        artwork.begin(station)
        add("One", "http://a.example/1")
        artwork.begin(other)
        add("One", "http://a.example/1")
        answer(0, image("one"))
        assertNull(shown)
        assertEquals(listOf(station, other), requests.map { it.station })
        artwork.clear()
        answer(1, image("one"))
        add("Two", "http://a.example/2")
        assertEquals(emptyList<String?>(), history)
        assertEquals(2, requests.size)
    }

    @Test
    fun `repeated metadata asks and shows once`() = scope.runTest {
        artwork.begin(station)
        repeat(3) { add("One", "http://a.example/1") }
        answer(0, Result.Failed)
        repeat(3) { add("One", "http://a.example/1") }
        assertEquals(1, requests.size)
        repeat(3) { add("Two", picture = "two") }
        assertEquals(listOf<String?>("two"), history)
    }

    @Test
    fun `a website instead of a picture is asked for once in a connection`() = scope.runTest {
        artwork.begin(station)
        add("One", "http://a.example/")
        answer(0, Result.NotAnImage)
        add("Two", "http://a.example/")
        assertEquals(1, requests.size)
        add("Three", "http://a.example/3")
        assertEquals(2, requests.size)
    }

    @Test
    fun `a picture that failed is asked for again with the next song`() = scope.runTest {
        artwork.begin(station)
        add("One", "http://a.example/now")
        answer(0, Result.Failed)
        add("Two", "http://a.example/now")
        answer(1, image("two"))
        assertEquals("two", shown)
        add("Three", picture = "broken")
        assertNull(shown)
    }

    @Test
    fun `the setting acts at once`() = scope.runTest {
        artwork.begin(station)
        add("One", "http://a.example/1")
        allowed = false
        artwork.settingsChanged()
        answer(0, image("one"))
        assertNull(shown)
        allowed = true
        artwork.settingsChanged()
        scope.runCurrent()
        answer(1, image("one"))
        assertEquals("one", shown)
        allowed = false
        artwork.settingsChanged()
        assertNull(shown)
    }

    @Test
    fun `a request on its way starts anew under the new route rules`() = scope.runTest {
        artwork.begin(station)
        add("One", "http://a.example/1")
        artwork.settingsChanged()
        scope.runCurrent()
        answer(0, image("old route"))
        assertNull(shown)
        answer(1, image("new route"))
        assertEquals("new route", shown)
        artwork.settingsChanged()
        assertEquals("new route", shown)
        assertEquals(2, requests.size)
    }
}
