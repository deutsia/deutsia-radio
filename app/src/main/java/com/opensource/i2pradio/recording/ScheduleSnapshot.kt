package com.opensource.i2pradio.recording

import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.net.StationRoute
import org.json.JSONObject

/** All that is needed to run a schedule without the library. Holds a readable proxy login. */
data class ScheduleSnapshot(
    val scheduleId: Long,
    /** 0 as in [nameless]. */
    val stationId: Long,
    val stationName: String,
    val station: StationRoute,
    val hlsHint: Boolean,
    val codecHint: String,
    val timing: ScheduleTiming
) {
    fun toSource() = RecordingSource(stationId, station, hlsHint, codecHint)

    /** Without what a recording does not need. For an encrypted library. One for every week has the day on which it was set. */
    internal fun nameless() = copy(stationId = 0, stationName = "", timing = if (timing.isWeekly) timing.copy(epochDay = 0) else timing)

    // The generated version would print the name of the station.
    override fun toString() = "ScheduleSnapshot($scheduleId, $station)"

    internal fun toJson(): String = JSONObject()
        .put("scheduleId", scheduleId)
        .put("stationId", stationId)
        .put("stationName", stationName)
        .putStation(station)
        .put("hlsHint", hlsHint)
        .put("codecHint", codecHint)
        .put("weekdays", timing.weekdays)
        .put("epochDay", timing.epochDay)
        .put("startMinute", timing.startMinute)
        .put("endMinute", timing.endMinute)
        .put("timeZone", timing.timeZone)
        .toString()

    companion object {
        /** @param password the station's proxy password, decrypted */
        fun of(schedule: ScheduledRecording, station: RadioStation, password: String): ScheduleSnapshot {
            return ScheduleSnapshot(
                scheduleId = schedule.id,
                stationId = station.id,
                stationName = station.name,
                station = storedRouteOf(station, password),
                hlsHint = station.hlsHint,
                codecHint = station.codecHint,
                timing = schedule.timing
            )
        }

        /**
         * Nothing is replaced by a default, see [stationRouteOf].
         * @throws Exception if anything is missing or unknown
         */
        internal fun fromJson(json: String): ScheduleSnapshot = JSONObject(json).run {
            ScheduleSnapshot(
                scheduleId = getLong("scheduleId"),
                stationId = getLong("stationId"),
                stationName = getString("stationName"),
                station = stationRouteOf(this),
                hlsHint = getBoolean("hlsHint"),
                codecHint = getString("codecHint"),
                timing = ScheduleTiming(
                    weekdays = getInt("weekdays"),
                    epochDay = getLong("epochDay"),
                    startMinute = getInt("startMinute"),
                    endMinute = getInt("endMinute"),
                    timeZone = getString("timeZone")
                )
            )
        }
    }
}
