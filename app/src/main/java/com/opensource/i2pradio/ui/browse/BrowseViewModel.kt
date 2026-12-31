package com.opensource.i2pradio.ui.browse

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opensource.i2pradio.data.AppDirectories
import com.opensource.i2pradio.data.Played
import com.opensource.i2pradio.data.PlayedRecently
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.writeForSure
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.HiddenGroup
import com.opensource.i2pradio.utils.HiddenSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What lies over the list. */
enum class BrowsePage { PLACES, PLAYED }

sealed interface BrowseSheet {
    data object Networks : BrowseSheet
    data object Genre : BrowseSheet
    data object Order : BrowseSheet
    data object Filters : BrowseSheet
    data class Station(val id: Long) : BrowseSheet
    data class Ask(val station: RadioStation, val way: Way) : BrowseSheet
}

/** What Browse shows and what is open in it. It outlives the screen when that is turned, but not the app. */
class BrowseViewModel(private val app: Application) : AndroidViewModel(app) {
    val lists = BrowseLists(viewModelScope, AppDirectories(app))
    val list = LazyListState()
    val placeList = LazyListState()
    val playedList = LazyListState()

    var page by mutableStateOf<BrowsePage?>(null)
        private set
    var sheet by mutableStateOf<BrowseSheet?>(null)

    /** On a low screen the tuner is folded away until it is asked for. */
    var tunerOpen by mutableStateOf(false)

    /** All that a search finds in the library, not only the first ones. */
    var ownOpen by mutableStateOf(false)
    var pinned by mutableStateOf(PreferencesHelper.getPinnedPlaces(app))
        private set

    /** Null until they are read. */
    var played by mutableStateOf<List<Played>?>(null)
        private set
    var surprising by mutableStateOf(false)
        private set

    /** What came for "Surprise me", until the screen has chosen from it. */
    var drawn by mutableStateOf<Drawn?>(null)
        private set

    /** "Surprise me" found nothing. A text of the app. */
    var message by mutableStateOf<Int?>(null)

    /** Counts up when the field should get the focus. */
    var searchAsked by mutableIntStateOf(0)
        private set

    /** Where "See all" was touched. */
    private var before: BrowseChoice? = null
    private var surprise: Job? = null
    private var reading: Job? = null
    private var onRadio: String? = null

