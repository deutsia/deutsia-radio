package com.opensource.i2pradio.alarm

import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Sets an alarm and ends, and the app with it. For what a test can't do while it runs: kill the app, start the phone
 * again. "am instrument -e class ...AlarmFromShell -e minutes 2 -e url http://10.0.2.2:8123/live -e network TOR", then
 * watch "dumpsys audio" and the server. Without "minutes" all alarms are removed, without "url" there is no station.
 */
class AlarmFromShell {
    @Test
    fun set() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.containsKey("shell"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alarms = AlarmRepository(context)
        AlarmStore.get(context).state.value.alarms.forEach { alarms.delete(it.id) }
        val minutes = arguments.getString("minutes")?.toInt() ?: return@runBlocking
        val stationId = arguments.getString("url")?.let { url ->
            val network = arguments.getString("network") ?: "NONE"
            RadioRepository(context).insertStation(
                RadioStation(name = "From the shell", streamUrl = url, codecHint = "MP3", proxyType = network, useProxy = network != "NONE")
            )
        } ?: 0
        val now = java.util.Calendar.getInstance()
        val minute = (now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE) + minutes) % 1440
        check(alarms.save(Alarm(minute = minute, stationId = stationId)).hasStation)
    }
}
