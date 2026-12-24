package com.opensource.i2pradio.ui.browse

import com.opensource.i2pradio.net.ProxySettings
import android.app.Application
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.AppDirectories
import com.opensource.i2pradio.data.PlayHistory
import com.opensource.i2pradio.data.PlayedRecently
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserClient
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserOfflineCatalog
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserServerManager
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserStation
import com.opensource.i2pradio.data.radioregistry.RadioRegistryClient
import com.opensource.i2pradio.tor.TorService
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.library.LibraryModel
import com.opensource.i2pradio.ui.library.OnRadio
import com.opensource.i2pradio.ui.parts.LocalLogoRoute
import com.opensource.i2pradio.ui.parts.RowNow
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Doing
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.RouteNow
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.util.SecureImageLoader
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Browse in the real app. The directories are a server on this device. */
class BrowseTest : RealAppTest() {
    private val works = AtomicBoolean(true)
    private val directories = LocalServer.radio { page(it) }
    private val library = RadioRepository(context)
    private val others = runBlocking {
        // On its first start the app would add them during the test, and ask for their logos.
        library.initializePresetStations(context)
        library.getAllStationsSync()
    }

    /** With a rule the names of the directories do not exist, so that only a proxy finds them. */
    private var host = directories.url
    private var streams = directories.url
    private val lead = Interceptor { chain ->
        val to = host.toHttpUrl()
        chain.proceed(chain.request().newBuilder().url(chain.request().url.newBuilder().scheme("http").host(to.host).port(to.port).build()).build())
    }

    private fun web(id: Int) = JSONObject().put("stationuuid", "web-$id").put("name", if (id % 2 == 0) "Jazz $id" else "Polka $id")
        .put("url", "$streams/live/$id.wav").put("favicon", "$streams/logo/$id.png").put("tags", if (id % 2 == 0) "jazz" else "polka")
        .put("codec", "MP3").put("bitrate", 128).put("country", if (id % 3 == 0) "Germany" else "France").put("countrycode", if (id % 3 == 0) "DE" else "FR")

    /** A random list waits for it, as over a slow proxy. */
    @Volatile
    private var dice = CountDownLatch(0)

    private fun page(path: String): ByteArray? {
        val url = "http://a$path".toHttpUrl()
        if ("order=random" in path) dice.await()
        fun asked(name: String) = url.queryParameter(name).orEmpty()
        return when {
            "/live/" in path -> null
            "/logo/" in path -> ByteArrayOutputStream().also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            !works.get() -> "<html>".toByteArray()
            "/countries" in path -> """[{"name":"Germany","iso_3166_1":"DE","stationcount":27},{"name":"France","iso_3166_1":"FR","stationcount":53}]""".toByteArray()
            "/search" in path -> (0 until 80).map(::web).filter {
                asked("name").lowercase() in it.getString("name").lowercase() && asked("tag") in it.getString("tags") &&
                    asked("countrycode") in it.getString("countrycode") && asked("country").lowercase() in it.getString("country").lowercase() && asked("state").isEmpty()
            }.drop(asked("offset").toInt()).take(asked("limit").toInt()).let { JSONArray(it).toString().toByteArray() }
            "/json/" in path -> "[]".toByteArray()
            else -> JSONObject().put("total", 2).put("online", 1).put(
                "stations", JSONArray(
                    listOf("Shallot jazz" to true, "Leek" to false).map { (name, online) ->
                        JSONObject().put("id", name).put("name", name).put("streamUrl", "http://${name.take(4).lowercase()}.onion/live/9.wav").put("network", "tor").put("lastCheckOk", online).put("genre", "Jazz")
                    }
                )
            ).toString().toByteArray()
        }
    }

    init {
        runBlocking { RadioBrowserServerManager.use(listOf("directory.invalid")) }
        RadioBrowserClient.testInterceptor = lead
        RadioRegistryClient.testInterceptor = lead
    }

    @Before
    fun empty() {
        runBlocking {
            library.deleteStationsByIds(others.map { it.id })
            PlayedRecently(context).clear()
        }
        PreferencesHelper.setPinnedPlaces(context, setOf("DE", "US"))
        File(context.cacheDir, "directories").deleteRecursively()
        RadioBrowserOfflineCatalog.reset()
        RadioBrowserOfflineCatalog.cacheFile(context).delete()
        SecureImageLoader.clearRemoteImageCache(context)
    }

