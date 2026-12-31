package com.opensource.i2pradio.auto

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.ResultReceiver
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.TimeQuestions
import com.opensource.i2pradio.ui.TimeQuestions.wasAskedForAPart
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.writeSettings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A real media browser at the real service, as Android Auto uses it. Every station has the address
 * of a server on this device, so one that is played or shown past its proxy is seen there.
 */
class CarTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val library = RadioRepository(context)
    private val logo = ByteArrayOutputStream().also {
        Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()
    @Volatile private var logoTakes = 0L
    private val server = LocalServer.radio(page = { if ("logo" in it) logo.also { Thread.sleep(logoTakes) } else null })
    private val rulesBefore = PreferencesHelper.getForceFlags(context)
    private var tor: FakeSocks? = null
    private var browser: MediaBrowser? = null
    private val ids = mutableMapOf<String, Long>()

    private fun free(port: Int) = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) } }.isFailure

    @Before
    fun setUp() {
        assumeTrue("Something listens at port 9050 or 4444", free(9050) && free(4444))
        test.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        rule(AppRule.NONE)
        PreferencesHelper.setCustomProxy(context, ProxySettings(port = 8080))
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, false)
        forget()
        fun station(name: String, type: ProxyType, port: Int = 0, liked: Boolean = false) = RadioStation(
            name = name, streamUrl = "${server.url}/$name.wav", genre = GENRE, proxyType = type.name, useProxy = type != ProxyType.NONE,
            proxyHost = if (port == 0) "" else "127.0.0.1", proxyPort = port, isLiked = liked, coverArtUri = "${server.url}/logo-$name.png"
        )
        for (station in listOf(
            station(DIRECT, ProxyType.NONE, liked = true), station(SECOND, ProxyType.NONE),
            station(TOR, ProxyType.TOR, 9050, liked = true), station(I2P, ProxyType.I2P, 4444), station(OWN, ProxyType.CUSTOM, 9),
            // Its type does not say what it is.
            station(ONION, ProxyType.NONE).copy(streamUrl = "http://abcdefghij.onion/live.wav")
        )) ids[station.name] = runBlocking { library.insertStation(station) }
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, true)
    }

    @After
    fun tearDown() {
        main { browser?.release() }
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, false)
        PreferencesHelper.setForceFlags(context, rulesBefore)
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, false)
        forget()
        writeSettings(context)
        tor?.close()
        server.close()
    }

    private fun rule(rule: AppRule) = PreferencesHelper.setForceFlags(context, rule.flags)
    private fun forget() = runBlocking { RadioDatabase.getDatabase(context).radioDao().run { deleteAll(getAllStationsSync().filter { it.genre == GENRE }.map { it.id }) } }
    private fun addMany(count: Int) = runBlocking {
        library.importStations((1..count).map { RadioStation(name = "Long $it", streamUrl = "${server.url}/long$it.wav", genre = GENRE, proxyType = ProxyType.NONE.name) }, replaceExisting = false)
    }

    private fun <T> main(what: () -> T): T {
        var value: Result<T>? = null
        test.runOnMainSync { value = runCatching(what) }
        return value!!.getOrThrow()
    }

    private fun <T> ListenableFuture<T>.await(): T = get(20, TimeUnit.SECONDS)
    private val component = ComponentName(context, DeutsiaMediaLibraryService::class.java)

    private fun connect() = main { MediaBrowser.Builder(context, SessionToken(context, component)).buildAsync() }.await().also { browser = it }

    private fun wait(what: String, seconds: Int = 20, done: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!done()) {
            if (System.currentTimeMillis() > end) throw AssertionError("$what never came: ${main { browser?.run { "$playbackState $playerError ${mediaMetadata.title}" } }}")
            Thread.sleep(50)
        }
    }

    private fun children(node: String): List<MediaItem> = main { browser!!.getChildren(node, 0, 1000, null) }.await().value.orEmpty()
    private fun names(node: String) = children(node).map { it.mediaMetadata.title.toString() }.filter { it in ids }

    private fun play(name: String) = main {
        browser!!.run {
            setMediaItem(MediaItem.Builder().setMediaId("station:${ids[name]}").build())
            prepare()
            play()
        }
    }

    /** Android 7 has no channels. */
    private fun Notification.isOfThePlayer() = Build.VERSION.SDK_INT < 26 || channelId == DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID

    private fun plays() = main { browser!!.isPlaying }
    private fun streams() = server.paths.filter { it.endsWith(".wav") }

    @Test
    fun withoutTheSecondConsentOnlyDirectStationsAreThere() {
        connect()
        assertEquals(listOf(R.string.auto_node_favorites, R.string.auto_node_all_stations).map(context::getString), children("root").map { it.mediaMetadata.title.toString() })
        assertEquals(listOf(DIRECT, SECOND), names("all_stations"))
        assertEquals(listOf(DIRECT), names("favorites"))
        // Not even by asking for it, as from an old list.
        for (name in listOf(TOR, I2P, OWN, ONION)) {
            assertNull(name, main { browser!!.getItem("station:${ids[name]}") }.await().value)
            play(name)
            Thread.sleep(1_000)
            assertFalse(name, plays())
        }
        assertEquals(emptyList<String>(), streams())
    }

    @Test
    fun withTheSecondConsentAllAreThere() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        connect()
        assertEquals(listOf(DIRECT, SECOND, TOR, I2P, OWN, ONION), names("all_stations"))
        assertEquals(listOf(DIRECT, TOR), names("favorites"))
    }

    @Test
    fun aLongListHasFolders() {
        addMany(700)
        connect()
        val folders = children("all_stations")
        assertTrue(folders.size in 3..4 && folders.all { it.mediaMetadata.isBrowsable == true })
        assertEquals("1 – 300", folders[0].mediaMetadata.title.toString())
        val all = folders.flatMap { children(it.mediaId) }
        assertTrue(folders.dropLast(1).all { children(it.mediaId).size == 300 })
        assertEquals(all.size, all.map { it.mediaId }.distinct().size)
        assertEquals(700, all.count { it.mediaMetadata.title!!.startsWith("Long ") })
        assertEquals(folders[1].mediaMetadata.title, main { browser!!.getItem(folders[1].mediaId) }.await().value!!.mediaMetadata.title)
        // Few favorites stay a list.
        assertEquals(listOf(DIRECT), names("favorites"))
    }

    /** An import can change every station that waits, and each change sends the whole queue to everybody. */
    @Test
    fun manyChangesInTheLibraryAreOneForTheQueue() {
        addMany(300)
        val older = connectOlder()
        connect()
        play(SECOND)
        wait("The sound") { plays() && queue().size >= 302 }
        val changes = AtomicInteger()
        val controls = main { MediaControllerCompat(context, older.sessionToken) }
        val ear = object : MediaControllerCompat.Callback() {
            override fun onQueueChanged(queue: MutableList<MediaSessionCompat.QueueItem>?) { changes.incrementAndGet() }
        }
        main { controls.registerCallback(ear) }
        val before = queue()
        runBlocking {
            // Every second one is gone, the others are somewhere else.
            RadioDatabase.getDatabase(context).run {
                openHelper.writableDatabase.execSQL("UPDATE radio_stations SET streamUrl = streamUrl || '?new' WHERE name LIKE 'Long %'")
                radioDao().deleteAll(library.getAllStationsSync().filter { it.name.startsWith("Long ") && it.name.last().digitToInt() % 2 == 0 }.map { it.id })
            }
        }
        wait("The new queue") { queue().size == before.size - 150 }
        Thread.sleep(1_000)
        assertTrue("${changes.get()} changes", changes.get() in 1..5)
        assertTrue(plays())
        assertEquals(before.filter { it in queue() }, queue())
        assertEquals(1, streams().count { SECOND in it })
        main { controls.unregisterCallback(ear); older.disconnect() }
    }

    @Test
    fun theListCanBeAskedForInPages() {
        connect()
        val all = children("all_stations").map { it.mediaId }
        fun page(number: Int, size: Int) = main { browser!!.getChildren("all_stations", number, size, null) }.await().value.orEmpty().map { it.mediaId }
        assertEquals(all.take(1), page(0, 1))
        assertEquals(all.drop(1).take(1), page(1, 1))
        assertEquals(emptyList<String>(), page(1, 1000))
        assertEquals(all, page(0, Int.MAX_VALUE))
    }

    /** Android drops the service of a component that is switched off without telling it, so its session is still there. */
    @Test
    fun switchedOffAndOnAgainItAnswersAgain() {
        connect()
        val first = browser!!
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, false)
        wait("The end of the service") { main { !first.isConnected } }
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, true)
        connect()
        assertEquals(listOf(DIRECT, SECOND), names("all_stations"))
        // Another app is told that it may not, and not that there is nothing.
        val art = children("all_stations").first { it.mediaMetadata.title.toString() == DIRECT }.mediaMetadata.artworkUri
        assertEquals("SecurityException", stranger("browse", picture = art).getString("picture"))
    }

    @Test
    fun aDirectStationPlaysAndSkipsToTheNext() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        connect()
        play(DIRECT)
        wait("The sound") { plays() }
        wait("The route") { main { browser!!.mediaMetadata.artist } == context.getString(R.string.way_direct) }
        assertEquals(DIRECT, main { browser!!.mediaMetadata.title.toString() })
        main { browser!!.seekToNextMediaItem() }
        wait("The next one") { plays() && main { browser!!.mediaMetadata.title.toString() } == SECOND }
        // Skipping never leads to a station with a proxy.
        val queue = main { (0 until browser!!.mediaItemCount).map { browser!!.getMediaItemAt(it).mediaId } }
        assertFalse(listOf(TOR, I2P, OWN, ONION).any { "station:${ids[it]}" in queue })
    }

    /** All direct stations are in the queue, also those that can't be played. */
    @Test
    fun aStationOfAnUnknownKindLeavesTheOthersAlone() {
        for (url in listOf("rtsp://127.0.0.1/live", "${server.url}/live.ism/manifest", "ssai://live", "nonsense")) runBlocking {
            library.insertStation(RadioStation(name = url, streamUrl = url, genre = GENRE, proxyType = ProxyType.NONE.name)).let { ids[url] = it }
        }
        connect()
        play(DIRECT)
        wait("The sound") { plays() }
        assertEquals(6, queue().count { id -> ids.values.any { "station:$it" == id } })
        play("rtsp://127.0.0.1/live")
        wait("The error") { main { browser!!.playerError } != null }
        play(DIRECT)
        wait("The sound again") { plays() }
    }

    /** The player library would ask Google's time server, directly, whatever the route of the station is. */
    @Test
    fun aLiveDashStationAsksNoTimeServer() {
        for (timing in listOf("", TimeQuestions.NTP)) {
            TimeQuestions.begin()
            TimeQuestions.station(timing).use { station ->
                edit(DIRECT) { it.copy(streamUrl = "${station.url}/live.mpd") }
                if (browser == null) connect()
                play(DIRECT)
                wait("A part") { station.wasAskedForAPart }
                main { browser!!.stop() }
            }
            assertEquals("Asked a time server: $timing", 0, TimeQuestions.count)
        }
    }

    @Test
    fun withoutTorAndI2PNothingGoesDirect() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        connect()
        for (name in listOf(TOR, I2P, OWN, ONION)) {
            // After one that is direct, whose route must not stay.
            play(DIRECT)
            wait("The sound") { plays() }
            val before = streams().size
            play(name)
            wait("The refusal of $name") { main { browser!!.playerError } != null }
            assertFalse(plays())
            assertEquals(name, before, streams().size)
        }
        assertFalse(streams().any { TOR in it || I2P in it || OWN in it })
    }

    @Test
    fun theCarIsToldThatTorIsMissing() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        connect()
        play(TOR)
        wait("The refusal") { main { browser!!.playerError } != null }
        assertEquals(context.getString(R.string.mini_needs_tor, TOR), main { browser!!.playerError!!.message })
    }

    @Test
    fun aTorStationPlaysThroughTorAndEndsWithItsConsent() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        val socks = FakeSocks(9050, server.url.substringAfterLast(':').toInt()).also { tor = it }
        connect()
        play(TOR)
        wait("The sound") { plays() }
        wait("The route") { main { browser!!.mediaMetadata.artist } == context.getString(R.string.sheet_through_tor) }
        assertEquals(socks.asked.size, server.visits.get())
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, false)
        wait("The end") { !plays() && main { browser!!.mediaItemCount } == 0 }
        assertEquals(listOf(DIRECT, SECOND), names("all_stations"))
    }

    /** Neither the way nor the song is true of a station that is silent. */
    @Test
    fun throughTorIsOnlySaidWhileItPlays() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        val through = context.getString(R.string.sheet_through_tor)
        fun says() = main { browser!!.mediaMetadata.artist?.toString().orEmpty() }
        tor = FakeSocks(9050, server.url.substringAfterLast(':').toInt())
        connect()
        play(TOR)
        wait("The route") { says() == through }
        main { browser!!.pause() }
        wait("The end of the words") { !plays() && says() == GENRE }
        main { browser!!.play() }
        wait("The route again") { plays() && says() == through }
        // What is loaded would still play for a while.
        main { browser!!.pause() }
        tor!!.close()
        main { browser!!.play() }
        wait("The refusal") { main { browser!!.playerError } != null }
        wait("The end of the words") { says() == GENRE }
        assertEquals(context.getString(R.string.mini_needs_tor, TOR), main { browser!!.playerError!!.message })
    }

    @Test
    fun aStationThatIsGoneIsNotTheFaultOfTor() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        LocalServer.status(404).use { gone ->
            val socks = FakeSocks(9050, gone.url.substringAfterLast(':').toInt()).also { tor = it }
            connect()
            play(TOR)
            wait("The error") { main { browser!!.playerError } != null }
            assertTrue("Tor carried it", socks.asked.isNotEmpty())
            assertFalse(main { browser!!.playerError!!.message } == context.getString(R.string.mini_needs_tor, TOR))
        }
    }

    private fun edit(name: String, how: (RadioStation) -> RadioStation) = runBlocking {
        library.updateStation(how(library.getStationById(ids[name]!!)!!))
    }
    private fun throughTor(station: RadioStation) =
        station.copy(proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 9050)
    private fun queue() = main { (0 until browser!!.mediaItemCount).map { browser!!.getMediaItemAt(it).mediaId } }

    @Test
    fun aWaitingStationThatWasMovedToTorIsNotPlayedDirectly() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        connect()
        play(DIRECT)
        wait("The sound") { plays() }
        // At once, before the queue can follow.
        edit(SECOND, ::throughTor)
        main { browser!!.seekToNextMediaItem() }
        wait("The new queue") { "station:${ids[SECOND]}" !in queue() || main { browser!!.playerError } != null }
        Thread.sleep(2_000)
        assertFalse(streams().any { SECOND in it })
    }

    @Test
    fun aPlayingStationThatWasMovedToTorGoesOnThroughTorOrEnds() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        val socks = FakeSocks(9050, server.url.substringAfterLast(':').toInt()).also { tor = it }
        connect()
        play(DIRECT)
        wait("The sound") { plays() }
        val direct = streams().size
        edit(DIRECT, ::throughTor)
        wait("The new route") { plays() && main { browser!!.mediaMetadata.artist } == context.getString(R.string.sheet_through_tor) }
        assertEquals("Nothing came past Tor", socks.asked.size, streams().size - direct)
        assertEquals(listOf("station:${ids[DIRECT]}"), queue())
        // Without the consent for such stations the same change ends it.
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, false)
        play(SECOND)
        wait("The sound") { plays() }
        val before = streams().size
        edit(SECOND, ::throughTor)
        wait("The end") { !plays() && "station:${ids[SECOND]}" !in queue() }
        assertEquals(before, streams().size)
    }

    @Test
    fun aPlayingStationWithANewAddressGoesOnThere() {
        connect()
        play(DIRECT)
        wait("The sound") { plays() }
        edit(DIRECT) { it.copy(streamUrl = "${server.url}/moved.wav") }
        wait("The new address") { plays() && streams().last() == "/moved.wav" }
        assertTrue("station:${ids[SECOND]}" in queue())
        runBlocking { library.deleteStation(library.getStationById(ids[DIRECT]!!)!!) }
        wait("The end") { !plays() && "station:${ids[DIRECT]}" !in queue() }
    }

    /** The lock screen shows this notification, and the session too if it is one for media. */
    @Test
    fun hiddenNamesAreNotInTheNotificationEither() {
        val before = PreferencesHelper.hidesNamesOnLockScreen(context)
        fun posted() = context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification }
            .firstOrNull { it.isOfThePlayer() && it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
        fun title() = posted()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        fun isPlain() = posted()?.run {
            title() == context.getString(R.string.media_hidden_playing) && getLargeIcon() == null &&
                // media3 always adds the session, but Android only looks at it behind this style.
                extras.getString(Notification.EXTRA_TEMPLATE) == null && extras.keySet().none { DIRECT in extras.get(it).toString() }
        } == true
        try {
            PreferencesHelper.setHidesNamesOnLockScreen(context, true)
            // Longer than everything else, so that nothing new comes after the picture.
            logoTakes = 2_000
            connect()
            play(DIRECT)
            wait("The sound") { plays() }
            wait("The logo") { server.paths.any { "logo-$DIRECT" in it } }
            Thread.sleep(4_000)
            assertTrue(posted()!!.run { "$this ${extras.keySet().map { it to extras.get(it) }} ${getLargeIcon()}" }, isPlain())
            // Without anything new from the player.
            PreferencesHelper.setHidesNamesOnLockScreen(context, false)
            wait("The name and the picture") { title() == DIRECT && posted()?.getLargeIcon() != null }
            PreferencesHelper.setHidesNamesOnLockScreen(context, true)
            wait("The neutral words") { isPlain() }
            Thread.sleep(2_000)
            assertTrue(posted()!!.run { "$this ${extras.keySet().map { it to extras.get(it) }} ${getLargeIcon()}" }, isPlain())
        } finally {
            PreferencesHelper.setHidesNamesOnLockScreen(context, before)
        }
    }

    /**
     * Android's own media panel dismisses a notification that was one for media and is not any more,
     * as soon as it has seen the first. The station would play on without any.
     */
    @Test
    fun hidingTheNamesOfAStationThatPlaysLeavesItsNotification() {
        val before = PreferencesHelper.hidesNamesOnLockScreen(context)
        fun posted() = context.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.packageName == context.packageName }
            .map { it.notification }.filter { it.isOfThePlayer() && it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
        fun titles() = posted().map { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() }
        val hidden = context.getString(R.string.media_hidden_playing)
        try {
            PreferencesHelper.setHidesNamesOnLockScreen(context, false)
            connect()
            play(DIRECT)
            wait("The sound") { plays() }
            for (round in 1..2) {
                wait("The name") { titles() == listOf(DIRECT) }
                // The panel takes up to a second to read it.
                Thread.sleep(3_000)
                assertEquals("With names, round $round", listOf(DIRECT), titles())
                PreferencesHelper.setHidesNamesOnLockScreen(context, true)
                wait("The neutral words") { titles() == listOf(hidden) }
                Thread.sleep(3_000)
                assertEquals("Without names, round $round", listOf(hidden), titles())
                PreferencesHelper.setHidesNamesOnLockScreen(context, false)
            }
            // The one that does not stand any more must not come back with the names when it stops.
            wait("The name") { titles() == listOf(DIRECT) }
            main { browser!!.pause() }
            wait("The silence") { !plays() }
            PreferencesHelper.setHidesNamesOnLockScreen(context, true)
            wait("No name") { titles().none { it == DIRECT } }
            Thread.sleep(1_000)
            assertTrue(titles().toString(), titles().none { it == DIRECT })
        } finally {
            PreferencesHelper.setHidesNamesOnLockScreen(context, before)
        }
    }

    @Test
    fun aRuleForTheWholeAppEndsEverything() {
        connect()
        play(DIRECT)
        wait("The sound") { plays() }
        rule(AppRule.TOR)
        wait("The end") { !main { browser!!.isConnected && browser!!.isPlaying } }
        val visits = streams().size
        if (main { browser!!.isConnected }) {
            assertEquals(emptyList<String>(), names("all_stations"))
            play(DIRECT)
        }
        Thread.sleep(2_000)
        assertEquals(visits, streams().size)
    }

    @Test
    fun picturesComeFromTheAppAndNeverPastTor() {
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true)
        connect()
        val art = children("all_stations").filter { it.mediaMetadata.title.toString() in ids }.associate { it.mediaMetadata.title.toString() to it.mediaMetadata.artworkUri!! }
        assertEquals(setOf("content"), art.values.map { it.scheme }.toSet())
        // The list alone loads nothing.
        assertEquals(0, server.visits.get())
        for (name in listOf(TOR, I2P, ONION)) {
            val plate = picture(art[name]!!)!!
            assertEquals(plate.width, plate.height)
            assertFalse("The logo cannot be there", plate.getPixel(plate.width / 2, plate.height / 2) == Color.RED)
        }
        assertEquals("Without Tor and I2P nothing is loaded", 0, server.visits.get())
        assertEquals(Color.RED, picture(art[DIRECT]!!)!!.run { getPixel(width / 2, height / 2) })
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, false)
        assertNull("The consent was taken back", picture(art[TOR]!!))
        assertNotNull(picture(art[SECOND]!!))
        rule(AppRule.TOR)
        assertNull(picture(art[SECOND]!!))
    }

    private fun picture(uri: Uri): Bitmap? = try {
        context.contentResolver.openInputStream(uri)?.use(BitmapFactory::decodeStream)
    } catch (e: java.io.FileNotFoundException) {
        null
    }

    /** Android Auto itself still speaks the older language of the two. */
    private fun connectOlder(): MediaBrowserCompat {
        var connected = false
        val old = main {
            MediaBrowserCompat(context, component, object : MediaBrowserCompat.ConnectionCallback() {
                override fun onConnected() { connected = true }
            }, null).apply { connect() }
        }
        wait("The older browser") { connected }
        return old
    }

    @Test
    fun theOlderBrowserFindsAndPlaysAStation() {
        val old = connectOlder()
        try {
            var found: List<MediaBrowserCompat.MediaItem>? = null
            main {
                old.subscribe("all_stations", object : MediaBrowserCompat.SubscriptionCallback() {
                    override fun onChildrenLoaded(parentId: String, children: List<MediaBrowserCompat.MediaItem>) { found = children }
                })
            }
            wait("The stations") { found != null }
            val item = found!!.first { it.description.title == DIRECT }
            assertEquals("content", item.description.iconUri!!.scheme)
            assertFalse(found!!.any { it.description.title == TOR })
            val controls = main { MediaControllerCompat(context, old.sessionToken) }
            main { controls.transportControls.playFromMediaId(item.mediaId, null) }
            wait("The sound") { main { controls.playbackState?.state } == PlaybackStateCompat.STATE_PLAYING }
            assertEquals(DIRECT, main { controls.metadata.description.title.toString() })
            main { controls.transportControls.stop() }
        } finally {
            main { old.disconnect() }
        }
    }

    @Test
    fun theOlderBrowserHasTheArtistInTheSecondLineAndNoTime() {
        LocalServer.radioWithSong("Chris Rea - The Road to Hell").use { station ->
            edit(DIRECT) { it.copy(streamUrl = "${station.url}/live") }
            val old = connectOlder()
            try {
                val controls = main { MediaControllerCompat(context, old.sessionToken) }
                fun title() = main { controls.metadata?.description?.title?.toString() }
                fun second() = main { controls.metadata?.description?.subtitle?.toString() }
                main { controls.transportControls.playFromMediaId("station:${ids[DIRECT]}", null) }
                wait("The song") { title() == "The Road to Hell" }
                wait("The sound") { main { controls.playbackState?.state } == PlaybackStateCompat.STATE_PLAYING }
                assertEquals(context.getString(R.string.media_three, "Chris Rea", DIRECT, context.getString(R.string.way_direct)), second())
                Thread.sleep(4_000)
                assertEquals(PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, main { controls.playbackState.position })
                assertFalse(main { controls.metadata.containsKey(MediaMetadataCompat.METADATA_KEY_DURATION) })
                main { controls.transportControls.pause() }
                wait("The end of the song") { title() == DIRECT }
                assertEquals(GENRE, second())
                assertEquals(PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, main { controls.playbackState.position })
                // Anything else, and the car closes the player.
                assertEquals(PlaybackStateCompat.STATE_PAUSED, main { controls.playbackState.state })
                main { controls.transportControls.play() }
                wait("The song again") { title() == "The Road to Hell" }
                assertEquals("A new connection", 2, station.visits.get())
            } finally {
                main { old.disconnect() }
            }
        }
    }

    @Test
    fun aFileWithALengthKeepsItsTime() {
        LocalServer.file(seconds = 60).use { station ->
            edit(DIRECT) { it.copy(streamUrl = "${station.url}/show.mp3") }
            val old = connectOlder()
            try {
                val controls = main { MediaControllerCompat(context, old.sessionToken) }
                fun position() = main { controls.playbackState.position }
                main { controls.transportControls.playFromMediaId("station:${ids[DIRECT]}", null) }
                wait("The sound") { main { controls.playbackState?.state } == PlaybackStateCompat.STATE_PLAYING }
                wait("The length") { main { controls.metadata.getLong(MediaMetadataCompat.METADATA_KEY_DURATION) } in 55_000..65_000 }
                wait("The position") { position() in 2_000..30_000 }
                main { controls.transportControls.pause() }
                wait("The pause") { main { controls.playbackState.state } != PlaybackStateCompat.STATE_PLAYING }
                assertTrue("The position after the pause: ${position()}", position() in 1_000..30_000)
            } finally {
                main { old.disconnect() }
            }
        }
    }

    /** It must be the same one again, although another would be next in the list. */
    @Test
    fun aStationThatHangsUpIsAskedAgain() {
        LocalServer.shortRadio(seconds = 3).use { station ->
            edit(DIRECT) { it.copy(streamUrl = "${station.url}/live") }
            connect()
            play(DIRECT)
            wait("The sound") { plays() }
            wait("The same station again", 30) { station.visits.get() >= 3 && plays() }
            assertEquals("station:${ids[DIRECT]}", main { browser!!.currentMediaItem!!.mediaId })
            // The end of the wait is a pause, and nothing comes back by itself.
            main { browser!!.pause() }
            val visits = station.visits.get()
            Thread.sleep(8_000)
            assertEquals(visits, station.visits.get())
        }
    }

    @Test
    fun afterADeadStationTheNextOnePlays() {
        LocalServer.status(404).use { gone ->
            edit(DIRECT) { it.copy(streamUrl = "${gone.url}/live") }
            connect()
            play(DIRECT)
            wait("The error") { main { browser!!.playerError } != null }
            main { browser!!.seekToNextMediaItem() }
            wait("The next one") { plays() && main { browser!!.mediaMetadata.title.toString() } == SECOND }
        }
    }

    /** Its station is gone in the middle of the sound, and it waits for the next try. */
    private fun lose() {
        LocalServer.shortRadio(seconds = 4).use { station ->
            edit(DIRECT) { it.copy(streamUrl = "${station.url}/live") }
            connect()
            play(DIRECT)
            wait("The sound") { plays() }
        }
        wait("The loss") { main { browser!!.playbackState == Player.STATE_BUFFERING } && !plays() }
        // Nobody answers the first try, which takes some seconds itself.
        wait("The first try") { main { browser!!.isLoading } }
    }

    /** Until the next try. */
    private fun waitForNextWait() = wait("The next wait") { !main { browser!!.isLoading } }

    @Test
    fun theNotificationStaysWhileItWaits() {
        lose()
        val manager = context.getSystemService(NotificationManager::class.java)
        repeat(30) {
            assertTrue(manager.activeNotifications.any { it.notification.isOfThePlayer() })
            assertEquals(Player.STATE_BUFFERING, main { browser!!.playbackState })
            Thread.sleep(200)
        }
    }

    /** Android Auto reads the state from the older session, which is told of every step at once. */
    @Test
    fun aNewTryIsNoErrorAndNoEnd() {
        lose()
        waitForNextWait()
        val old = connectOlder()
        val states = LinkedBlockingQueue<Int>()
        val callback = object : MediaControllerCompat.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackStateCompat?) { state?.let { states += it.state } }
        }
        val controls = main { MediaControllerCompat(context, old.sessionToken).also { it.registerCallback(callback, Handler(Looper.getMainLooper())) } }
        try {
            repeat(2) {
                wait("The next try") { main { browser!!.isLoading } }
                waitForNextWait()
            }
            assertTrue("Nothing was told", states.isNotEmpty())
            assertEquals(setOf(PlaybackStateCompat.STATE_BUFFERING), states.toSet())
        } finally {
            main {
                controls.unregisterCallback(callback)
                old.disconnect()
            }
        }
    }

    @Test
    fun whileItWaitsAnotherAppCanTakeTheSound() {
        lose()
        waitForNextWait()
        anotherAppTakesTheSound()
    }

    @Test
    fun whileItTriesAgainAnotherAppCanTakeTheSound() {
        lose()
        anotherAppTakesTheSound()
    }

    @Suppress("DEPRECATION")
    private fun anotherAppTakesTheSound() {
        val audio = context.getSystemService(AudioManager::class.java)
        var lostIt = false
        val other = AudioManager.OnAudioFocusChangeListener { if (it < 0) lostIt = true }
        audio.requestAudioFocus(other, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        try {
            wait("The pause") { !main { browser!!.playWhenReady } }
            Thread.sleep(12_000)
            assertFalse(lostIt)
            assertFalse(main { browser!!.playWhenReady })
            assertNull(main { browser!!.playerError })
        } finally {
            audio.abandonAudioFocus(other)
        }
    }

    /** The player itself waits for ever for its next byte. */
    @Test
    fun aStationThatHasGoneSilentIsHungUpOnWithTheStop() {
        val ended = AtomicInteger()
        LocalServer.mutedRadio(seconds = 3, onEnd = ended::incrementAndGet).use { station ->
            edit(DIRECT) { it.copy(streamUrl = "${station.url}/live") }
            connect()
            play(DIRECT)
            wait("The silence") { main { browser!!.playbackState == Player.STATE_BUFFERING && browser!!.currentPosition != 0L } && station.visits.get() == 1 }
            Thread.sleep(5_000)
            assertEquals(0, ended.get())
            main { browser!!.stop() }
            wait("The end of the connection") { ended.get() == 1 }
        }
    }

    @Test
    fun stopEndsTheWait() {
        lose()
        waitForNextWait()
        main { browser!!.stop() }
        wait("The end") { !main { browser!!.playWhenReady } }
        Thread.sleep(12_000)
        assertFalse(main { browser!!.playWhenReady || browser!!.playbackState == Player.STATE_BUFFERING })
    }

    @Test
    fun deletingADeadStationStartsNoOther() {
        LocalServer.status(404).use { gone ->
            edit(DIRECT) { it.copy(streamUrl = "${gone.url}/live") }
            connect()
            play(DIRECT)
            wait("The error") { main { browser!!.playerError } != null }
            runBlocking { library.deleteStation(library.getStationById(ids[DIRECT]!!)!!) }
            wait("The end") { "station:${ids[DIRECT]}" !in queue() }
            Thread.sleep(3_000)
            assertFalse(plays())
            assertEquals(emptyList<String>(), streams())
        }
    }

    @Test
    fun aPlaylistPlaysToo() {
        LocalServer.bytes("audio/x-scpls", "[playlist]\nFile1=${server.url}/$DIRECT.wav\n".toByteArray()).use { list ->
            edit(DIRECT) { it.copy(streamUrl = "${list.url}/live.pls") }
            connect()
            play(DIRECT)
            wait("The sound") { plays() }
            assertEquals(listOf("/$DIRECT.wav"), streams())
        }
    }

    /** Three parts of a live stream that goes on, under the address [list]. */
    private fun hlsRadio(list: String): LocalServer {
        val part = ByteArrayOutputStream().also { out ->
            repeat(2 * 44_100 / 1152) { out.write(ByteArray(417).also { byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0).copyInto(it) }) }
        }.toByteArray()
        val start = System.currentTimeMillis()
        return LocalServer(page = { path ->
            if (path != list) part else {
                val first = (System.currentTimeMillis() - start) / 2_000
                (first..first + 5).joinToString("", "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:$first\n") { "#EXTINF:2,\n/part$it.mp3\n" }.toByteArray()
            }
        }) { }
    }

    /** The phone plays them all. */
    @Test
    fun hlsPlaysUnderAnyAddress() {
        connect()
        for (list in listOf("/live.pls", "/live.m3u", "/live", "/pointer.pls")) hlsRadio(if (list == "/pointer.pls") "/live.m3u8" else list).use { station ->
            LocalServer.bytes("audio/x-scpls", "[playlist]\nFile1=${station.url}/live.m3u8\n".toByteArray()).use { pointer ->
                edit(DIRECT) { it.copy(streamUrl = if (list == "/pointer.pls") pointer.url + list else station.url + list) }
                play(DIRECT)
                wait("The sound of $list") { plays() }
                assertEquals("station:${ids[DIRECT]}", main { browser!!.currentMediaItem!!.mediaId })
                assertEquals("Only once in the queue", queue().distinct(), queue())
                Thread.sleep(6_000)
                assertTrue(list, plays())
                main { browser!!.pause() }
            }
        }
    }

    /** It is loaded while the file before it still plays. */
    @Test
    fun hlsAfterAFileIsFoundBeforeItPlays() {
        LocalServer.file(seconds = 15).use { file ->
            hlsRadio("/live").use { station ->
                edit(DIRECT) { it.copy(streamUrl = "${file.url}/show.mp3") }
                edit(SECOND) { it.copy(streamUrl = "${station.url}/live") }
                connect()
                play(DIRECT)
                wait("The next one ahead", 12) { "/live" in station.paths }
                assertEquals("station:${ids[DIRECT]}", main { browser!!.currentMediaItem!!.mediaId })
                wait("The sound of the next one", 30) { plays() && main { browser!!.currentMediaItem!!.mediaId } == "station:${ids[SECOND]}" }
                assertEquals("Only once in the queue", queue().distinct(), queue())
                // Other tests may have left stations before them.
                assertEquals(listOf(DIRECT, SECOND).map { "station:${ids[it]}" }, queue().takeLast(2))
                Thread.sleep(6_000)
                assertTrue(plays())
            }
        }
    }

    /** A playlist is asked for about every two seconds here, and once more at the start. */
    @Test
    fun hlsWithTheEndingOfAPlaylistIsNotLoadedTwice() {
        hlsRadio("/live.m3u").use { station ->
            edit(DIRECT) { it.copy(streamUrl = "${station.url}/live.m3u", hlsHint = true) }
            connect()
            play(DIRECT)
            wait("The sound") { plays() }
            val before = station.paths.count { it == "/live.m3u" }
            Thread.sleep(10_000)
            val asked = station.paths.count { it == "/live.m3u" } - before
            assertTrue("Asked $asked times", asked in 2..7)
        }
    }

    /** Its session is gone with the process. Android ends the app if such a start is not answered. */
    @Test
    fun theButtonOfAnOldNotificationEndsNothing() {
        val old = Intent(Intent.ACTION_MEDIA_BUTTON, Uri.parse("androidx.media3.session.MediaSessionService/old"))
            .setComponent(component).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        ContextCompat.startForegroundService(context, old)
        // The end would come after five to thirty seconds.
        Thread.sleep(35_000)
        connect()
        assertFalse(plays())
        assertEquals(listOf(DIRECT, SECOND), names("all_stations"))
    }

    @Test
    fun aWishForNoStationLeavesWhatPlays() {
        val old = connectOlder()
        try {
            val controls = main { MediaControllerCompat(context, old.sessionToken) }
            fun plays() = main { controls.playbackState?.state } == PlaybackStateCompat.STATE_PLAYING
            main { controls.transportControls.playFromMediaId("station:${ids[DIRECT]}", null) }
            wait("The sound") { plays() }
            main { controls.transportControls.playFromMediaId("station:999999", null) }
            main { controls.transportControls.playFromSearch("some music", null) }
            Thread.sleep(3_000)
            assertTrue(plays())
            assertEquals(DIRECT, main { controls.metadata.description.title.toString() })
            assertEquals("The same connection", 1, streams().size)
        } finally {
            main { old.disconnect() }
        }
    }

    /** Asked for in #453. */
    @Suppress("DEPRECATION")
    @Test
    fun afterACallItGoesOnLive() {
        connect()
        play(DIRECT)
        wait("The sound") { plays() }
        val audio = context.getSystemService(AudioManager::class.java)
        val call = AudioManager.OnAudioFocusChangeListener { }
        audio.requestAudioFocus(call, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        try {
            wait("The silence") { !plays() }
            Thread.sleep(2_000)
            assertFalse(plays())
            assertEquals("Nothing is asked during the call", 1, streams().size)
        } finally {
            audio.abandonAudioFocus(call)
        }
        wait("The sound again") { plays() && streams().size == 2 }
        Thread.sleep(2_000)
        assertTrue(plays())
        assertEquals("One new connection", 2, streams().size)
    }

    /** The station says it only once for every connection. */
    @Suppress("DEPRECATION")
    @Test
    fun theSongIsBackWhenAnotherAppHadTheSound() {
        LocalServer.radioWithSong("Chris Rea - The Road to Hell").use { station ->
            edit(DIRECT) { it.copy(streamUrl = "${station.url}/live") }
            connect()
            fun title() = main { browser!!.mediaMetadata.title?.toString() }
            play(DIRECT)
            wait("The song") { plays() && title() == "The Road to Hell" }
            val audio = context.getSystemService(AudioManager::class.java)
            val other = AudioManager.OnAudioFocusChangeListener { }
            audio.requestAudioFocus(other, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            wait("The pause") { !main { browser!!.playWhenReady } && title() == DIRECT }
            audio.abandonAudioFocus(other)
            main { browser!!.play() }
            wait("The song again") { plays() && title() == "The Road to Hell" }
            assertEquals("Live again", 2, station.visits.get())
        }
    }

    /** What another app on the phone gets when it asks like a car. The test package is one, with its own number. */
    private fun stranger(what: String, picture: Uri? = null): Bundle {
        val answers = LinkedBlockingQueue<Bundle>()
        val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(code: Int, data: Bundle) { answers += data }
        }
        // So that it is sent as the class that both apps have.
        val parcel = Parcel.obtain().also { receiver.writeToParcel(it, 0); it.setDataPosition(0) }
        val plain = ResultReceiver.CREATOR.createFromParcel(parcel).also { parcel.recycle() }
        val intent = Intent().setComponent(ComponentName(test.context.packageName, "com.opensource.i2pradio.auto.Stranger"))
            .putExtra("what", what).putExtra("service", component).putExtra("answer", plain).putExtra("picture", picture)
        // The one before can still be about to close, and would get it then
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
        return answers.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("The other app never answered")
    }

    @Test
    fun anotherAppGetsNothing() {
        connect()
        play(DIRECT)
        wait("The sound") { plays() }
        val art = children("all_stations").first { it.mediaMetadata.title.toString() == DIRECT }.mediaMetadata.artworkUri
        val got = stranger("browse", picture = art)
        assertNotEquals(Process.myUid(), got.getInt("uid"))
        assertEquals("refused", got.getString("result"))
        assertEquals("SecurityException", got.getString("picture"))
        // It cannot start or stop anything with the button of a headset either.
        assertEquals("sent", stranger("button").getString("result"))
        Thread.sleep(2_000)
        assertTrue(plays())
        assertFalse(got.getInt("uid") in CarPictures.guests)
    }

    @Test
    fun theSystemAndTheButtonsStillWork() {
        connect()
        play(DIRECT)
        wait("The sound") { plays() }
        // The shell has the number of a part of Android, like Bluetooth. The key goes to the session that plays.
        // On Android 11 its command has no name, which ends the media library. No button is without one. Android 7 has no such command.
        fun key(name: String) = test.uiAutomation.executeShellCommand("cmd media_session dispatch $name").close()
        if (Build.VERSION.SDK_INT !in listOf(24, 25, 30)) {
            key("pause")
            wait("The pause") { !plays() }
            key("play")
            wait("The sound again") { plays() }
        }
        // The way of a headset with a wire.
        fun button(code: Int) = test.uiAutomation.executeShellCommand("input keyevent $code").close()
        button(KeyEvent.KEYCODE_MEDIA_PAUSE)
        wait("The pause by a button") { !plays() }
        button(KeyEvent.KEYCODE_MEDIA_PLAY)
        wait("The sound by a button") { plays() }
        // The buttons of the notification.
        val notification = context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification }
            .first { it.isOfThePlayer() && it.actions?.isNotEmpty() == true }
        val pause = notification.actions.first { it.title.toString().equals("pause", ignoreCase = true) }
        pause.actionIntent.send()
        wait("The pause from the notification") { !plays() }
    }

    @Test
    fun onlyPartsOfTheSystemAndTheRealAndroidAutoAreTrusted() {
        fun of(name: String, uid: Int = context.packageManager.getApplicationInfo(name, 0).uid) = CarGuests.of(context, name, uid)
        assertEquals(CarGuest.EVERYTHING, of(context.packageName))
        assertEquals(CarGuest.EVERYTHING, of("com.android.systemui"))
        assertEquals("Bluetooth", CarGuest.EVERYTHING, of("com.android.bluetooth", Process.BLUETOOTH_UID))
        // Android 7 leaves the number out of what the test itself has.
        val stranger = context.packageManager.getApplicationInfo(test.context.packageName, 0).uid
        assertEquals(CarGuest.NOBODY, of(test.context.packageName))
        // It says that it is somebody else.
        for (name in listOf(CarGuests.ANDROID_AUTO, "com.android.systemui", context.packageName, "android", "android.media.session.MediaController", ""))
            assertEquals(name, CarGuest.NOBODY, of(name, stranger))
        // Without a number only the oldest versions of Android ask, and never for the list.
        for (name in listOf("android.media.session.MediaController", "android", context.packageName))
            assertEquals(name, if (Build.VERSION.SDK_INT < 28) CarGuest.CONTROLS else CarGuest.NOBODY, of(name, -1))
        // The one in an emulator has the name, but not the key of the real one.
        val auto = runCatching { context.packageManager.getApplicationInfo(CarGuests.ANDROID_AUTO, 0).uid }.getOrNull()
        if (auto != null && context.packageManager.checkPermission(android.Manifest.permission.MEDIA_CONTENT_CONTROL, CarGuests.ANDROID_AUTO) != PackageManager.PERMISSION_GRANTED)
            assertEquals(CarGuest.NOBODY, of(CarGuests.ANDROID_AUTO, auto))
    }

    private companion object {
        const val GENRE = "CarTest"
        const val DIRECT = "Harbour"
        const val SECOND = "Second"
        const val TOR = "TorStation"
        const val I2P = "I2PStation"
        const val OWN = "OwnProxy"
        const val ONION = "OnionByAddress"
    }
}
