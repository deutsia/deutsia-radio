package com.opensource.i2pradio.ui.connection

import android.content.Intent
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserClient
import com.opensource.i2pradio.data.radiobrowser.WebSearch
import com.opensource.i2pradio.data.radioregistry.RadioRegistryClient
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Plays every kind of station under each rule, once with all networks there and once with none, and
 * looks which proxy was asked for what. All proxies are on this device, so with a packet capture of
 * the other interfaces beside it (the log names each part) nothing of the app may be seen there,
 * except under the rule NONE, where the names and addresses of the web stations must be seen.
 */
@RunWith(AndroidJUnit4::class)
class RuleTrafficTest : RealAppTest() {
    private enum class To { TOR, I2P, MINE, THEIRS, DIRECT, NOWHERE }
    private class Visit(val station: RadioStation, val stream: To, val logo: To)

    private val port get() = server.url.substringAfterLast(':').toInt()

    // Only documentation has these addresses and this top level domain.
    private fun walk(rule: AppRule, part: String, theirs: Int): List<Visit> {
        val tag = "${rule.name.lowercase().replace('_', '-')}-$part"
        val ip = "198.51.100.${10 + rule.ordinal * 2 + if (part == "up") 0 else 1}"
        fun station(kind: String, url: String, type: ProxyType = ProxyType.NONE, port: Int = 0) = RadioStation(
            id = 4800, name = kind, streamUrl = url, coverArtUri = "http://logo-$kind.$tag.walk.test/${System.nanoTime()}.png",
            proxyType = type.name, useProxy = port > 0, proxyHost = if (port > 0) "127.0.0.1" else "", proxyPort = port, customProxyProtocol = "SOCKS5"
        )
        val web = station("web", "http://web.$tag.walk.test/live.wav")
        val address = station("ip", "http://$ip/live.wav")
        val onion = station("onion", "http://$tag.onion/live.wav", ProxyType.TOR, 9050)
        val i2p = station("i2p", "http://$tag.i2p/live.wav", ProxyType.I2P, 4444)
        val own = station("own", "http://own.$tag.walk.test/live.wav", ProxyType.CUSTOM, theirs)
        return when (rule) {
            AppRule.NONE -> listOf(
                Visit(web, To.DIRECT, To.DIRECT), Visit(address, To.DIRECT, To.DIRECT), Visit(onion, To.TOR, To.TOR), Visit(i2p, To.I2P, To.TOR),
                Visit(own, To.THEIRS, To.THEIRS)
            )
            // Tor cannot open the address of an I2P station, and does not even hear of it.
            AppRule.TOR -> listOf(web, address, onion, i2p, own).map { Visit(it, if (it == i2p) To.NOWHERE else To.TOR, To.TOR) }
            AppRule.TOR_AND_I2P -> listOf(web, address, onion, i2p, own).map { Visit(it, if (it == i2p) To.I2P else To.TOR, To.TOR) }
            AppRule.PROXY -> listOf(web, address, onion, i2p, own).map { Visit(it, To.MINE, To.MINE) }
            AppRule.PROXY_TOR_AND_I2P -> listOf(
                Visit(web, To.MINE, To.MINE), Visit(address, To.MINE, To.MINE), Visit(onion, To.TOR, To.TOR), Visit(i2p, To.I2P, To.TOR), Visit(own, To.MINE, To.MINE)
            )
        }
    }

    private fun walk(rule: AppRule) {
        val i2p = LocalServer.radio(4444)
        val mine = FakeSocks(0, port)
        val theirs = FakeSocks(0, port)
        try {
            torRuns()
            val tor = tor!!
            PreferencesHelper.setCustomProxy(context, ProxySettings("127.0.0.1", mine.port, "SOCKS5"))
            main { Connections.choose(context, rule) }
            fun asked(host: String) = buildMap {
                fun count(to: To, all: List<String>) = all.count { it == host }.let { if (it > 0) put(to, it) }
                count(To.TOR, tor.asked)
                count(To.MINE, mine.asked)
                count(To.THEIRS, theirs.asked)
                count(To.I2P, i2p.paths.map { it.substringAfter("://", "").substringBefore('/') })
            }
            fun host(url: String?) = url!!.substringAfter("://").substringBefore('/')
            fun expect(what: String, to: To, host: String) {
                if (to == To.DIRECT || to == To.NOWHERE) {
                    Thread.sleep(2_500)
                    assertEquals("$rule, $what", emptyMap<To, Int>(), asked(host))
                } else {
                    wait("$rule, $what through $to") { asked(host).isNotEmpty() }
                    assertEquals("$rule, $what", setOf(to), asked(host).keys)
                }
            }

            log(rule, "up", "begin")
            for (visit in walk(rule, "up", theirs.port)) {
                start(visit.station)
                expect(visit.station.name, visit.stream, host(visit.station.streamUrl))
                expect("the logo of ${visit.station.name}", visit.logo, host(visit.station.coverArtUri))
                if (visit.stream != To.DIRECT && visit.station.name in listOf("web", "own")) record(visit.station) { asked(host(visit.station.streamUrl)) }
            }
            // Searches connect directly without a rule, to real servers.
            if (rule != AppRule.NONE) {
                val to = if (rule.needsTor) tor else mine
                val before = to.asked.size
                search()
                assertTrue("$rule, searches", to.asked.size > before)
            }
            log(rule, "up", "end")

            tell(RadioService.ACTION_STOP)
            i2p.close()
            mine.close()
            torDies()
            val seen = listOf(tor.asked, mine.asked).map { it.size } + i2p.paths.size
            log(rule, "down", "begin")
            for (visit in walk(rule, "down", theirs.port)) {
                start(visit.station)
                Thread.sleep(2_500)
                val stream = asked(host(visit.station.streamUrl)).keys
                assertEquals("$rule without its networks, ${visit.station.name}", if (visit.stream == To.THEIRS) setOf(To.THEIRS) else emptySet(), stream)
                assertEquals("$rule without its networks, a logo", if (visit.logo == To.THEIRS) setOf(To.THEIRS) else emptySet(), asked(host(visit.station.coverArtUri)).keys)
            }
            if (rule != AppRule.NONE) search()
            assertEquals(seen, listOf(tor.asked, mine.asked).map { it.size } + i2p.paths.size)
            log(rule, "down", "end")
        } finally {
            i2p.close()
            mine.close()
            theirs.close()
        }
    }