    @After
    fun putBack() {
        RadioBrowserClient.testInterceptor = null
        RadioRegistryClient.testInterceptor = null
        runBlocking {
            RadioBrowserServerManager.reset()
            PlayedRecently(context).clear()
            library.deleteStationsByIds(all().map { it.id })
            others.forEach { library.restoreStation(it) }
        }
        PreferencesHelper.setRadioBrowserApiDisabled(context, false)
        PreferencesHelper.setRadioRegistryApiDisabled(context, false)
        directories.close()
    }

    private val model by lazy { screenValue { ViewModelProvider(it)[BrowseViewModel::class.java] } }
    private fun all() = runBlocking { library.getAllStationsSync() }
    private fun browse() {
        rule.onNode(hasText(text(R.string.tab_browse)) and isSelectable()).performClick()
        onTab(R.string.tab_browse)
    }

    private fun rows(tag: String = "browse") = rule.onAllNodes(hasAnyAncestor(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
        .fetchSemanticsNodes(false).map { it.config.getOrNull(SemanticsProperties.ContentDescription)?.first().orEmpty().substringBefore(',') }

    private fun row(name: String) = rule.onNode(hasContentDescription(name, substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
    private fun sees(name: String) = wait("$name in ${rows()}") { name in rows() }
    private fun act(name: String, action: Int) = row(name).fetchSemanticsNode().let { row ->
        main { row.config[SemanticsActions.CustomActions].first { it.label == text(action) }.action() }
    }

    private fun described(id: Int, vararg args: Any) = rule.onNode(hasContentDescription(text(id, *args)))
    private fun show(choice: BrowseChoice) = main { model.show(choice) }

    @Test
    fun aStationIsSavedAndStaysWhenItIsNoLongerLiked() {
        browse()
        sees("Jazz 0")
        assertEquals("Online ones first", "Shallot jazz", rows().first())
        act("Jazz 0", R.string.find_save)
        wait("Saved") { all().any { it.name == "Jazz 0" } }
        wait("The other sign") { shown(hasContentDescription("Jazz 0", substring = true)) && row("Jazz 0").fetchSemanticsNode().config[SemanticsActions.CustomActions].any { it.label == text(R.string.find_saved) } }
        act("Jazz 0", R.string.find_saved)
        val like = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and hasAnyAncestorSheet()
        wait("The menu") { shown(hasText(text(R.string.player_like)) and like) }
        rule.onNode(hasText(text(R.string.player_like)) and like).performClick()
        wait("Liked") { all().single().isLiked }
        wait("The menu") { shown(hasText(text(R.string.player_liked)) and like) }
        rule.onNode(hasText(text(R.string.player_liked)) and like).performClick()
        wait("Not liked") { !all().single().isLiked }
        Thread.sleep(500)
        assertEquals("Jazz 0", all().single().name)
        main { model.sheet = null }
        // In a search it stands once, with the library.
        rule.onNodeWithTag("search").performTextInput("jazz")
        see(R.string.find_in_library)
        see(R.string.find_found, "2")
        wait("The directory") { model.lists.web.stations.isNotEmpty() }
        rule.onNodeWithTag("browse").performScrollToNode(hasContentDescription("Jazz 2", substring = true))
        assertTrue(rows().toString(), rows().count { it == "Jazz 0" } <= 1 && rows().first { it.startsWith("Jazz") && it != "Jazz 0" } == "Jazz 2")
        back()
        gone(R.string.find_in_library)
        assertFalse(model.choice.searching)
    }

    /** A window that changes its size, or a very narrow one, leaves less than the edges of the tuner need. */
    @Test
    fun theTunerSurvivesAMomentWithoutRoom() {
        main { model.tunerOpen = true }
        browse()
        sees("Jazz 0")
        rule.onNodeWithTag("tuner").assertExists()
        val density = screenValue { it.resources.displayMetrics.density }
        fun wide(width: Int) = screen.onActivity { it.findViewById<View>(R.id.besidePane).updateLayoutParams { this.width = width } }
        for (dp in listOf(220, 140, 60, 20)) {
            wide((dp * density).toInt())
            wait("A width of $dp") { screenValue { it.findViewById<View>(R.id.viewPager).width } == (dp * density).toInt() }
            rule.waitForIdle()
        }
        wide(ViewGroup.LayoutParams.MATCH_PARENT)
        sees("Jazz 0")
        rule.onNodeWithTag("tuner").assertExists()
    }

    @Test
    fun theTunerAndTheListOfPlacesChangeTheSameList() {
        main { model.tunerOpen = true }
        browse()
        sees("Jazz 0")
        rule.onNodeWithTag("tuner").fetchSemanticsNode().let { main { it.config[SemanticsActions.SetProgress].action!!(2f) } }
        // By name: Everywhere, France, Germany.
        wait("Germany") { model.choice.place == "DE" }
        wait("Its stations") { model.lists.web.stations.let { it.isNotEmpty() && it.all { found -> found.station.countryCode == "DE" } } }
        assertEquals("What only passes the needle is not asked for", 0, directories.paths.count { "countrycode=FR" in it })
        described(R.string.find_choose_place).performClick()
        see(R.string.find_all_by_name)
        rule.onNode(hasContentDescription("France", substring = true) and hasAnyAncestor(hasTestTag("places"))).performClick()
        wait("France") { model.choice.place == "FR" && model.page == null }
        wait("The needle") { rule.onNodeWithTag("tuner").fetchSemanticsNode().config[SemanticsProperties.StateDescription] == "France" }
        // To the end, which says how many there were.
        wait("All") {
            rule.onNodeWithTag("browse").performScrollToIndex(model.list.layoutInfo.totalItemsCount - 1)
            model.lists.web.ended
        }
        rule.onNodeWithTag("browse").performScrollToIndex(model.list.layoutInfo.totalItemsCount - 1)
        val count = (0 until 80).count { it % 3 != 0 }
        val end = context.resources.getQuantityString(R.plurals.find_end, count, "$count")
        wait(end) { shown(hasText(end)) }
        // A swipe of the needle.
        main { model.show(BrowseChoice()) }
        wait("The top") { shown(hasTestTag("tuner")) }
        wait("Everywhere") { rule.onNodeWithTag("tuner").fetchSemanticsNode().config[SemanticsProperties.StateDescription] == text(R.string.find_everywhere) }
        rule.onNodeWithTag("tuner").performTouchInput { swipeLeft(startX = width * .7f, endX = width * .2f, durationMillis = 300) }
        wait("A place") { model.choice.place != null }
    }

    /** Everything that Browse can ask for, on [socks] alone. */
    private fun allThrough(socks: FakeSocks) {
        sees("Jazz 0")
        wait("A logo") { directories.paths.any { "/logo/" in it } }
        show(BrowseChoice(query = "jazz", place = "DE"))
        wait("A search") { model.lists.web.stations.any { it.station.name == "Jazz 6" } }
        main { model.open(BrowsePage.PLACES); model.lists.loadTags(); model.lists.loadLanguages() }
        wait("Countries") { model.lists.countries?.size == 2 }
        wait("Tags and languages") { directories.paths.any { "/tags" in it } && directories.paths.any { "/languages" in it } }
        main { model.goBack() }
        show(BrowseChoice(networks = Networks.WEB))
        see(R.string.find_surprise)
        rule.onNodeWithTag("surprise").performClick()
        phase(Phase.PLAYING)
        wait("A stream") { directories.paths.any { "/live/" in it } }
        assertTrue(directories.paths.any { "order=random" in it })
        tell(RadioService.ACTION_STOP)
        wait("The end") { states.playback.value.phase == Phase.NOTHING || states.playback.value.phase == Phase.STOPPED }
        Thread.sleep(1_000)
        assertEquals("Everything came out of the proxy", socks.asked.size, directories.visits.get())
        assertTrue(socks.asked.toSet().toString(), socks.asked.all { it == "directory.invalid" })
    }

    @Test
    fun underTheTorRuleNothingIsAskedWithoutTorAndEverythingThroughIt() {
        host = "http://directory.invalid"
        streams = host
        rule(AppRule.TOR)
        browse()
        see(R.string.find_no_tor)
        main { model.search("jazz") }
        wait("Refused again") { model.lists.web.trouble == Trouble.BLOCKED }
        main { model.search(""); model.open(BrowsePage.PLACES) }
        Thread.sleep(1_500)
        assertEquals(0, directories.visits.get())
        main { model.goBack() }
        // The list comes by itself.
        tor = FakeSocks(9050, directories.url.substringAfterLast(':').toInt())
        main { TorService.start(context) }
        allThrough(tor!!)
        torDies()
        val before = directories.visits.get()
        show(BrowseChoice(genre = "Pop"))
        see(R.string.find_no_tor)
        Thread.sleep(500)
        assertEquals(before, directories.visits.get())
    }

    @Test
    fun underTheProxyRuleNothingIsAskedWithoutTheProxyAndEverythingThroughIt() {
        host = "http://directory.invalid"
        streams = host
        rule(AppRule.PROXY)
        browse()
        see(R.string.find_no_proxy)
        assertEquals(0, directories.visits.get())
        FakeSocks(0, directories.url.substringAfterLast(':').toInt()).use { proxy ->
            PreferencesHelper.setCustomProxy(context, ProxySettings("127.0.0.1", proxy.port, "SOCKS5"))
            allThrough(proxy)
        }
    }

    @Test
    fun whatWasPlayedIsListedUntilItIsCleared() {
        browse()
        sees("Jazz 0")
        row("Jazz 0").performClick()
        phase(Phase.PLAYING)
        described(R.string.find_played).performClick()
        wait("Played") { rows("played") == listOf("Jazz 0") }
        assertFalse("Nothing here comes from a directory", shown(hasText(text(R.string.route_searches_direct), substring = true)))
        tap(R.string.find_clear)
        see(R.string.find_played_none)
        wait("Cleared") { runBlocking { PlayedRecently(context).all() }.isEmpty() }
        back()
        sees("Jazz 0")
    }

    /** The page stays open behind the settings, and must not show what was deleted there. */
    @Test
    fun whatWasDeletedDoesNotComeBackToAnOpenPage() {
        runBlocking { PlayHistory.setKept(context, true) }
        browse()
        sees("Jazz 0")
        row("Jazz 0").performClick()
        phase(Phase.PLAYING)
        described(R.string.find_played).performClick()
        wait("Played") { rows("played") == listOf("Jazz 0") }
        try {
            runBlocking { PlayHistory.setKept(context, false) }
            see(R.string.find_played_off)
            wait("Forgotten") { screenValue { model.played } == null }
            runBlocking { PlayHistory.setKept(context, true) }
            see(R.string.find_played_none)
            assertEquals(emptyList<String>(), rows("played"))
            // At once, too: what was turned off for a moment is deleted all the same.
            runBlocking { PlayedRecently(context).add(near.copy(radioBrowserUuid = "uuid-of-a-test")) }
            runBlocking { listOf(false, true).map { launch(start = CoroutineStart.UNDISPATCHED) { PlayHistory.setKept(context, it) } } }
            assertTrue(PreferencesHelper.keepsHistory(context) && runBlocking { PlayedRecently(context).all() }.isEmpty())
        } finally {
            PreferencesHelper.setKeepsHistory(context, true)
        }
    }

    @Test
    fun whatIsSwitchedOffIsNeverAsked() {
        PreferencesHelper.setRadioBrowserApiDisabled(context, true)
        PreferencesHelper.setRadioRegistryApiDisabled(context, true)
        browse()
        see(R.string.find_off)
        Thread.sleep(1_000)
        assertEquals(0, directories.visits.get())
        assertFalse(shown(hasText(text(R.string.route_searches_direct), substring = true)))
        PreferencesHelper.setRadioRegistryApiDisabled(context, false)
        sees("Shallot jazz")
        assertFalse(shown(hasTestTag("place")))
        assertTrue(directories.paths.toString(), directories.paths.none { "/json/" in it })
        tap(R.string.find_tor_i2p)
        wait("Three networks") { shown(hasText(text(R.string.way_i2p)) and hasAnyAncestorSheet()) }
        assertFalse(shown(hasText(text(R.string.lib_web)) and hasAnyAncestorSheet()))
    }

    @Test
    fun aDirectoryThatDoesNotAnswerGivesWayToWhatWasKept() {
        browse()
        sees("Jazz 0")
        works.set(false)
        // Another start of the app.
        lateinit var second: BrowseViewModel
        main { second = BrowseViewModel(context.applicationContext as Application).apply { lists.start() } }
        wait("What was kept") { second.lists.web.keptAt != null && second.lists.hidden.keptAt != null }
        assertEquals("Jazz 0", second.lists.web.stations.first().station.name)
        show(BrowseChoice(networks = Networks.WEB, genre = "Pop"))
        see(R.string.find_failed)
        works.set(true)
        show(BrowseChoice(networks = Networks.WEB))
        sees("Jazz 0")
    }

    private val playing get() = states.playback.value.run { station?.name.takeIf { phase == Phase.PLAYING } }

    /** Touches "Surprise me" and leaves the directory thinking. */
    private fun ask() {
        dice = CountDownLatch(1)
        wait("The button") { shown(hasTestTag("surprise")) }
        val before = directories.paths.size
        rule.onNodeWithTag("surprise").performClick()
        wait("The question") { model.surprising && directories.visits.get() > before }
        Thread.sleep(300)
    }

    /** The directory answers, but nobody waits for it any more. */
    private fun nothingComes() {
        assertFalse(model.surprising)
        dice.countDown()
        wait("The answer") { directories.paths.any { "order=random" in it } }
        Thread.sleep(1_500)
    }

    @Test
    fun aSurpriseEndsWhenSomethingElseIsChosen() {
        browse()
        show(BrowseChoice(networks = Networks.WEB))
        sees("Jazz 0")
        // From the library or the dial.
        ask()
        screen.onActivity { it.play(near) }
        nothingComes()
        phase(Phase.PLAYING)
        assertEquals("Next door", playing)
        // From outside the app.
        ask()
        play(near.copy(id = 4714, name = "Outside", streamUrl = "${server.url}/other.wav"))
        wait("The end") { !model.surprising }
        nothingComes()
        assertEquals("Outside", playing)
        // Another choice.
        ask()
        show(BrowseChoice(networks = Networks.WEB, genre = "Jazz"))
        nothingComes()
        assertEquals("Outside", playing)
    }

    @Test
    fun aSurpriseEndsWhenBrowseIsLeft() {
        browse()
        show(BrowseChoice(networks = Networks.WEB))
        sees("Jazz 0")
        ask()
        rule.onNode(hasText(text(R.string.tab_radios)) and isSelectable()).performClick()
        onTab(R.string.tab_radios)
        nothingComes()
        assertEquals(null, playing)
        browse()
        ask()
        screen.moveToState(Lifecycle.State.CREATED)
        nothingComes()
        screen.moveToState(Lifecycle.State.RESUMED)
        Thread.sleep(500)
        assertEquals(null, playing)
        // The phone may be turned while it is asked.
        ask()
        screen.recreate()
        assertTrue(model.surprising)
        dice.countDown()
        phase(Phase.PLAYING)
    }

    @Test
    fun aSurpriseAsksWhenAProtectedStationCameInBetween() {
        val far = near.copy(name = "Far")
        val drawn = runBlocking { BrowseLists(this, AppDirectories(context)).run { start(); show(BrowseChoice(networks = Networks.WEB)); surprise() } }
        val played = mutableListOf<String>()
        main { model.surprise() }
        val rows = Rows(model, shell(played), Own(emptyList()), OnRadio(far, RowNow.PLAYING), RouteUiState(now = RouteNow("Far", Way.TOR, Doing.PLAYING)))
        main { rows.choose(drawn, Own(emptyList())) }
        assertTrue("${model.sheet}", model.sheet is BrowseSheet.Ask)
        assertEquals(emptyList<String>(), played)
        assertFalse(model.surprising)
        main { model.sheet = null }
    }

    @Test
    fun backFromSeeAllReturnsToTheSearch() {
        browse()
        sees("Jazz 0")
        val search = BrowseChoice(query = "jazz")
        show(search)
        main { model.seeHidden() }
        assertEquals(Networks.HIDDEN, model.choice.networks)
        back()
        assertEquals(search, screenValue { model.choice })
        // Words that were typed after it go first.
        main { model.seeHidden(); model.search("leek") }
        back()
        assertEquals(BrowseChoice(networks = Networks.HIDDEN), screenValue { model.choice })
        back()
        assertEquals(BrowseChoice(), screenValue { model.choice })
        assertFalse(screenValue { model.canGoBack })
    }

    @Test
    fun twoTapsAtOnceAreOneStationInTheHistory() {
        val stations = List(8) { RadioBrowserStation.fromJson(web(it)).toRadioStation() }
        runBlocking { stations.forEach { station -> repeat(6) { launch(Dispatchers.IO) { PlayedRecently(context).add(station) } } } }
        val written = runBlocking { RadioDatabase.getDatabase(context).radioDao().getBrowseHistory() }
        assertEquals(8, written.size)
        // One that an earlier version has left twice.
        runBlocking { RadioDatabase.getDatabase(context).radioDao().insertBrowseHistory(written.first().copy(id = 0)) }
        assertEquals(8, runBlocking { PlayedRecently(context).all() }.size)
        // The other directory has numbers too.
        val hidden = RadioStation(name = "Shallot", streamUrl = "http://shal.onion/s", radioBrowserUuid = "registry_1", useProxy = true, proxyType = ProxyType.TOR.name)
        runBlocking { PlayedRecently(context).add(hidden) }
        assertEquals(ProxyType.TOR.name, runBlocking { PlayedRecently(context).all() }.first { it.station.name == "Shallot" }.station.proxyType)
        browse()
        described(R.string.find_played).performClick()
        wait("Played") { rows("played").firstOrNull() == "Shallot" }
        rule.onNodeWithTag("played").performScrollToNode(hasContentDescription(written.last().stationName, substring = true))
        rule.waitForIdle()
        assertEquals(rows("played").distinct(), rows("played"))
    }

    /** Only tells what is played. */
    private fun shell(played: MutableList<String>) = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(BrowseShell::class.java)) { self, method, args ->
        when (method.name) {
            "play" -> { played += (args[0] as RadioStation).let { "${it.name} ${it.proxyType}" }; null }
            "equals" -> self === args[0]
            "hashCode" -> System.identityHashCode(self)
            else -> null
        }
    } as BrowseShell

    /** Browse without the rest of the app, [height] dp high on this screen. */
    private fun alone(library: LibraryModel, played: MutableList<String> = mutableListOf(), height: Int? = null) {
        val alone = BrowseViewModel(context.applicationContext as Application)
        screen.onActivity { activity ->
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    val real = LocalDensity.current
                    val density = height?.let { Density(LocalWindowInfo.current.containerSize.height / it.toFloat()) } ?: real
                    CompositionLocalProvider(LocalDensity provides density, LocalLogoRoute provides RouteUiState().inputs) {
                        RadioTheme(Look()) { BrowseScreen(alone, library, shell(played), states.playback.collectAsState(), RouteUiState()) }
                    }
                }
            })
            alone.lists.start()
        }
        onItsOwn = alone
    }

