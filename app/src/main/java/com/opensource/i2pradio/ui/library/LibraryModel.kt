package com.opensource.i2pradio.ui.library

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.data.writeForSure
import com.opensource.i2pradio.util.OwnPictures
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.random.Random

/** The list with one choice of what to show. */
@Immutable
class LibraryPage(val view: LibraryView, val stations: List<RadioStation>) {
    /** Whether liked or not. */
    private val matching = view.matching(stations)
    val all = matching.size
    val liked = matching.count { it.isLiked }
    val shown = if (view.liked) matching.filter { it.isLiked } else matching

    /** How many stations have a genre, as it is written there. */
    val genres: Map<String, Int> = stations.groupingBy { it.genre }.eachCount()
}

sealed interface LibrarySheet {
    data object Add : LibrarySheet
    data object Show : LibrarySheet
    data class Station(val id: Long) : LibrarySheet
    data object Delete : LibrarySheet
}

/** A station that was just deleted. */
class Undo(val station: RadioStation)

/** What the library shows and what is open in it. It outlives the screen when that is turned. */
class LibraryModel(private val app: Application) : AndroidViewModel(app) {
    private val stations = MutableStateFlow<List<RadioStation>?>(null)
    private val choice = MutableStateFlow(LibraryChoice.get(app))
    val view: StateFlow<LibraryView> = choice

    /** Null until the list is read, which takes a moment when it is encrypted. */
    var page by mutableStateOf<LibraryPage?>(null)
        private set

    var searching by mutableStateOf(choice.value.query.isNotEmpty())
        private set

    /** Null while nothing is being selected. */
    var selected by mutableStateOf<Set<Long>?>(null)
        private set

    /** All stations while the user changes their order, else null. */
    var order by mutableStateOf<List<RadioStation>?>(null)
        private set
    var genresOpen by mutableStateOf(false)

    /** By the names that are shown. Null while none is being selected. */
    var genresTicked by mutableStateOf<Set<String>?>(null)
    var sheet by mutableStateOf<LibrarySheet?>(null)
    var undo by mutableStateOf<Undo?>(null)
        private set

    val list = LazyListState()
    val orderList = LazyListState()

    private var repository = RadioRepository(app)
    private var reading: Job? = null
    private val writing = Mutex()

    init {
        viewModelScope.launch {
            combine(stations.filterNotNull(), choice) { all, view -> all to view }.collectLatest { (all, view) ->
                val read = withContext(Dispatchers.Default) { LibraryPage(view, all) }
                // Locked meanwhile
                if (stations.value == null) return@collectLatest
                page = read
                // What is gone can be neither moved nor deleted.
                val ids = all.mapTo(HashSet()) { it.id }
                selected = selected?.filterTo(LinkedHashSet()) { it in ids }?.ifEmpty { null }
                order = order?.let { ordered ->
                    val now = all.associateBy { it.id }
                    val known = ordered.mapTo(HashSet()) { it.id }
                    ordered.mapNotNull { now[it.id] } + all.filter { it.id !in known }
                }?.ifEmpty { null }
            }
        }
    }

    /** The library can be read, also for the first time after a login: that opens another file. */
    fun opened() {
        // The app was left before its screen was laid out. The next login comes here again.
        if (RadioDatabase.isLocked(app)) return
        // The view of an encrypted library could not be read before the login
        choice.value = LibraryChoice.get(app)
        repository = RadioRepository(app)
        reading?.cancel()
        // Not later: the app can be left, which locks the library, before the reading begins.
        val all = repository.getAllStations()
        val database = RadioDatabase.openOrNull()
        reading = viewModelScope.launch {
            // At the very first start the bundled stations are still being written, and the list is not empty but on its way.
            repository.initializePresetStations(app)
            all.catch {
                // Leaving the app closes an encrypted library, also in the middle of reading. The next login reads it again,
                // and can already have opened another one.
                if (database != null && RadioDatabase.isOpen(database)) throw it
                if (RadioDatabase.openOrNull() != null) opened()
            }.collect { stations.value = it }
        }
    }

    /** Nothing that is shown may stay in the memory. What was selected or moved waits for the login. */
    fun libraryLocked() {
        reading?.cancel()
        stations.value = null
        page = null
        searching = false
        LibraryChoice.forget()
        choice.value = LibraryView()
    }

    fun show(view: LibraryView) {
        LibraryChoice.set(app, view)
        choice.value = view
    }

    fun sort(by: SortOrder) =
        show(view.value.copy(sort = by, seed = if (by == SortOrder.RANDOM) Random.nextLong() else view.value.seed))

