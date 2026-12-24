package com.opensource.i2pradio.recording

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.ScheduledRecording
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What the user does with a station of the real library reaches the copy that alarms read. */
@RunWith(AndroidJUnit4::class)
class StationChangeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val library = RadioRepository(context)
    private val schedules = ScheduleRepository(context)

    @Test
    fun editingDeletingAndUndoReachTheAlarms() = runBlocking {
        val stationId = library.insertStation(RadioStation(name = "Planned", streamUrl = "http://planned.invalid/1"))
        val station = library.getStationById(stationId)!!
        // Two days from now, so that nothing starts meanwhile.
        val day = System.currentTimeMillis() / 86_400_000 + 2
        val timing = ScheduleTiming(weekdays = 0, epochDay = day, startMinute = 60, endMinute = 61, timeZone = "UTC")
        val id = schedules.save(ScheduledRecording(stationId = stationId, stationName = station.name, timing = timing)).id
        try {
            alarmsHave(id, "http://planned.invalid/1")
            library.updateStation(station.copy(streamUrl = "http://planned.invalid/2"))
            alarmsHave(id, "http://planned.invalid/2")
            library.deleteStationsByIds(listOf(stationId))
            alarmsHave(id, null)
            library.restoreStation(station)
            alarmsHave(id, "http://planned.invalid/1")
            library.deleteStation(station)
            alarmsHave(id, null)
        } finally {
            schedules.delete(id)
            library.deleteStation(station)
        }
    }

    private suspend fun alarmsHave(id: Long, address: String?) {
        val store = ScheduleStore.get(context)
        val came = withTimeoutOrNull(10_000) { while (store.get(id)?.station?.url != address) delay(50); true }
        assertTrue("Expected $address, but it is ${store.get(id)?.station?.url}", came == true)
    }
}
