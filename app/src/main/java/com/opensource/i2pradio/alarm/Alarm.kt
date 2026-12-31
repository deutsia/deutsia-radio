package com.opensource.i2pradio.alarm

import com.opensource.i2pradio.recording.ScheduleTiming
import org.json.JSONArray
import org.json.JSONObject

/** An alarm as the user set it. The time is that of the clock of the phone, wherever it is. */
data class Alarm(
    /** 0 for one that is not saved yet. */
    val id: Long = 0,
    /** Minutes after midnight. */
    val minute: Int,
    /** Bits as in [ScheduleTiming]. 0: only once, on [epochDay]. */
    val weekdays: Int = 0,
    /** In days since 1 January 1970. Set by [AlarmRepository.save] for one that rings once. */
    val epochDay: Long = 0,
    /** In the library. 0: only the sound of the phone. */
    val stationId: Long = 0,
    val isEnabled: Boolean = true,
    /** The last day on which it has rung. It rings once a day, also if the clock is set back. */
    val doneDay: Long? = null,
    /** The day that the user left out. */
    val skippedDay: Long? = null,
    val snoozedUntil: Long? = null,
    /** When the ring of [doneDay] was due. Over the date line that day can come again, and it rings again then. */
    val doneAt: Long? = null
) {
    val isWeekly: Boolean get() = weekdays != 0
    val isValid: Boolean get() = minute in 0 until ScheduleTiming.DAY_MINUTES && weekdays in 0..ScheduleTiming.ALL_DAYS && epochDay >= 0
}

/** What rings now. Kept on the disk, so that it goes on if the app dies. */
data class Ringing(
    val ids: Set<Long>,
    /** The time to which the first of them was set. */
    val since: Long,
    /** When the last alarm joined. The time until it ends by itself runs from here. */
    val joinedAt: Long,
    /** How often the app had to begin with it. */
    val starts: Int = 1
)

/** All about the alarms that is stored. */
data class AlarmState(
    val alarms: List<Alarm> = emptyList(),
    val ringing: Ringing? = null,
    /** What should have rung since then, and did not, was missed. */
    val lookedAt: Long = 0
) {
    /** [ringing], unless the app died with it and it is over by now. */
    fun ringingAt(now: Long): Ringing? = ringing?.takeIf { now - it.joinedAt < AlarmTiming.LATE_MILLIS }

    fun toJson(): String = JSONObject()
        .put("alarms", JSONArray(alarms.map { alarm ->
            JSONObject()
                .put("id", alarm.id)
                .put("minute", alarm.minute)
                .put("weekdays", alarm.weekdays)
                .put("epochDay", alarm.epochDay)
                .put("stationId", alarm.stationId)
                .put("isEnabled", alarm.isEnabled)
                .putOpt("doneDay", alarm.doneDay)
                .putOpt("skippedDay", alarm.skippedDay)
                .putOpt("snoozedUntil", alarm.snoozedUntil)
                .putOpt("doneAt", alarm.doneAt)
        }))
        .putOpt("ringing", ringing?.let {
            JSONObject().put("ids", JSONArray(it.ids.toList())).put("since", it.since).put("joinedAt", it.joinedAt).put("starts", it.starts)
        })
        .put("lookedAt", lookedAt)
        .toString()

    companion object {
        /** @throws org.json.JSONException if anything is missing */
        fun fromJson(json: String): AlarmState = JSONObject(json).run {
            fun JSONObject.longOrNull(name: String) = if (has(name)) getLong(name) else null
            val alarms = getJSONArray("alarms")
            AlarmState(
                alarms = List(alarms.length()) { index ->
                    alarms.getJSONObject(index).run {
                        Alarm(
                            id = getLong("id"),
                            minute = getInt("minute"),
                            weekdays = getInt("weekdays"),
                            epochDay = getLong("epochDay"),
                            stationId = getLong("stationId"),
                            isEnabled = getBoolean("isEnabled"),
                            doneDay = longOrNull("doneDay"),
                            skippedDay = longOrNull("skippedDay"),
                            snoozedUntil = longOrNull("snoozedUntil"),
                            doneAt = longOrNull("doneAt")
                        )
                    }
                },
                ringing = optJSONObject("ringing")?.run {
                    val ids = getJSONArray("ids")
                    Ringing(List(ids.length()) { ids.getLong(it) }.toSet(), getLong("since"), getLong("joinedAt"), getInt("starts"))
                },
                lookedAt = getLong("lookedAt")
            )
        }
    }
}