    private val connections = app.getSystemService(ConnectivityManager::class.java)
    private val connection = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            viewModelScope.launch { lists.online() }
        }
    }

    init {
        viewModelScope.launch {
            PreferencesHelper.changes(app).collect {
                val on = Switches(!PreferencesHelper.isRadioBrowserApiDisabled(app), !PreferencesHelper.isRadioRegistryApiDisabled(app))
                if (on != lists.on) endSurprise()
                lists.switched(on)
                // Those of an encrypted library come with the login
                if (HiddenSettings.read(app, HiddenGroup.PLACES).isKnown) pinned = PreferencesHelper.getPinnedPlaces(app)
                // What was deleted must not come back from here.
                if (!PreferencesHelper.keepsHistory(app)) {
                    reading?.cancel()
                    played = null
                } else if (played == null && page == BrowsePage.PLAYED) readPlayed()
            }
        }
        connections?.registerDefaultNetworkCallback(connection)
    }

    override fun onCleared() {
        connections?.unregisterNetworkCallback(connection)
    }

    private var route: StreamRoute? = null

    /** The way of the searches, now and whenever it changes. */
    fun follow(new: StreamRoute) {
        val old = route
        route = new
        if (old == new) return
        if (old != null) lists.routeChanged()
        val isTor = new is StreamRoute.Proxied && new.source == SettingsSource.TOR_MANAGER
        if (isTor && torIsNew) lists.torAppeared()
    }

    /** Without a rule the searches stay where they are, but the Tor and I2P directory has a second way now. */
    fun torRunsBeside() = lists.torBeside(torIsNew)

    private val torIsNew get() = System.currentTimeMillis() - TorManager.connectedSince < 60_000

    val choice get() = lists.choice

    /** Whether something on the screen comes from a directory. */
    val asksDirectories get() = !lists.on.none && page != BrowsePage.PLAYED

    fun show(new: BrowseChoice, wait: Long = 0) {
        if (new == choice) return
        endSurprise()
        if (!new.searching) ownOpen = false
        if (new.networks != choice.networks) before = null
        lists.show(new, wait)
        list.requestScrollToItem(0)
    }

    fun search(words: String) = show(choice.copy(query = words), TYPING_MS)

    /** From another place: everywhere, whatever was chosen here before. */
    fun find(words: String) {
        page = null
        sheet = null
        show(BrowseChoice(query = words))
    }

    fun seeHidden() {
        val from = choice
        show(choice.copy(networks = Networks.HIDDEN))
        before = from
    }

    /** The field is above the list, which may be scrolled down. */
    fun askForWords() {
        list.requestScrollToItem(0)
        searchAsked++
    }

    fun open(new: BrowsePage) {
        page = new
        if (new == BrowsePage.PLAYED) readPlayed()
        else placeList.requestScrollToItem(0)
    }

    val canGoBack get() = page != null || choice.query.isNotEmpty() || before != null

    fun goBack(): Boolean {
        val from = before
        when {
            page != null -> page = null
            // First the words that were typed after "See all", then "See all".
            choice.query.isNotEmpty() && choice.query != from?.query -> search("")
            from != null -> show(choice.copy(networks = from.networks))
            else -> return false
        }
        return true
    }

    /** What was looked for, found and heard goes. The lists that everybody gets stay. */
    fun libraryLocked() {
        endSurprise()
        reading?.cancel()
        played = null
        sheet = null
        before = null
        ownOpen = false
        lists.forget()
    }

    fun libraryOpened() {
        if (page == BrowsePage.PLAYED) readPlayed()
    }

    fun pin(code: String) {
        pinned = if (code in pinned) pinned - code else pinned + code
        PreferencesHelper.setPinnedPlaces(app, pinned)
    }

    private fun readPlayed() {
        if (!PreferencesHelper.keepsHistory(app)) return
        reading?.cancel()
        reading = viewModelScope.launch { played = unlessLocked { PlayedRecently(app).all() } ?: played }
    }

    /** Whether it can be kept or not, it plays. */
    fun wasPlayed(station: RadioStation) {
        appScope.launch {
            unlessLocked { PlayedRecently(app).add(station) }
            withContext(Dispatchers.Main) { if (page == BrowsePage.PLAYED) readPlayed() }
        }
    }

    fun clearPlayed() {
        played = emptyList()
        appScope.launch {
            try {
                writeForSure(app) { PlayedRecently(app).clear() }
            } finally {
                // They are there again if it has failed
                withContext(NonCancellable + Dispatchers.Main) { if (page == BrowsePage.PLAYED) readPlayed() }
            }
        }
    }

    private suspend fun <T> unlessLocked(what: suspend () -> T): T? = try {
        what()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // An encrypted library is closed when the app is left.
        Log.w("BrowseViewModel", "Played stations: ${e.javaClass.simpleName}")
        null
    }

    fun surprise() {
        if (surprising) return
        surprising = true
        message = null
        surprise = viewModelScope.launch { drawn = lists.surprise() }
    }

    /** Something else was chosen or Browse was left, so nothing may start by itself any more. */
    fun endSurprise() {
        surprise?.cancel()
        drawn = null
        surprising = false
    }

    /** The station on the radio, which can also be changed from outside the app. */
    fun hear(address: String?) {
        if (address != onRadio) endSurprise()
        onRadio = address
    }

    companion object {
        /** The words are still being typed, or the tuner still turns. */
        const val TYPING_MS = 500L
    }
}
