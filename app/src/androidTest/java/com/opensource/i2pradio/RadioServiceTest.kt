package com.opensource.i2pradio

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.os.IBinder
import android.os.SystemClock
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.PlaybackError
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the service does with its connections. */
class RadioServiceTest : RealAppTest() {

    /** Paused with a key or by the headphones, its player goes on asking what is new. */
    @Test
    fun aPausedLiveStationIsLeftAfterAWhile() {
        val parts = (0..3).map { test.context.assets.open("streams/hls/live$it.ts").use { file -> file.readBytes() } }
        val begin = SystemClock.elapsedRealtime()
        LocalServer.radio { path ->
            if (path.endsWith(".ts")) parts[path.substringAfterLast('/').removeSuffix(".ts").toInt() % 4] else {
                val first = (SystemClock.elapsedRealtime() - begin) / 3_000
                val list = (first..first + 4).joinToString("") { "#EXT-X-DISCONTINUITY\n#EXTINF:3.0,\n$it.ts\n" }
                "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:3\n#EXT-X-MEDIA-SEQUENCE:$first\n#EXT-X-DISCONTINUITY-SEQUENCE:$first\n$list".toByteArray()
            }
        }.use { station ->
            val delay = RadioService.SESSION_DEACTIVATE_DELAY
            RadioService.SESSION_DEACTIVATE_DELAY = 10_000
            try {
                play(near.copy(streamUrl = "${station.url}/live.m3u8"))
                tell(RadioService.ACTION_PAUSE)
                phase(Phase.PAUSED)
                Thread.sleep(6_000)
                assertEquals(Phase.PAUSED, states.playback.value.phase)
                phase(Phase.STOPPED)
                Thread.sleep(1_000)
                val visits = station.visits.get()
                Thread.sleep(8_000)
                assertEquals(visits, station.visits.get())
            } finally {
                RadioService.SESSION_DEACTIVATE_DELAY = delay
            }
        }
    }

    /** In deep sleep the timer stands still, and the network can come back before it. */
    @Test
    fun aSleepTimerThatRanOutKeepsTheNetworkFromStartingTheStationAgain() {
        play(near)
        val service = service()
        val visits = server.visits.get()
        main {
            service.call("setSleepTimer", 30, false)
            service.call("failBeforeStart", RadioService.ERROR_TYPE_MAX_RETRIES)
            service.set("sleepTimerEndElapsed", SystemClock.elapsedRealtime() - 1)
            service.set("gaveUpOfflineAtMs", SystemClock.elapsedRealtime() - 1_000)
            service.set("defaultNetwork", null)
            service.call("onNetworkAvailable", context.getSystemService(ConnectivityManager::class.java).activeNetwork!!)
        }
        Thread.sleep(3_000)
        assertEquals(visits, server.visits.get())
        phase(Phase.STOPPED)
    }

    /** Room ends a query like this when the library is closed, and the service has to go on following it. */
    @Test
    fun aLibraryThatIsClosedInTheMiddleEndsOnlyTheReading() {
        play(near)
        val service = service()
        val method = RadioService::class.java.declaredMethods.first { it.name == "fromLibrary" }.apply { isAccessible = true }
        val read: suspend (RadioRepository) -> Any? = { throw CancellationException("closed") }
        assertNull(runBlocking { suspendCoroutineUninterceptedOrReturn<Any?> { method.invoke(service, read, it) } })
    }

    private fun service(): RadioService {
        var service: RadioService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) { service = (binder as RadioService.RadioBinder).getService() }
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        context.bindService(Intent(context, RadioService::class.java), connection, 0)
        wait("The service") { service != null }
        context.unbindService(connection)
        return service!!
    }

    private fun RadioService.call(name: String, vararg values: Any) =
        RadioService::class.java.declaredMethods.first { it.name == name && it.parameterCount == values.size }.apply { isAccessible = true }.invoke(this, *values)

    private fun RadioService.set(name: String, value: Any?) = RadioService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(this, value)

    /** Its address has no ending, so it is looked at first. */
    @Test
    fun aStationThatIsGoneIsNotCalledAPlaylist() = LocalServer.status(404).use { station ->
        play(near.copy(streamUrl = "${station.url}/live"), until = Phase.FAILED)
        assertEquals(PlaybackError.GONE, states.playback.value.error)
    }

    /** The player itself waits for ever for its next byte. */
    @Test
    fun aStationThatHasGoneSilentIsHungUpOnWithTheStop() {
        val ended = AtomicInteger()
        LocalServer.mutedRadio(seconds = 3, onEnd = ended::incrementAndGet).use { station ->
            play(near.copy(streamUrl = "${station.url}/live.mp3"))
            phase(Phase.BUFFERING)
            assertEquals(0, ended.get())
            tell(RadioService.ACTION_STOP)
            wait("The end of the connection") { ended.get() == 1 }
        }
    }
}