    private fun log(rule: AppRule, part: String, end: String) = Log.i("RuleTraffic", "$rule $part $end")

    private fun start(station: RadioStation) {
        PreferencesHelper.saveCurrentStation(context, station)
        main { ContextCompat.startForegroundService(context, PlayIntentFactory.play(context, station)) }
        wait("The try") { states.playback.value.station?.streamUrl == station.streamUrl }
    }

    /** A recording has its own connection. */
    private fun record(station: RadioStation, asked: () -> Map<To, Int>) {
        phase(Phase.PLAYING)
        val before = asked()
        main {
            context.startService(
                Intent(context, RadioService::class.java).setAction(RadioService.ACTION_START_RECORDING).putExtra(PlayIntentFactory.STATION_NAME, station.name)
            )
        }
        wait("Recording") { states.playback.value.recording?.phase == RecordingPhase.RECORDING }
        assertEquals(before.keys, asked().keys)
        assertTrue("The recording connects itself", asked().values.sum() > before.values.sum())
        tell(RadioService.ACTION_STOP)
        wait("Saved") { states.playback.value.lastRecording?.files?.isNotEmpty() == true }
        states.playback.value.lastRecording!!.files.forEach {
            context.contentResolver.delete(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "_display_name = ?", arrayOf(it.path.substringAfterLast('/')))
        }
    }

    /** What is found does not matter: the proxies lead everything to a radio station. */
    private fun search() = runBlocking {
        withTimeoutOrNull(4_000) { RadioBrowserClient(context).search(WebSearch(name = "walk")) }
        withTimeoutOrNull(4_000) { RadioRegistryClient(context).getGenres() }
        Unit
    }

    @Test
    fun eachStationItsOwnWay() = walk(AppRule.NONE)

    @Test
    fun everythingThroughTor() = walk(AppRule.TOR)

    @Test
    fun torButI2pStationsThroughI2p() = walk(AppRule.TOR_AND_I2P)

    @Test
    fun everythingThroughMyProxy() = walk(AppRule.PROXY)

    @Test
    fun myProxyButTorAndI2pStationsTheirOwnNetwork() = walk(AppRule.PROXY_TOR_AND_I2P)

    /** What the note beside SOCKS4 says. In the capture no name is looked up. */
    @Test
    fun aProxyThatOnlySpeaksSocks4() {
        val asked = CopyOnWriteArrayList<String>()
        val socks4 = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!socks4.isClosed) {
                val client = try { socks4.accept() } catch (_: IOException) { break }
                thread(isDaemon = true) {
                    try {
                        client.use {
                            val input = DataInputStream(it.getInputStream())
                            var version = input.readUnsignedByte()
                            if (version == 5) {
                                repeat(input.readUnsignedByte()) { input.readByte() }
                                asked += "SOCKS5"
                                it.getOutputStream().write(byteArrayOf(0, 91))
                                version = input.readUnsignedByte()
                            }
                            val port = input.readUnsignedByte().let { _ -> input.readUnsignedShort() }
                            asked += "SOCKS$version ${InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress}:$port"
                        }
                    } catch (_: IOException) {
                    }
                }
            }
        }
        socks4.use {
            PreferencesHelper.setCustomProxy(context, ProxySettings("127.0.0.1", socks4.localPort, "SOCKS4"))
            main { Connections.choose(context, AppRule.PROXY) }
            Log.i("RuleTraffic", "SOCKS4 up begin")
            start(far.copy(streamUrl = "http://web.socks4.walk.test/live.wav"))
            Thread.sleep(4_000)
            asked += "ADDRESS"
            start(far.copy(streamUrl = "http://198.51.100.99/live.wav"))
            Thread.sleep(4_000)
            Log.i("RuleTraffic", "SOCKS4 up end, asked $asked")
            // Neither for a name nor for an address, although SOCKS4 could take that.
            assertEquals("$asked", setOf("SOCKS5", "ADDRESS"), asked.toSet())
            assertTrue("$asked", asked.last() == "SOCKS5")
        }
    }
}