    fun search(words: String) = show(view.value.copy(query = words))

    fun openSearch() {
        searching = true
    }

    fun closeSearch() {
        searching = false
        search("")
    }

    fun select(station: RadioStation) {
        val now = selected.orEmpty()
        selected = (if (station.id in now) now - station.id else now + station.id).ifEmpty { null }
    }

    fun selectAll() {
        selected = page?.shown?.mapTo(LinkedHashSet()) { it.id }?.ifEmpty { null }
    }

    fun selectNone() {
        selected = null
    }

    /** What is left if the user goes back once. False if nothing is open. */
    fun goBack(): Boolean {
        when {
            selected != null -> selectNone()
            order != null -> order = null
            genresOpen -> if (genresTicked == null) genresOpen = false else genresTicked = null
            searching -> closeSearch()
            else -> return false
        }
        return true
    }

    /** Not before the library is open, nor while stations are chosen or moved. */
    val canAdd get() = page != null && selected == null && order == null

    val canGoBack get() = selected != null || order != null || genresOpen || searching

    fun startOrder() {
        sort(SortOrder.CUSTOM)
        sheet = null
        viewModelScope.launch { order = combineOrder() }
    }

    private suspend fun combineOrder() =
        withContext(Dispatchers.Default) { LibraryView(sort = SortOrder.CUSTOM).of(stations.filterNotNull().first()) }

    fun endOrder() {
        order = null
    }

    /** Only on the screen, see [saveOrder]. */
    fun move(from: Int, to: Int) {
        val now = order ?: return
        if (from !in now.indices || to !in now.indices) return
        order = now.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Up is -1. Also from the sheet of a station, when nothing is hidden. */
    fun moveBy(id: Long, by: Int) {
        if (order == null) {
            val now = page?.takeIf { it.view.whole && it.view.sort == SortOrder.CUSTOM }?.shown ?: return
            val at = now.indexOfFirst { it.id == id }
            if (at < 0 || at + by !in now.indices) return
            write(now.map { it.id }.toMutableList().apply { add(at + by, removeAt(at)) })
        } else {
            val at = order.orEmpty().indexOfFirst { it.id == id }
            move(at, at + by)
            saveOrder()
        }
    }

    fun saveOrder() {
        order?.let { now -> write(now.map { it.id }) }
    }

    private fun write(ids: List<Long>) {
        // At once, so that the next move goes on from this one.
        val places = ids.withIndex().associate { (at, id) -> id to at }
        stations.value = stations.value?.map { station -> places[station.id]?.let { station.copy(displayOrder = it) } ?: station }
        change { setStationOrder(ids) }
    }

    /** One after the other, and to the end: a screen that is turned must not cut it short. */
    private fun change(isOfUser: Boolean = true, what: suspend RadioRepository.() -> Unit) {
        appScope.launch(Dispatchers.Main.immediate) { writing.withLock { writeForSure(app, isOfUser) { RadioRepository(app).what() } } }
    }

    /**
     * For the order "Recent". Only what was chosen in the list counts: Previous and Next walk through
     * that order, and if every step changed it they would go to and fro between two stations.
     */
    fun played(station: RadioStation, onWritten: () -> Unit) {
        if (station.id > 0) change(isOfUser = false) {
            updateLastPlayedAt(station.id)
            onWritten()
        }
    }

    /** It can be taken back for [undoMillis]. */
    fun delete(station: RadioStation, undoMillis: Long = UNDO_MS) {
        sheet = null
        // The list has the latest state of it, such as its heart.
        val now = stations.value?.firstOrNull { it.id == station.id } ?: station
        OwnPictures.keep(now.coverArtUri)
        change { deleteStationsByIds(listOf(now.id)) }
        undo = Undo(now)
        viewModelScope.launch {
            val mine = undo
            delay(undoMillis)
            if (undo === mine) undo = null
        }
    }

    fun takeBack() {
        undo?.let { change { restoreStation(it.station) } }
        undo = null
    }

    fun deleteSelected() {
        val ids = selected.orEmpty().toList()
        sheet = null
        selected = null
        change { deleteStationsByIds(ids) }
    }

    fun renameGenres(written: Set<String>, to: String) {
        change {
            renameGenres(written, to)
            // The list is then filtered by its new name.
            val view = LibraryChoice.get(app)
            val moved = view.genres.intersect(written)
            if (moved.isNotEmpty()) show(view.copy(genres = view.genres - moved + if (to == OTHER) emptySet() else setOf(to)))
        }
    }

    companion object {
        const val UNDO_MS = 8_000L
    }
}
