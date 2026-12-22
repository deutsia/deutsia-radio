package com.opensource.i2pradio.ui.library

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserRepository
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.state.Phase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** The library in the real app, with stations of its own beside whatever is there. */
class LibraryTest : RealAppTest() {
    private val library = RadioRepository(context)
    private val view = PreferencesHelper.getLibraryView(context)
    private val others = runBlocking { library.getAllStationsSync() }

    // The database is opened by the app and by this test at once.
    private fun all() = runBlocking { library.getAllStationsSync() }
    private fun mine() = all().filter { it.genre == GENRE || it.genre == GENRE_2 }.sortedBy { it.id }

    @Before
    fun fill() {
        runBlocking {
            library.deleteStationsByIds(others.map { it.id })
            library.importStations(
                listOf(
                    near.copy(id = 0, name = "Anton", genre = GENRE), near.copy(id = 0, name = "Berta", genre = GENRE, streamUrl = "${server.url}/b.wav"),
                    near.copy(id = 0, name = "Caesar", genre = GENRE_2, streamUrl = "${server.url}/c.wav"),
                    hidden.copy(id = 0, name = "Dora", genre = GENRE_2, streamUrl = "http://dora.invalid/live.wav")
                ), true
            )
        }
        show(LibraryView(sort = SortOrder.NAME))
        rowsAre("Anton", "Berta", "Caesar", "Dora")
    }

    @After
    fun putBack() {
        runBlocking {
            library.deleteStationsByIds(all().map { it.id })
            others.forEach { library.restoreStation(it) }
        }
        LibraryChoice.set(context, view)
    }

    private val model by lazy { screenValue { ViewModelProvider(it)[LibraryModel::class.java] } }
    private fun show(view: LibraryView) = main { model.show(view) }

