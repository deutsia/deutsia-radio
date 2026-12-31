package com.opensource.i2pradio.auto

import android.content.ComponentName
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.AssetServer
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.OwnLibrary
import com.opensource.i2pradio.utils.StretchCount
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Android Auto asks for the stations whether somebody has logged in or not. A real media browser at the real service. */
class LockedCarTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val own = OwnLibrary(context)
    private var browser: MediaBrowser? = null

    @Before
    fun setUp() {
        own.begin()
        own.restart()
        own.add(*ALL.toTypedArray())
        own.setPassword(PASSWORD)
        own.setEncrypted(PASSWORD, true)
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, true)
    }

    @After
    fun tearDown() {
        main { browser?.release() }
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, false)
        own.end()
    }

    private fun <T> main(what: () -> T): T {
        var value: Result<T>? = null
        test.runOnMainSync { value = runCatching(what) }
        return value!!.getOrThrow()
    }

    private fun <T> ListenableFuture<T>.await(): T = get(20, TimeUnit.SECONDS)

    private fun connect(): MediaBrowser {
        val service = SessionToken(context, ComponentName(context, DeutsiaMediaLibraryService::class.java))
        return main { MediaBrowser.Builder(context, service).buildAsync() }.await()
    }

    private fun children(node: String): List<MediaItem> = main { browser!!.getChildren(node, 0, 1000, null) }.await().value.orEmpty()

    private fun play(id: String) {
        main { browser!!.setMediaItem(MediaItem.Builder().setMediaId(id).build()) }
        Thread.sleep(1_000)
    }

    /** A browser shows its own guess until the player changes, so a new one tells what the player really has. */
    private fun hasItems(): Boolean = connect().let { other -> main { (other.mediaItemCount > 0).also { other.release() } } }

    @Test
    fun theCarSeesNoStationWhileTheLibraryIsLocked() {
        browser = connect()
        val file = own.file.readBytes()
        StretchCount.argon2.set(0)

        val folders = children(main { browser!!.getLibraryRoot(null) }.await().value!!.mediaId).map { it.mediaId }
        assertEquals(2, folders.size)
        assertEquals(listOf(0, 0), folders.map { children(it).size })
        // The car may still have an item from before
        play("station:1")
        assertFalse(hasItems())
        assertTrue(RadioDatabase.isLocked(context))
        assertArrayEquals(file, own.file.readBytes())
        assertEquals(0, StretchCount.argon2.get())

        own.logIn(PASSWORD)
        val stations = children(folders.last())
        assertTrue("the first ones are the same on every phone", stations.none { it.mediaId in real() })
        assertEquals(ALL, stations.map { it.mediaMetadata.title.toString() }.sorted())

        // The same request, so that the empty player above means something
        play(stations.first().mediaId)
        assertTrue(hasItems())

        // Left again: what is asked now is refused as before
        LibraryLock.lock(context)
        assertEquals(0, children(folders.last()).size)
        assertTrue(main { browser!!.isConnected })
        assertEquals(ALL, runBlocking { own.logIn(PASSWORD); own.names() })
    }

    private fun real() = runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }.map { "station:${it.id}" }

    private fun titles() = connect().let { other -> main { (0 until other.mediaItemCount).map { other.getMediaItemAt(it).mediaMetadata }.also { other.release() } } }

    /** Every app that may see what plays can read the session. */
    @Test
    fun whatIsInTheQueueHasNoNameWhileItIsLocked() {
        browser = connect()
        own.logIn(PASSWORD)
        play(children(children(main { browser!!.getLibraryRoot(null) }.await().value!!.mediaId).last().mediaId).first().mediaId)
        waitFor("the names") { titles().let { all -> all.isNotEmpty() && all.all { it.title.toString() in ALL } } }
        LibraryLock.lock(context)
        waitFor("neutral words") { titles().let { all -> all.isNotEmpty() && all.all { it.title.toString() == context.getString(R.string.media_hidden_playing) } } }
        for (item in titles()) assertEquals(listOf(null, null, null, null), listOf(item.artist, item.subtitle, item.albumTitle, item.artworkUri))
        own.logIn(PASSWORD)
        waitFor("the names again") { titles().let { all -> all.isNotEmpty() && all.all { it.title.toString() in ALL } } }
    }

    /** The whole queue is sent to everybody with every change: with 3000 stations one change for each ended the app. */
    @Test
    fun aLongQueueChangesItsNamesAtOnceAndPlaysOn() {
        allowNotifications()
        browser = connect()
        own.logIn(PASSWORD)
        LocalServer.radioWithSong("Chris Rea - The Road to Hell").use { server ->
            runBlocking {
                RadioDatabase.getDatabase(context).radioDao().insertStations((1..300).map { RadioStation(name = "Lang $it", streamUrl = "${server.url}/lang$it", genre = "") })
            }
            change("Eins", "${server.url}/eins")
            playStation("Eins")
            fun title() = main { browser!!.mediaMetadata.title?.toString() }
            fun names() = main { browser!!.run { (0 until mediaItemCount).map { getMediaItemAt(it).mediaMetadata.title.toString() } } }
            waitFor("the song") { isPlaying() && title() == "The Road to Hell" }
            waitFor("the notification") { runCatching { words() }.getOrDefault(emptyMap()).isNotEmpty() }
            val changes = AtomicInteger()
            val other = main { android.media.session.MediaController(context, browserToken()) }
            val ear = object : android.media.session.MediaController.Callback() {
                override fun onQueueChanged(queue: MutableList<android.media.session.MediaSession.QueueItem>?) { changes.incrementAndGet() }
            }
            main { other.registerCallback(ear) }
            val neutral = context.getString(R.string.media_hidden_playing)
            LibraryLock.lock(context)
            waitFor("neutral words") { names().all { it == neutral } }
            own.logIn(PASSWORD)
            waitFor("the names again") { names().run { size == 302 && none { it == neutral } } }
            Thread.sleep(1_000)
            assertTrue("${changes.get()} changes", changes.get() in 1..10)
            // The station does not say it again.
            waitFor("the song again") { title() == "The Road to Hell" }
            assertTrue(isPlaying())
            assertEquals("the same connection", 1, server.visits.get())
            main { browser!!.pause() }
            waitFor("the name of the station") { title() == "Eins" }
            main { other.unregisterCallback(ear) }
        }
    }

    /** The car keeps a list until it hears that it has changed. */
    @Test
    fun theCarHearsThatItsListsAreEmptyNow() {
        val told = java.util.Collections.synchronizedList(mutableListOf<String>())
        val service = SessionToken(context, ComponentName(context, DeutsiaMediaLibraryService::class.java))
        browser = main {
            MediaBrowser.Builder(context, service).setListener(object : MediaBrowser.Listener {
                override fun onChildrenChanged(browser: MediaBrowser, parentId: String, itemCount: Int, params: MediaLibraryService.LibraryParams?) { told += parentId }
            }).buildAsync()
        }.await()
        own.logIn(PASSWORD)
        val lists = children(main { browser!!.getLibraryRoot(null) }.await().value!!.mediaId).map { it.mediaId }
        for (list in lists) main { browser!!.subscribe(list, null) }.await()
        assertEquals(ALL.size, children(lists.last()).size)
        Thread.sleep(2_000)
        told.clear()
        LibraryLock.lock(context)
        waitFor("the news") { told.containsAll(lists) }
        assertEquals(listOf(0, 0), lists.map { children(it).size })
    }

    /** What another app with an ear for notifications gets, through Android itself. */
    private fun shown(): android.media.MediaMetadata? = main { android.media.session.MediaController(context, browserToken()) }.metadata

    private fun browserToken(): android.media.session.MediaSession.Token =
        context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.firstNotNullOf {
            @Suppress("DEPRECATION") it.notification.extras.getParcelable<android.media.session.MediaSession.Token>(android.app.Notification.EXTRA_MEDIA_SESSION)
        }

    private fun words() = shown().let { data -> data?.keySet().orEmpty().filter { data!!.getString(it) != null }.associateWith { data!!.getString(it) } }

    private fun change(name: String, url: String) = runBlocking {
        RadioDatabase.getDatabase(context).radioDao().run { updateStation(getAllStationsSync().first { it.name == name }.copy(streamUrl = url)) }
    }

    private fun allowNotifications() = test.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()

    private fun playStation(name: String) {
        val all = children(children(main { browser!!.getLibraryRoot(null) }.await().value!!.mediaId).last().mediaId)
        // A long list has folders.
        val item = all.flatMap { if (it.mediaMetadata.isBrowsable == true) children(it.mediaId) else listOf(it) }.first { it.mediaMetadata.title.toString() == name }
        main { browser!!.run { setMediaItem(MediaItem.Builder().setMediaId(item.mediaId).build()); prepare(); play() } }
    }

    private fun isPlaying() = main { browser!!.isPlaying }

    @Test
    fun theSessionNeverTellsTheAddress() = isSilentAbout(open = listOf("geheim"), locked = listOf("geheim", "Eins", "Zwei"), withPort = true)

    /** The stream also says things about itself, and Media3 gives all of it to whoever listens. */
    @Test
    fun theSessionDoesNotTellWhatTheStreamSaysOfItselfWhileItIsLocked() = isSilentAbout(open = emptyList(), locked = listOf("Verraten", "verraten", "Politik"), withPort = false)

    private fun isSilentAbout(open: List<String>, locked: List<String>, withPort: Boolean) {
        allowNotifications()
        LocalServer.radioWithWords(mapOf("icy-name" to "Verraten", "icy-genre" to "Politik", "icy-url" to "http://verraten.example")).use { server ->
            browser = connect()
            own.logIn(PASSWORD)
            change("Eins", "${server.url}/geheim")
            playStation("Eins")
            waitFor("the sound") { isPlaying() }
            waitFor("the notification") { runCatching { words() }.getOrDefault(emptyMap()).isNotEmpty() }
            val port = listOf(server.url.substringAfterLast(':')).filter { withPort }
            fun nothingLeads(step: String, secrets: List<String>) {
                val all = words().toString() + main { browser!!.run { (0 until mediaItemCount).map { getMediaItemAt(it).toBundle() } + mediaMetadata.toBundle() + currentTracks.toBundle() } }.map(::textOf)
                for (secret in secrets) assertFalse("$step: $secret in $all", secret in all)
            }
            nothingLeads("open", open + port)
            assertEquals("Eins", words()[android.media.MediaMetadata.METADATA_KEY_TITLE])
            LibraryLock.lock(context)
            waitFor("neutral words") { context.getString(R.string.media_hidden_playing) in words().values }
            nothingLeads("locked", locked + port)
            assertTrue("it goes on", isPlaying())
            // Somebody who comes now
            main { browser!!.release() }
            browser = connect()
            nothingLeads("later", locked + port)
        }
    }

    /** All that is in a bundle, also in those within it. */
    @Suppress("DEPRECATION")
    private fun textOf(value: Any?): String = when (value) {
        is android.os.Bundle -> value.keySet().joinToString { "$it=${textOf(value.get(it))}" }
        is Iterable<*> -> value.joinToString(transform = ::textOf)
        is Array<*> -> value.joinToString(transform = ::textOf)
        else -> value.toString()
    }

    /** The player only gets a number, and has to find the station and its kind all the same. */
    @Test
    fun everyKindOfStreamPlaysWithoutItsAddress() {
        browser = connect()
        own.logIn(PASSWORD)
        AssetServer(test.context).use { server ->
            for ((i, path) in listOf("a.mp3", "a.ogg", "hls/live.m3u8", "hls4/live.m3u8", "dash/live.mpd", "a.aac").withIndex()) {
                val name = ALL[i % 2]
                change(name, "${server.url}/$path")
                playStation(name)
                waitFor(path) { isPlaying() || main { browser!!.currentPosition } > 0 }
                assertEquals(path, null, main { browser!!.playerError })
                assertTrue(path, server.asked.any { path in it })
                main { browser!!.stop() }
            }
            // The same station at another address: not what is loaded already
            change("Eins", "${server.url}/a.mp3")
            playStation("Eins")
            waitFor("the first") { isPlaying() }
            server.asked.clear()
            change("Eins", "${server.url}/a.ogg")
            playStation("Eins")
            waitFor("the other address") { server.asked.any { "a.ogg" in it } }
        }
    }

    /** The name of a server is also in the reason why it was not reached. */
    @Test
    fun anErrorDoesNotNameTheServer() {
        browser = connect()
        own.logIn(PASSWORD)
        change("Eins", "http://verraten.invalid/geheim")
        playStation("Eins")
        waitFor("an error") { main { browser!!.playerError } != null }
        val error = main { browser!!.playerError!! }
        assertFalse(generateSequence<Throwable>(error) { it.cause }.joinToString { "$it" }, generateSequence<Throwable>(error) { it.cause }.any { "verraten" in "$it" })
    }

    /** It stays in the session when the library is locked, where every app that may see what plays can read it. */
    @Test
    fun theErrorOfATorStationHasNoName() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        try {
            browser = connect()
            own.logIn(PASSWORD)
            runBlocking {
                RadioDatabase.getDatabase(context).radioDao().run {
                    // Nobody listens at this port.
                    updateStation(getAllStationsSync().first { it.name == "Eins" }.copy(streamUrl = "http://127.0.0.1:9/", useProxy = true, proxyType = "TOR", proxyHost = "127.0.0.1", proxyPort = 9))
                }
            }
            playStation("Eins")
            waitFor("an error") { main { browser!!.playerError } != null }
            assertEquals(context.getString(R.string.route_tor_failed), main { browser!!.playerError!!.message })
        } finally {
            PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, false)
        }
    }

    /** Nothing of a picture is on the disk, not even for a moment. */
    @Test
    fun aPictureForTheCarIsNeverAFile() {
        browser = connect()
        own.logIn(PASSWORD)
        val uri = children(children(main { browser!!.getLibraryRoot(null) }.await().value!!.mediaId).last().mediaId).first().mediaMetadata.artworkUri!!
        val made = java.util.Collections.synchronizedList(mutableListOf<String>())
        @Suppress("DEPRECATION") val watch = object : android.os.FileObserver(context.cacheDir.path, CREATE) {
            override fun onEvent(event: Int, path: String?) { made += path.orEmpty() }
        }
        watch.startWatching()
        try {
            repeat(5) {
                val picture = context.contentResolver.openInputStream(uri)!!.use(android.graphics.BitmapFactory::decodeStream)
                assertTrue(picture.width > 50)
            }
            // One that goes away in the middle
            context.contentResolver.openInputStream(uri)!!.use { it.read() }
            Thread.sleep(500)
        } finally {
            watch.stopWatching()
        }
        assertEquals(emptyList<String>(), made.filter { it.startsWith("car") })
    }

    private fun waitFor(what: String, isThere: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000
        while (!isThere()) {
            assertTrue("Waited too long for $what: ${titles().map { it.title }}", System.nanoTime() < end)
            Thread.sleep(200)
        }
    }

    private companion object {
        const val PASSWORD = "nur ein Test"
        val ALL = listOf("Eins", "Zwei")
    }
}
