package com.opensource.i2pradio.ui.trial

import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.ui.player.DialRelease
import com.opensource.i2pradio.ui.player.releaseOf

/** An invented station. Nothing here ever connects to anything. */
data class TrialStation(
    val name: String,
    val about: String,
    val route: ProxyType,
    val title: String = "",
    val artist: String = "",
    val codec: String = "MP3 128",
    val initials: String = name.take(2),
    val cabinet: Int = 0,
    val pattern: Int = 0
)

enum class TrialPhase { PLAYING, CONNECTING, STOPPED, BLOCKED, I2P_DOWN, NOTHING }

@Stable
class TrialPlayer(count: Int = 38, index: Int = 1, phase: TrialPhase = TrialPhase.PLAYING) {
    var stations by mutableStateOf(trialStations(count))
        private set
    var index by mutableIntStateOf(index.coerceIn(0, count - 1))
        private set
    var phase by mutableStateOf(phase)
        private set

    /** A less protected station that waits for a tap on the centre. The old one plays on. */
    var pending: Int? by mutableStateOf(null)
        private set

    var stops by mutableIntStateOf(0)
        private set
    var plays by mutableIntStateOf(0)
        private set
    var questions by mutableIntStateOf(0)
        private set
    var kept by mutableIntStateOf(0)
        private set

    init {
        if (phase == TrialPhase.I2P_DOWN) show(phase)
    }

    val station get() = stations[index]

    /** Every invented station starts as liked. */
    private val unliked = mutableStateSetOf<String>()
    val liked get() = station.name !in unliked

    fun like(yes: Boolean) {
        if (yes) unliked -= station.name else unliked += station.name
    }

    fun neighbour(by: Int, of: Int = index) = stations[(of + by).mod(stations.size)]

    fun centre() {
        val waiting = pending
        when {
            waiting != null -> play(waiting)
            phase == TrialPhase.PLAYING || phase == TrialPhase.CONNECTING -> {
                phase = TrialPhase.STOPPED
                stops++
                log("stop")
            }
            else -> play(index)
        }
    }

    fun release(chosen: Int) {
        when (releaseOf(chosen == index, station.route, stations[chosen].route)) {
            DialRelease.KEEP -> {
                pending = null
                kept++
                log("keep")
            }
            DialRelease.PLAY -> play(chosen)
            DialRelease.ASK -> {
                pending = chosen
                questions++
                log("ask ${chosen + 1}")
            }
        }
    }

    /** A button names its station, so a tap on it is a clear wish and needs no question. */
    fun skip(by: Int) = play((index + by).mod(stations.size))

    fun dropPending() {
        if (pending == null) return
        pending = null
        log("drop")
    }

    fun connected() {
        if (phase == TrialPhase.CONNECTING) phase = TrialPhase.PLAYING
    }

    fun show(phase: TrialPhase, count: Int = stations.size) {
        if (count != stations.size) stations = trialStations(count)
        index = if (phase == TrialPhase.I2P_DOWN) stations.indexOfFirst { it.route == ProxyType.I2P } else 1
        pending = null
        this.phase = phase
    }

    private fun play(chosen: Int) {
        index = chosen
        pending = null
        phase = TrialPhase.CONNECTING
        plays++
        log("play ${chosen + 1} ${station.route}")
    }

    private fun log(what: String) {
        Log.i(TAG, what)
    }

    companion object {
        const val TAG = "DialTrial"
    }
}

private val named = listOf(
    TrialStation("Kanal 16", "Harbour radio", ProxyType.TOR, "Weather for the Outer Banks", "", initials = "16", cabinet = 5, pattern = 4),
    TrialStation("Low Tide Radio", "Ambient, Faroe Islands", ProxyType.TOR, "Slow Light Over the Harbour", "Maren Holt & the Quiet Engines", initials = "Lt"),
    TrialStation("Harbour FM 88.2", "News and talk, Ireland", ProxyType.NONE, "The Late Shipping Forecast", "with Aoife Brennan", "AAC 96", "88.2", 1, 2),
    TrialStation("Nachtmusik aus der Alten Spinnerei", "Classical, Germany", ProxyType.TOR, "Notturno in Es", "", "MP3 192", "Nm", 1, 3),
    TrialStation("Purple Static", "Drone, noise", ProxyType.I2P, "Room Tone for an Empty Exchange", "Halvard Null", "OGG 96", "Ps", 2, 1),
    TrialStation("WKLM The Basement", "Funk, soul", ProxyType.CUSTOM, "Two Flights Down", "The Boiler Room Five", initials = "Wk", cabinet = 4, pattern = 2),
    TrialStation("Kringkasting Bærum og Omegn", "Community, Norway", ProxyType.NONE, codec = "MP3 64", initials = "Kb", cabinet = 3, pattern = 3),
    TrialStation("Onion Jazz Cellar", "Jazz", ProxyType.TOR, "Blue Peel", "", initials = "Oj", cabinet = 4, pattern = 2)
)

private fun trialStations(count: Int) = List(count) { i ->
    named.getOrNull(i) ?: TrialStation(
        "Test Station ${i + 1}", "Invented",
        // Mostly hidden, with a few open ones to run into.
        when (i % 9) { 4 -> ProxyType.NONE; 6 -> ProxyType.I2P; 7 -> ProxyType.CUSTOM; else -> ProxyType.TOR },
        initials = "${i + 1}", cabinet = i % 8, pattern = i % 5
    )
}
