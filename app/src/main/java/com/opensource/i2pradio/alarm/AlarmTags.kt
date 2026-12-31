package com.opensource.i2pradio.alarm

import android.content.Context
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.utils.HiddenSettings
import com.opensource.i2pradio.utils.LibraryRows
import java.security.SecureRandom

/**
 * Numbers for the stations of the alarms, instead of those in the library. The alarms can be read by everybody who has the files
 * of the phone, and the stations that come with the app have the same ids on every phone. So with an encrypted library only that
 * knows which station a tag means.
 *
 * What a number is can be seen from its size, because the switch from one to the other may be cut off in the middle.
 */
internal object AlarmTags {
    private const val PREFIX = "alarm_tag/"
    private const val FIRST = 1L shl 40
    private const val END = 1L shl 62

    fun isTag(number: Long): Boolean = number >= FIRST

    /** By the tag: stations of alarms that were saved when the library could not take the tag, because the app was just left for example. */
    private val waiting = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    /** In the open library, when it was last read. */
    @Volatile private var known = emptyMap<Long, Long>()
    /** What [make] has written may not be on the disk. */
    @Volatile private var isUnsure = false

    /** In the place of [stationId] while the library can't take a tag. If a new one never gets there, the alarm rings with the sound of the phone. */
    fun later(stationId: Long): Long = known[stationId].takeUnless { isUnsure } ?: random().also { waiting[it] = stationId }

    fun isWaiting(number: Long) = waiting.containsKey(number)
    fun arrived(numbers: Collection<Long>) = numbers.forEach(waiting::remove)

    /** What the numbers of alarms mean, with [tags] as [all] or [make] returns them. */
    fun stations(tags: Map<Long, Long>): Map<Long, Long> = waiting + tags.entries.associate { it.value to it.key }

    /** By the id of the station. */
    fun all(library: RadioDatabase): Map<Long, Long> = LibraryRows.all(library.openHelper.writableDatabase, PREFIX)
        .entries.associate { it.key.removePrefix(PREFIX).toLong() to it.value.toLong() }.also { known = it }

    /**
     * All, and new ones for those of [stationIds] that have none.
     * @return null if they are not on the disk for sure
     */
    fun make(library: RadioDatabase, stationIds: Collection<Long>, isOpen: (RadioDatabase) -> Boolean): Map<Long, Long>? = synchronized(this) {
        val there = all(library)
        val new = stationIds.map { waiting[it] ?: it }.filter { it != 0L && !isTag(it) && it !in there }.distinct().associateWith { random() }
        if (new.isEmpty() && !isUnsure) return there
        if (new.isNotEmpty()) LibraryRows.put(library.openHelper.writableDatabase, new.entries.associate { "$PREFIX${it.key}" to it.value.toString() })
        isUnsure = !HiddenSettings.isWrittenBack(library)
        (there + new).takeIf { !isUnsure && isOpen(library) }
    }

    fun forget(library: RadioDatabase) {
        LibraryRows.delete(library.openHelper.writableDatabase, PREFIX)
        known = emptyMap()
    }

    /**
     * Another library begins, and counts its stations from the start. An alarm that kept the id of one would get another station.
     * Now it has none, as if its station was deleted.
     */
    fun loosen(context: Context) {
        waiting.clear()
        known = emptyMap()
        AlarmStore.get(context).update { state ->
            state.copy(alarms = state.alarms.map { if (it.stationId == 0L || isTag(it.stationId)) it else it.copy(stationId = random()) })
        }
    }

    private fun random() = FIRST + (SecureRandom().nextLong() and Long.MAX_VALUE) % (END - FIRST)
}