    private fun rows(tag: String = "library") = rule.onAllNodes(inList(tag) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
        .fetchSemanticsNodes(false).map { it.config.getOrNull(SemanticsProperties.ContentDescription)?.first().orEmpty().substringBefore(',') }

    private fun rowsAre(vararg names: String, tag: String = "library") = wait("${names.toList()}") { rows(tag) == names.toList() }
    private fun inList(tag: String) = hasAnyAncestor(hasTestTag(tag))
    private fun row(name: String, tag: String = "library") = rule.onNode(inList(tag) and hasContentDescription(name, substring = true))
    private fun act(name: String, action: Int, tag: String = "library") {
        val row = row(name, tag).fetchSemanticsNode()
        main { row.config[SemanticsActions.CustomActions].first { it.label == text(action) }.action() }
    }

    private fun chip(id: Int) = rule.onNode(hasText(text(id)) and hasAnyAncestorSheet() and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performScrollTo().performClick()

    @Test
    fun theHeartTakesNothingAway() {
        act("Berta", R.string.player_like)
        wait("Liked") { mine()[1].isLiked }
        see(R.string.lib_liked, "1")
        rule.onNode(hasText(text(R.string.lib_liked, "1"))).performClick()
        rowsAre("Berta")
        act("Berta", R.string.lib_unlike)
        see(R.string.lib_none_liked)
        assertEquals(4, mine().size)
        // Nor in Browse, where it used to delete the station.
        runBlocking {
            library.updateStation(mine()[0].copy(radioBrowserUuid = "uuid", source = "RADIOBROWSER", isLiked = true))
            RadioBrowserRepository(context).unlike("uuid")
        }
        assertFalse(mine()[0].isLiked)
        rule.onNode(hasText(text(R.string.tab_settings)) and isSelectable()).performClick()
        onTab(R.string.tab_settings)
        Thread.sleep(1_000)
        assertEquals("The settings used to clear such stations", 4, mine().size)
    }

    @Test
    fun skippingFollowsTheSearch() {
        rule.onNode(hasContentDescription(text(R.string.lib_search))).performClick()
        rule.onNodeWithTag("search").performTextInput("a ry")
        rowsAre("Anton", "Berta")
        rule.onNodeWithTag("search").performTextReplacement("dora SET")
        rowsAre("Dora")
        rule.onNodeWithTag("search").performTextReplacement("LIBRARY TEST")
        rowsAre("Anton", "Berta")
        row("Berta").performClick()
        phase(Phase.PLAYING)
        assertEquals("Berta", states.playback.value.station?.name)
        // The next one of the list is the first again, not Caesar.
        tell(RadioService.ACTION_SKIP_TO_NEXT)
        wait("Anton") { states.playback.value.station?.name == "Anton" }
        phase(Phase.PLAYING)
        // A second touch opens the player.
        row("Anton").performClick()
        wait("The player") { playerShown() }
        back()
        back()
        rowsAre("Anton", "Berta", "Caesar", "Dora")
        assertEquals("", LibraryChoice.get(context).query)
        rule.onNode(hasContentDescription(text(R.string.lib_search))).performClick()
        rule.onNodeWithTag("search").performTextInput("nothing like it")
        see(R.string.lib_no_match)
    }

    @Test
    fun filtersAreChosenAndTakenAwayAgain() {
        rule.onNodeWithTag("sort").performClick()
        see(R.string.lib_show_sort)
        chip(R.string.way_tor)
        rowsAre("Dora")
        rule.onNode(hasText(GENRE) and hasAnyAncestorSheet()).performScrollTo().performClick()
        see(R.string.lib_no_match)
        rule.onNode(hasText(GENRE) and hasAnyAncestorSheet()).performClick()
        rowsAre("Dora")
        rule.onNode(hasText(context.resources.getQuantityString(R.plurals.lib_show_count, 1, "1"))).performScrollTo().performClick()
        gone(R.string.lib_show_sort)
        val chip = hasContentDescription(text(R.string.lib_filter_said, "Tor"))
        wait("The chip") { shown(chip) }
        see(R.string.lib_all, "1")
        rule.onNode(chip).performClick()
        rowsAre("Anton", "Berta", "Caesar", "Dora")
    }

    @Test
    fun severalAreSelectedAndDeletedAfterAQuestion() {
        row("Caesar").performTouchInput { longClick() }
        see(R.string.lib_selected, "1")
        wait("No dock") { screenValue { it.findViewById<View>(R.id.dock).visibility } == View.GONE }
        row("Anton").performClick()
        see(R.string.lib_selected, "2")
        assertEquals(Phase.NOTHING, states.playback.value.phase)
        screen.recreate()
        see(R.string.lib_selected, "2")
        tapText(text(R.string.lib_delete_count, "2"))
        see(R.string.lib_delete_detail)
        chip(R.string.button_cancel)
        gone(R.string.lib_delete_detail)
        assertEquals(4, mine().size)
        tapText(text(R.string.lib_delete_count, "2"))
        see(R.string.lib_delete_detail)
        rule.onNode(hasText(text(R.string.lib_delete_count, "2")) and hasAnyAncestorSheet()).performClick()
        rowsAre("Berta", "Dora")
        wait("The dock") { screenValue { it.findViewById<View>(R.id.dock).visibility } == View.VISIBLE }
        // All, and out again.
        row("Dora").performTouchInput { longClick() }
        tap(R.string.lib_select_all)
        see(R.string.lib_selected, "2")
        back()
        gone(R.string.lib_select_all)
        // Its heading is there again, not scrolled away.
        wait("The heading") { shown(hasTestTag("sort")) }
        assertFalse(screenValue { it.onBackPressedDispatcher.hasEnabledCallbacks() })
    }

    private fun tapText(what: String) = rule.onNode(hasText(what) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performClick()

    @Test
    fun aDeletedStationComesBackAsItWas() {
        val berta = mine()[1]
        act("Berta", R.string.player_more)
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("delete").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("delete").performScrollTo().performClick()
        rowsAre("Anton", "Caesar", "Dora")
        tap(R.string.lib_undo)
        rowsAre("Anton", "Berta", "Caesar", "Dora")
        assertEquals(berta, mine()[1])
        gone(R.string.lib_undo)
    }

    private fun order() = runBlocking { library.getStationsByCustomOrderSync().map { it.name } }

    @Test
    fun theOrderIsMadeByHand() {
        rule.onNodeWithTag("sort").performClick()
        see(R.string.lib_show_sort)
        chip(R.string.lib_your_order)
        see(R.string.lib_reorder)
        chip(R.string.lib_reorder)
        see(R.string.lib_order_follow)
        rowsAre("Anton", "Berta", "Caesar", "Dora", tag = "order")
        act("Anton", R.string.lib_move_down, "order")
        rowsAre("Berta", "Anton", "Caesar", "Dora", tag = "order")
        act("Dora", R.string.lib_move_up, "order")
        rowsAre("Berta", "Anton", "Dora", "Caesar", tag = "order")
        wait("Written") { order() == listOf("Berta", "Anton", "Dora", "Caesar") }
        // By its handle, over two others.
        val height = row("Berta", "order").fetchSemanticsNode().size.height.toFloat()
        val edge = if (context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) row("Berta", "order").fetchSemanticsNode().size.width - 60f else 60f
        row("Berta", "order").performTouchInput {
            down(Offset(edge, height / 2))
            repeat(20) { moveBy(Offset(0f, height * 2 / 20)); advanceEventTime(30) }
            up()
        }
        rowsAre("Anton", "Dora", "Berta", "Caesar", tag = "order")
        wait("Written") { order() == listOf("Anton", "Dora", "Berta", "Caesar") }
        tap(R.string.lib_done)
        rowsAre("Anton", "Dora", "Berta", "Caesar")
        // From the sheet of a station, twice at once.
        act("Anton", R.string.player_more)
        see(R.string.lib_move_down)
        chip(R.string.lib_move_down)
        chip(R.string.lib_move_down)
        rowsAre("Dora", "Berta", "Anton", "Caesar")
        wait("Written") { order() == listOf("Dora", "Berta", "Anton", "Caesar") }
    }

    @Test
    fun genresAreRenamedAndTakenAway() {
        main { model.genresOpen = true }
        see(R.string.manage_genres)
        rule.onNode(hasContentDescription(text(R.string.lib_rename_said, GENRE))).performClick()
        see(R.string.genre_rename_title)
        rule.onNode(hasText(GENRE) and hasAnyAncestorSheet() and SemanticsMatcher.keyIsDefined(SemanticsActions.SetText)).performTextReplacement("Zither")
        chip(R.string.button_save)
        wait("Renamed") { all().count { it.genre == "Zither" } == 2 }
        wait("In the list") { shown(hasContentDescription(text(R.string.lib_delete_said, "Zither"))) }
        rule.onNode(hasContentDescription(text(R.string.lib_delete_said, "Zither"))).performClick()
        see(R.string.lib_delete_genre, "Zither")
        chip(R.string.button_delete)
        wait("Moved") { all().count { it.genre == "Other" } == 2 }
        assertEquals(4, all().size)
        back()
        rowsAre("Anton", "Berta", "Caesar", "Dora")
    }

    private fun write(tag: String, what: String) = rule.onNode(field(tag)).performScrollTo().performTextReplacement(what)
    private fun field(tag: String) = SemanticsMatcher.keyIsDefined(SemanticsActions.SetText) and hasAnyAncestor(hasTestTag(tag))
    private fun save() = rule.onNodeWithTag("save").performClick()

    @Test
    fun aStationIsAddedWithItsNetworkAndNothingIsLost() {
        rule.onNode(hasContentDescription(text(R.string.lib_add))).performClick()
        see(R.string.lib_by_address)
        rule.onNode(hasText(text(R.string.lib_by_address), substring = true) and hasAnyAncestorSheet()).performClick()
        see(R.string.edit_add_title)
        save()
        see(R.string.edit_name_missing)
        see(R.string.edit_address_missing)
        write("name", "Garlic")
        write("address", "http://garlic.i2p/live")
        gone(R.string.edit_name_missing)
        val picked = hasText(text(R.string.edit_picked, ".i2p", "I2P"), substring = true)
        wait("I2P") { shown(picked) }
        write("genre", GENRE)
        screen.recreate()
        wait("What was typed") { shown(field("name") and hasText("Garlic", substring = true)) }
        // Leaving it asks first.
        back()
        see(R.string.edit_discard_title)
        chip(R.string.edit_keep)
        gone(R.string.edit_discard_title)
        save()
        gone(R.string.edit_add_title)
        rowsAre("Anton", "Berta", "Caesar", "Dora", "Garlic")
        val saved = mine().last()
        assertEquals(listOf("Garlic", "http://garlic.i2p/live", "I2P", "127.0.0.1", 4444, 4), saved.run { listOf(name, streamUrl, proxyType, proxyHost, proxyPort, displayOrder) })
        assertNull(screenValue { ViewModelProvider(it)[EditorModel::class.java].form })
    }

    @Test
    fun aStationKeepsItsProxyAndPasswordWhenItIsEdited() {
        val station = RadioStationPasswordHelper.withNewPassword(
            context, mine()[0].copy(
                proxyType = "CUSTOM", useProxy = true, proxyHost = "10.1.2.3", proxyPort = 1080, customProxyProtocol = "SOCKS5",
                proxyUsername = "me", proxyAuthType = "BASIC", proxyConnectionTimeout = 44, isLiked = true
            ), "secret"
        )
        runBlocking { library.updateStation(station) }
        act("Anton", R.string.player_more)
        see(R.string.button_edit)
        chip(R.string.button_edit)
        see(R.string.edit_title)
        write("name", "Zoe")
        write("port", "0")
        save()
        see(R.string.error_proxy_port_invalid)
        write("port", "1081")
        save()
        rowsAre("Berta", "Caesar", "Dora", "Zoe")
        val saved = mine()[0]
        assertEquals("secret", RadioStationPasswordHelper.getDecryptedPassword(context, saved))
        assertEquals(station.copy(name = "Zoe", proxyPort = 1081, proxyPassword = ""), saved.copy(proxyPassword = ""))
    }

    @Test
    fun aFileIsImportedFromTheLibrary() {
        val file = File(context.cacheDir, "import-test.m3u").apply { writeText("#EXTM3U\n#EXTINF:-1,Emil\nhttp://emil.invalid/live\n#EXTINF:-1,Again\n${server.url}/b.wav\n") }
        val picker = test.addMonitor(
            IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); addCategory(Intent.CATEGORY_DEFAULT); addDataType("*/*") },
            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))), true
        )
        try {
            rule.onNode(hasContentDescription(text(R.string.lib_add))).performClick()
            see(R.string.lib_by_address_detail)
            rule.onNode(hasText(text(R.string.lib_import_file), substring = true) and hasAnyAncestorSheet()).performClick()
            wait("The picker") { picker.hits == 1 }
        } finally {
            test.removeMonitor(picker)
        }
        see(R.string.import_replace_existing)
        assertEquals(4, all().size)
        chip(R.string.button_import)
        rowsAre("Anton", "Berta", "Caesar", "Dora", "Emil")
        file.delete()
    }

    /** What was chosen in the versions before this library. */
    @Test
    fun theOldChoiceIsKept() {
        val prefs = context.getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE)
        fun old(sort: String, genre: String?) = prefs.edit().remove("library_liked").remove("library_networks").remove("library_genres")
            .putString("sort_order", sort).putString("genre_filter", genre).commit()
        old("LIKED", "Jazz")
        assertEquals(LibraryView(liked = true, genres = setOf("Jazz"), sort = SortOrder.NAME), PreferencesHelper.getLibraryView(context).copy(seed = 0))
        old("CUSTOM", null)
        assertEquals(LibraryView(sort = SortOrder.CUSTOM), PreferencesHelper.getLibraryView(context).copy(seed = 0))
        // Saved once, the old genre is not looked at again.
        old("NAME", "Jazz")
        PreferencesHelper.setLibraryView(context, PreferencesHelper.getLibraryView(context).copy(genres = emptySet()))
        assertEquals(LibraryView(sort = SortOrder.NAME), PreferencesHelper.getLibraryView(context).copy(seed = 0))
    }

    private companion object {
        const val GENRE = "Library test"
        const val GENRE_2 = "Second set"
    }
}
