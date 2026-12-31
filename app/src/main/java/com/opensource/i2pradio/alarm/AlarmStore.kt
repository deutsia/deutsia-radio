package com.opensource.i2pradio.alarm

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.recording.DeviceKeyFile
import com.opensource.i2pradio.recording.stationRouteOf
import com.opensource.i2pradio.recording.putStation
import com.opensource.i2pradio.utils.commitAnew
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The alarms. Not in the library, which may be locked when one rings, and not encrypted: they must
 * also be found before the phone is unlocked for the first time after a start, and when its
 * keystore fails. So nothing here says which station it is, only its number in the library, or with
 * an encrypted one a tag, see [AlarmTags].
 */
internal class AlarmStore(context: Context, file: String = FILE) {

    private val prefs = context.createDeviceProtectedStorageContext().getSharedPreferences(file, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<AlarmState> = _state.asStateFlow()

    /** False if the last change is not on the disk. The next one tries again. */
    @Volatile
    var isSaved = true
        private set

    private fun read(): AlarmState = try {
        prefs.getString(STATE, null)?.let(AlarmState::fromJson) ?: AlarmState()
    } catch (e: Exception) {
        Log.e("AlarmStore", "The alarms can't be read: ${e.javaClass.simpleName}")
        AlarmState()
    }

    /** What was changed counts also if the storage is full, as long as the app lives. */
    @Synchronized
    fun update(change: (AlarmState) -> AlarmState): AlarmState {
        val changed = change(_state.value)
        if (changed != _state.value || !isSaved) {
            isSaved = prefs.commitAnew { putString(STATE, changed.toJson()) }
            if (!isSaved) Log.e("AlarmStore", "The alarms can't be saved")
            _state.value = changed
        }
        return changed
    }

    /** What the volume of alarms was set to for a ring, because the user had it at 0. Else 0. */
    var raisedVolume: Int
        get() = prefs.getInt(VOLUME, 0)
        set(value) = prefs.edit().run { if (value == 0) remove(VOLUME) else putInt(VOLUME, value) }.apply()

    companion object {
        private const val FILE = "alarms"
        private const val STATE = "state"
        private const val VOLUME = "volume"

        @Volatile
        @SuppressLint("StaticFieldLeak") // The application
        private var instance: AlarmStore? = null

        fun get(context: Context): AlarmStore = instance ?: synchronized(this) {
            instance ?: AlarmStore(context.applicationContext).also { instance = it }
        }
    }
}

/** All that is needed to play the station of an alarm without the library. Holds a readable proxy login. */
internal data class AlarmStation(
    val id: Long, val name: String, val station: StationRoute, val hlsHint: Boolean, val codecHint: String,
    /** For the same plate as in the library. */
    val plateId: String
) {
    /** Without what an alarm does not need. For an encrypted library. */
    fun nameless() = copy(name = "", plateId = "")

    // The generated version would print the name of the station.
    override fun toString() = "AlarmStation($id, $station)"

    fun toJson(): JSONObject = JSONObject()
        .put("stationId", id)
        .put("stationName", name)
        .putStation(station)
        .put("hlsHint", hlsHint)
        .put("codecHint", codecHint)
        .put("plateId", plateId)

    companion object {
        /** @throws Exception if anything is missing or unknown, as for [com.opensource.i2pradio.recording.ScheduleSnapshot] */
        fun fromJson(json: JSONObject): AlarmStation = json.run {
            AlarmStation(
                getLong("stationId"), getString("stationName"), stationRouteOf(this), getBoolean("hlsHint"), getString("codecHint"), getString("plateId")
            )
        }
    }
}

/**
 * Copies of the stations of the alarms that are switched on, encrypted with a key of this phone.
 * Written only by [com.opensource.i2pradio.recording.ScheduleRepository.sync], together with those
 * of the scheduled recordings. Slow at first use. Call it off the main thread.
 */
internal class AlarmStations(context: Context, file: String = FILE) {

    private val file = DeviceKeyFile(context, file, "stations")

    /** @throws Exception if the file can't be read, maybe only for now */
    fun all(): List<AlarmStation> {
        val entries = JSONArray(file.read() ?: return emptyList())
        return (0 until entries.length()).mapNotNull { index ->
            try {
                AlarmStation.fromJson(entries.getJSONObject(index))
            } catch (e: Exception) {
                file.log("has a station that can't be read", e)
                null
            }
        }
    }

    /** @return false if they can't be saved. What is on the disk is then out of date or gone. */
    fun replaceAll(stations: List<AlarmStation>): Boolean {
        // No file for somebody without alarms
        if (stations.isEmpty()) {
            file.delete()
            return !file.exists()
        }
        val entries = JSONArray(stations.map { it.toJson() }).toString()
        val isKnown = try { file.holds(entries) } catch (e: Exception) { false }
        return isKnown || file.write(entries)
    }

    companion object {
        /** Also named in OldSettings, or its key could be replaced. */
        private const val FILE = "alarm_stations"

        @Volatile
        @SuppressLint("StaticFieldLeak") // The application
        private var instance: AlarmStations? = null

        /** Only one, because two that create the file at the same time would each make a key for it. */
        fun get(context: Context): AlarmStations = instance ?: synchronized(this) {
            instance ?: AlarmStations(context.applicationContext).also { instance = it }
        }
    }
}
