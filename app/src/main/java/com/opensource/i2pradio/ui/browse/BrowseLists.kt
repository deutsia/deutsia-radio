package com.opensource.i2pradio.ui.browse

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opensource.i2pradio.data.Answer
import com.opensource.i2pradio.data.Directories
import com.opensource.i2pradio.data.radiobrowser.CountryInfo
import com.opensource.i2pradio.data.radiobrowser.LanguageInfo
import com.opensource.i2pradio.data.radiobrowser.TagInfo
import com.opensource.i2pradio.data.radiobrowser.WebOrder
import com.opensource.i2pradio.data.radiobrowser.WebSearch
import com.opensource.i2pradio.ui.state.Way
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Why a directory has no answer. */
enum class Trouble { NO_ANSWER, BLOCKED, OFFLINE }

/** What one directory has given so far. Each loads and fails alone. */
@Immutable
data class Shelf(
    val stations: List<Found> = emptyList(),
    val loading: Boolean = false,
    /** There are no more. */
    val ended: Boolean = false,
    val trouble: Trouble? = null,
    /** When these stations came, if they are from an earlier time because the directory does not answer. */
    val keptAt: Long? = null,
    /** When the copy of the whole directory was made that these stations are from, because the directory is down. */
    val copyAt: Long? = null
) {
    val waits get() = loading && stations.isEmpty()
}

/** What came out of "Surprise me". */
sealed interface Surprise {
    data class Plays(val found: Found) : Surprise

    /** Nothing in the choice is as protected as what plays now. */
    data class Asks(val found: Found) : Surprise
    data object Nothing : Surprise
    data class Failed(val trouble: Trouble) : Surprise
}

/** What "Surprise me" can choose from, in a random order. */
class Drawn(private val finds: List<Found>, private val trouble: Trouble?) {
    /**
     * One of them, but not [current]. [now] is the way of what plays, null if nothing does. Something
     * less protected is only played after a question. The directory may have taken a minute to answer,
     * so all this must be how it is now and not how it was when the user asked.
     */
    fun pick(current: String?, now: Way?, wayOf: (Found) -> Way): Surprise {
        val playable = finds.filter { it.station.streamUrl != current && wayOf(it).works }
        val asProtected = playable.firstOrNull { now == null || !wayOf(it).isLessProtectedThan(now) }
        return when {
            asProtected != null -> Surprise.Plays(asProtected)
            playable.isNotEmpty() -> Surprise.Asks(playable.first())
            trouble != null -> Surprise.Failed(trouble)
            else -> Surprise.Nothing
        }
    }
}

/**
 * The lists of Browse: which directory is asked what, and when. They know nothing of the screen.
 * A list from before never replaces a newer one, because asking anew ends what is still under way.
 */
class BrowseLists(private val scope: CoroutineScope, private val ask: Directories) {
    var on by mutableStateOf(Switches())
        private set
    var choice by mutableStateOf(BrowseChoice())
        private set
    var web by mutableStateOf(Shelf())
        private set

    /** All of its stations, see [fitting]. */
    var hidden by mutableStateOf(Shelf())
        private set

    /** Null until they have come. */
    var countries by mutableStateOf<List<CountryInfo>?>(null)
        private set
    var tags by mutableStateOf<List<TagInfo>?>(null)
        private set
    var languages by mutableStateOf<List<LanguageInfo>?>(null)
        private set

    /** The user pulled the list down, and it is asked for again. */
    var refreshing by mutableStateOf(false)
        private set

    private var started = false
    private var webJob: Job? = null
    private var hiddenJob: Job? = null
    private var countriesJob: Job? = null
    private var again: Job? = null

    /** What [web] is the answer to. Null if it must be asked for. */
    private var webFor: List<WebSearch>? = null
    private var hiddenAsked = false

    /** [web] was to be asked for again while it was not chosen. */
    private var webMissedRetry = false

    /** What is still to be asked for [web], and what got no answer. */
    private var todo = emptyList<WebSearch>()
    private var failed = emptyList<WebSearch>()

    /** Nothing is sent before Browse is opened. */
    fun start() {
        started = true
        update()
    }

    fun switched(on: Switches) {
        if (on == this.on) return
        this.on = on
        choice = choice.within(on)
        if (!on.web) {
            endWeb()
            countriesJob?.cancel()
            countries = null
            tags = null
            languages = null
        }
        if (!on.hidden) {
            hiddenJob?.cancel()
            hiddenAsked = false
            hidden = Shelf()
        }
        update()
    }

    /** As after a start, unless nothing was chosen. */
    fun forget() {
        again?.cancel()
        if (choice == BrowseChoice().within(on)) return
        listOf(webJob, hiddenJob).forEach { it?.cancel() }
        started = false
        choice = BrowseChoice().within(on)
        endWeb()
        todo = emptyList()
        failed = emptyList()
        if (hidden.loading) hiddenAsked = false
        hidden = hidden.copy(loading = false)
    }