    private lateinit var onItsOwn: BrowseViewModel

    @Test
    fun noStationIsShownOrPlayedBeforeTheLibraryIsRead() {
        val saved = RadioBrowserStation.fromJson(web(0)).toRadioStation().copy(useProxy = true, proxyType = ProxyType.TOR.name, proxyHost = "127.0.0.1", proxyPort = 9050)
        runBlocking { this@BrowseTest.library.insertStation(saved) }
        lateinit var library: LibraryModel
        main { library = LibraryModel(context.applicationContext as Application) }
        val played = mutableListOf<String>()
        alone(library, played)
        wait("The directory") { onItsOwn.lists.web.stations.isNotEmpty() }
        main { onItsOwn.surprise() }
        wait("Its answer") { onItsOwn.drawn != null }
        Thread.sleep(1_000)
        assertEquals(emptyList<String>(), rows())
        assertEquals(emptyList<String>(), played)
        assertEquals("No logo either", emptyList<String>(), directories.paths.filter { "/logo/" in it })
        main { library.opened() }
        sees("Jazz 0")
        assertTrue(row("Jazz 0").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].first().contains(text(R.string.way_tor)))
        wait("The surprise") { played.size == 1 }
        wait("Other logos") { directories.paths.any { "/logo/" in it } }
        Thread.sleep(500)
        assertFalse("The logo of a Tor station", directories.paths.any { "/logo/0.png" in it })
    }

    @Test
    fun theSearchIsSeenWheneverTheHeaderFolds() {
        lateinit var library: LibraryModel
        main { library = LibraryModel(context.applicationContext as Application).apply { opened() } }
        alone(library, height = 780)
        sees("Jazz 0")
        assertFalse("Folded on a low screen", shown(hasTestTag("tuner")))
        repeat(2) {
            rule.onNodeWithTag("browse").performScrollToIndex(12)
            val pill = hasContentDescription(text(R.string.find_hint)) and hasAnyAncestor(hasTestTag("chips"))
            wait("The search") { shown(pill) }
            rule.waitForIdle()
            val (box, row) = rule.onNode(pill).getBoundsInRoot() to rule.onNodeWithTag("chips").getBoundsInRoot()
            assertTrue("$box in $row", box.left > row.left && box.right - box.left > 45.dp)
            // The user looks for another filter, and the row begins anew the next time.
            rule.onNodeWithTag("chips").performTouchInput { swipeLeft() }
            rule.onNodeWithTag("browse").performScrollToIndex(0)
            wait("The whole header") { !shown(pill) }
        }
    }
}
