package com.opensource.i2pradio.recording

import android.content.Context
import com.opensource.i2pradio.utils.LibraryLock
import org.json.JSONArray
import org.json.JSONObject

enum class RunState {
    /** Under way, or it was when the app ended. */
    RUNNING,
    SAVED,
    /** Something is missing: at the start, at the end or in the middle. */
    PARTLY,
    /** There is nothing. */
    MISSED
}

/** Why something is missing. */
enum class RunReason {
    /** The user stopped it. */
    STOPPED,
    /** The schedule or its station was changed, switched off or deleted meanwhile. */
    CHANGED,
    /** Tor or the required proxy was not there. Nothing was sent. */
    BLOCKED,
    NO_CONNECTION,
    CANNOT_SAVE,
    /** The phone was off, or the app was stopped, when it should have begun. */
    NOT_STARTED,
    /** The same, and the app has no permission to start on time. */
    NOT_ALLOWED,
    /** The app was stopped during the recording. */
    APP_STOPPED,
    /** A change had not reached the alarms, so nothing was sent on a way that may be the old one. */
    OUT_OF_DATE,
    /** The station said that this was all. */
    STREAM_ENDED
}

/**
 * How one scheduled recording went.
 * @property recordedMillis without the gaps
 * @property files paths for the user. Those cut off with the app are not among them.
 */
data class ScheduleRun(
    val window: RecordingWindow,
    val state: RunState = RunState.RUNNING,
    val reason: RunReason? = null,
    val recordedMillis: Long = 0,
    val files: List<String> = emptyList()
) {
    /** The user stopped it, but it was cut off with the app before. Null if there is nothing left to stop. */
    internal fun stoppedAfterCutOff(now: Long): ScheduleRun? = if (state != RunState.RUNNING || window.endMillis <= now) null else copy(
        state = if (recordedMillis > 0) RunState.PARTLY else RunState.MISSED, reason = RunReason.STOPPED
    )
}

/**
 * What is known about a schedule, apart from what the user planned.
 * @property planned The recording that should come next, or runs. If it is over and there is
 *   no [run] for it, it was missed.
 * @property plannedAt since when that is known, 0 if it was before the start
 * @property run the last one
 */
data class ScheduleHistory(
    val planned: RecordingWindow? = null,
    val plannedAt: Long = 0,
    val run: ScheduleRun? = null
) {
    /** Nothing that happens from now on depends on [run] any more. */
    internal fun isOver(now: Long): Boolean = run != null && run.state != RunState.RUNNING && run.window.endMillis <= now && planned != run.window
}

/**
 * How the schedules went. Not in the library, because recordings run while that is locked.
 * Encrypted with a key of this device: the files are named after stations. With an encrypted library they are not named
 * here, and what is over moves into it, see [ScheduleRepository].
 * Never throws. Call it off the main thread.
 */
class ScheduleLog internal constructor(
    context: Context, file: String, private val namesFiles: () -> Boolean = { !LibraryLock.isEncrypted(context) }
) {

    private val file = DeviceKeyFile(context, file, HISTORY)
    private var known: Map<Long, ScheduleHistory>? = null
    private var isSaved = true

    /** By the id of the schedule. */
    @Synchronized
    fun all(): Map<Long, ScheduleHistory> = known ?: try {
        parse(file.read())
    } catch (e: Exception) {
        file.log("can't be read", e)
        emptyMap()
    }.also { known = it }

    /**
     * Change all of it at once.
     * @return false if it is not on the disk. The next change tries again.
     */
    @Synchronized
    fun update(change: (Map<Long, ScheduleHistory>) -> Map<Long, ScheduleHistory>): Boolean {
        val before = all()
        val after = change(before).let { all -> if (namesFiles()) all else all.mapValues { (_, history) -> history.copy(run = history.run?.copy(files = emptyList())) } }
        if (after == before && isSaved) return true
        known = after
        isSaved = file.write(JSONArray(after.map { (id, history) -> toJson(id, history) }).toString())
        return isSaved
    }

    /**
     * Does nothing if the schedule was deleted.
     * @param change gets the last run and returns the new one, or null for no change
     */
    fun updateRun(scheduleId: Long, change: (ScheduleRun?) -> ScheduleRun?) = update { all ->
        val history = all[scheduleId]
        val run = history?.let { change(it.run) }
        if (run == null) all else all + (scheduleId to history.copy(run = run))
    }

    private fun toJson(id: Long, history: ScheduleHistory) = JSONObject().put("id", id).apply {
        history.planned?.let { put("planned", toJson(it)).put("plannedAt", history.plannedAt) }
        history.run?.let { put(it) }
    }

    private fun parse(text: String?): Map<Long, ScheduleHistory> {
        val entries = JSONArray(text ?: return emptyMap())
        return (0 until entries.length()).associate { index ->
            entries.getJSONObject(index).run {
                getLong("id") to ScheduleHistory(
                    planned = optJSONArray("planned")?.let(::window),
                    plannedAt = optLong("plannedAt"),
                    run = if (has("window")) runOf(this) else null
                )
            }
        }
    }

    companion object {
        private fun toJson(window: RecordingWindow) = JSONArray(listOf(window.startMillis, window.endMillis))

        private fun JSONObject.put(run: ScheduleRun) =
            put("window", toJson(run.window)).put("state", run.state.name).putOpt("reason", run.reason?.name)
                .put("recorded", run.recordedMillis).put("files", JSONArray(run.files))

        internal fun textOf(run: ScheduleRun): String = JSONObject().put(run).toString()

        internal fun runOf(json: JSONObject): ScheduleRun = json.run {
            ScheduleRun(
                window = window(getJSONArray("window")),
                state = RunState.valueOf(getString("state")),
                reason = if (has("reason")) RunReason.valueOf(getString("reason")) else null,
                recordedMillis = getLong("recorded"),
                files = getJSONArray("files").let { files -> List(files.length()) { files.getString(it) } }
            )
        }

        private fun window(json: JSONArray) = RecordingWindow(json.getLong(0), json.getLong(1))

        private const val FILE = "scheduled_recordings_log"
        private const val HISTORY = "history"

        @Volatile
        private var instance: ScheduleLog? = null

        fun get(context: Context): ScheduleLog = instance ?: synchronized(this) {
            instance ?: ScheduleLog(context.applicationContext, FILE).also { instance = it }
        }
    }
}