    /** [wait] is for words that are still being typed. */
    fun show(new: BrowseChoice, wait: Long = 0) {
        choice = new.within(on)
        update(wait)
    }

    private fun update(wait: Long = 0) {
        if (!started) return
        if (on.web && choice.networks.web) {
            if (webFor != choice.questions()) loadWeb(wait) else if (webMissedRetry) retryWeb()
        } else if (web.loading) endWeb()
        if (on.hidden && choice.networks.hidden && !hiddenAsked) loadHidden()
        if (on.web && countries == null && countriesJob?.isActive != true) loadCountries()
    }

    private fun endWeb() {
        webJob?.cancel()
        webFor = null
        webMissedRetry = false
        web = Shelf()
    }

    /** Asks again for everything that is shown. The stations stay until the answer comes. */
    fun refresh() {
        refreshing = true
        scope.launch {
            if (on.web && choice.networks.web) loadWeb(keep = true)
            if (on.hidden && choice.networks.hidden) loadHidden()
            if (on.web && countries == null) loadCountries()
            listOfNotNull(webJob, hiddenJob).forEach { it.join() }
            refreshing = false
        }
    }

    fun retryWeb() {
        if (!on.web || web.trouble == null || web.loading) return
        // The words of a search for Tor and I2P only are nothing for the web directory.
        webMissedRetry = !choice.networks.web
        if (webMissedRetry) return
        if (web.stations.isEmpty() || web.keptAt != null) return loadWeb(keep = web.keptAt != null)
        todo = failed + todo
        failed = emptyList()
        web = web.copy(loading = true, trouble = null)
        webJob = scope.launch { read(web.stations) }
    }

    fun retryHidden() {
        if (hidden.trouble != null && !hidden.loading) loadHidden()
    }

    /**
     * Searches go another way now, or go at all again. What is under way or was refused is asked for
     * once more, and what is there stays.
     */
    fun routeChanged() {
        if (!started) return
        if (web.loading) loadWeb(keep = web.stations.isNotEmpty()) else retryWeb()
        if (hidden.loading) loadHidden() else retryHidden()
        if (on.web && countries == null) loadCountries()
    }

    /**
     * Tor opens its port before it can reach anything, so what fails now is asked for twice more
     * in the first minute.
     */
    fun torAppeared() {
        again?.cancel()
        again = scope.launch {
            repeat(2) {
                delay(TOR_SETTLES_MS)
                if (web.trouble == Trouble.NO_ANSWER) retryWeb()
                if (hidden.trouble == Trouble.NO_ANSWER) retryHidden()
                if (started && on.web && countries == null && countriesJob?.isActive != true) loadCountries()
            }
        }
    }

    /** Tor runs, but only the directory of its own stations can use it. [isNew] is as in [torAppeared]. */
    fun torBeside(isNew: Boolean) {
        fun retry() {
            if (started && hidden.trouble == Trouble.NO_ANSWER) retryHidden()
        }
        retry()
        if (!isNew) return
        again?.cancel()
        again = scope.launch {
            repeat(2) {
                delay(TOR_SETTLES_MS)
                retry()
            }
        }
    }

    /** The phone has a network again. */
    fun online() {
        if (web.trouble == Trouble.OFFLINE) retryWeb()
        if (hidden.trouble == Trouble.OFFLINE) retryHidden()
        if (on.web && countries == null && countriesJob?.isActive != true) loadCountries()
    }

    private fun loadWeb(wait: Long = 0, keep: Boolean = false) {
        webMissedRetry = false
        webJob?.cancel()
        val questions = choice.questions()
        webFor = questions
        todo = questions
        failed = emptyList()
        web = if (keep) web.copy(loading = true, trouble = null) else Shelf(loading = true)
        webJob = scope.launch {
            delay(wait)
            read(emptyList())
        }
    }

    /** The end of the list is seen. */
    fun more() {
        if (web.loading || web.ended || web.trouble != null || todo.isEmpty() || !on.web || !choice.networks.web) return
        web = web.copy(loading = true)
        webJob = scope.launch { read(web.stations) }
    }

    /** Adds to [known] until there is something new to see, or nothing left to ask. */
    private suspend fun read(known: List<Found>) {
        val searching = choice.searching
        val stations = LinkedHashMap<String, Found>()
        known.associateByTo(stations) { it.key }
        var trouble: Trouble? = null
        var copyAt = web.copyAt.takeIf { known.isNotEmpty() }
        while (todo.isNotEmpty() && stations.size < known.size + ENOUGH) {
            // What has the words in its name comes first. The others only if that is not enough.
            val round = if (todo.first().name != null) todo.take(1) else todo
            val answers = coroutineScope { round.map { async { ask.web(it, keep = !searching && it.offset == 0) } }.awaitAll() }
            val rest = mutableListOf<WebSearch>()
            for ((question, answer) in round.zip(answers)) {
                if (answer is Answer.Got) {
                    copyAt = answer.value.copyAt ?: copyAt
                    answer.value.stations.forEach { station ->
                        // A genre is asked for by a part of its name, which others may have too.
                        if (choice.genre?.let { hasGenre(station.tags, it) } != false) {
                            Found(station.toRadioStation(), station.tags, station.state).let { stations.putIfAbsent(it.key, it) }
                        }
                    }
                    if (answer.value.received >= question.limit) rest += question.copy(offset = question.offset + question.limit)
                } else {
                    failed = failed + question
                    trouble = trouble ?: troubleOf(answer)
                }
            }
            todo = rest + todo.drop(round.size)
            if (stations.size > known.size) web = Shelf(stations.values.toList(), loading = todo.isNotEmpty() && stations.size < known.size + ENOUGH, copyAt = copyAt)
        }
        if (stations.isEmpty() && trouble != null && web.stations.isNotEmpty() && web.keptAt == null) {
            // They answer the same questions, and are only a little older.
            web = web.copy(loading = false, ended = false, trouble = trouble)
        } else if (stations.isEmpty() && trouble != null) {
            val kept = if (searching || trouble == Trouble.BLOCKED) null else ask.keptWeb(choice.questions().first())
            val before = kept?.value?.stations.orEmpty().map { Found(it.toRadioStation(), it.tags, it.state) }.distinctBy { it.key }
            web = Shelf(before, trouble = trouble, keptAt = kept?.at.takeIf { before.isNotEmpty() })
        } else {
            // A question without an answer is only asked again when the others are used up.
            val missing = if (todo.isEmpty() && failed.isNotEmpty()) trouble ?: web.trouble ?: Trouble.NO_ANSWER else null
            web = Shelf(stations.values.toList(), ended = todo.isEmpty() && failed.isEmpty(), trouble = missing, copyAt = copyAt)
        }
    }

    private fun troubleOf(answer: Answer<*>) = when {
        answer == Answer.Refused -> Trouble.BLOCKED
        ask.isOffline() -> Trouble.OFFLINE
        else -> Trouble.NO_ANSWER
    }

    private fun loadHidden() {
        hiddenJob?.cancel()
        hiddenAsked = true
        hidden = hidden.copy(loading = true, trouble = null)
        hiddenJob = scope.launch {
            val answer = ask.hidden()
            if (answer is Answer.Got) {
                hidden = Shelf(answer.value.map { it.found() }, ended = true)
                return@launch
            }
            val trouble = troubleOf(answer)
            if (hidden.stations.isNotEmpty() && hidden.keptAt == null) {
                hidden = hidden.copy(loading = false, trouble = trouble)
                return@launch
            }
            val kept = if (trouble == Trouble.BLOCKED) null else ask.keptHidden()
            hidden = Shelf(kept?.value.orEmpty().map { it.found() }, trouble = trouble, keptAt = kept?.at)
        }
    }

    private fun loadCountries() {
        if (!started) return
        countriesJob?.cancel()
        countriesJob = scope.launch { (ask.countries() as? Answer.Got)?.let { if (it.value.isNotEmpty()) countries = it.value } }
    }

    /** For the sheet with all genres. Without an answer it has those that the app knows. */
    fun loadTags() {
        if (on.web && tags == null) scope.launch { (ask.tags() as? Answer.Got)?.let { tags = it.value } }
    }

    fun loadLanguages() {
        if (on.web && languages == null) scope.launch { (ask.languages() as? Answer.Got)?.let { languages = it.value } }
    }

    /** Random stations of the choice. */
    suspend fun surprise(): Drawn {
        val asked = choice
        val switches = on
        val finds = mutableListOf<Found>()
        var trouble: Trouble? = null
        if (switches.web && asked.networks.web) {
            // The words may stand in the name or somewhere else. Only as many are asked as needed.
            for (question in asked.copy(order = WebOrder.RANDOM).questions()) {
                when (val answer = ask.web(question.copy(limit = 15))) {
                    is Answer.Got -> finds += answer.value.stations.filter { asked.genre == null || hasGenre(it.tags, asked.genre) }
                        .map { Found(it.toRadioStation(), it.tags, it.state) }
                    else -> trouble = trouble ?: troubleOf(answer)
                }
                if (finds.isNotEmpty()) break
            }
        }
        if (switches.hidden && asked.networks.hidden) {
            finds += hidden.stations.fitting(asked).filter { it.online == true }.shuffled()
            if (finds.isEmpty() && trouble == null) trouble = hidden.trouble
        }
        return Drawn(finds, trouble)
    }

    private companion object {
        /** Fewer new ones than this do not fill a screen. */
        const val ENOUGH = 10
        const val TOR_SETTLES_MS = 25_000L
    }
}
