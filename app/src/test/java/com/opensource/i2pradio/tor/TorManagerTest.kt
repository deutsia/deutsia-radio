package com.opensource.i2pradio.tor

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TorManagerTest {

    private val context = mockk<Context>(relaxed = true)
    private val openPorts = mutableSetOf<Int>()
    private val background = ArrayDeque<() -> Unit>()
    private val main = ArrayDeque<() -> Unit>()

    private val later = mutableListOf<Pair<Long, () -> Unit>>()

    private val oldMain = TorManager.runOnMain
    private val oldLater = TorManager.runLater
    private val oldBackground = TorManager.runInBackground
    private val oldProbe = TorManager.isPortOpen

    @Before
    fun setUp() {
        every { context.applicationContext } returns context
        every { context.packageManager.getPackageInfo(any<String>(), any<Int>()) } throws
            PackageManager.NameNotFoundException()
        TorManager.runInBackground = { background.addLast(it) }
        TorManager.runOnMain = { main.addLast(it) }
        TorManager.runLater = { millis, what -> later += millis to what }
        TorManager.isPortOpen = { port, _ -> port in openPorts }
        TorManager.initialize(context)
        runAll()
        TorManager.stop()
    }

    @After
    fun tearDown() {
        TorManager.cleanup(context)
        TorManager.stop()
        TorManager.runOnMain = oldMain
        TorManager.runLater = oldLater
        TorManager.runInBackground = oldBackground
        TorManager.isPortOpen = oldProbe
    }

    private fun runAll() {
        while (true) (background.removeFirstOrNull() ?: main.removeFirstOrNull() ?: return)()
    }

    private fun status(value: String, port: Int = 9050, host: String? = null) {
        val intent = mockk<Intent>()
        every { intent.getStringExtra(any()) } answers {
            if (firstArg<String>().endsWith("STATUS")) value else host
        }
        every { intent.getIntExtra(any(), any()) } answers {
            if (firstArg<String>().endsWith("SOCKS_PROXY_PORT")) port else secondArg()
        }
        TorManager.onStatusBroadcast(intent)
    }

    @Test
    fun `status on is only believed after the port answered`() {
        openPorts += 9050
        status("ON")
        assertFalse(TorManager.isConnected())
        runAll()
        assertTrue(TorManager.isConnected())
        assertEquals(9050, TorManager.getProxyPort())
    }

    @Test
    fun `a spoofed host is ignored`() {
        openPorts += 9150
        status("ON", port = 9150, host = "203.0.113.7")
        runAll()
        assertEquals("127.0.0.1", TorManager.getProxyHost())
        assertEquals(9150, TorManager.getProxyPort())
    }

    @Test
    fun `a closed or invalid port never gives connected`() {
        for (port in listOf(9051, 0, -1, 65536)) {
            status("ON", port = port)
            runAll()
            assertFalse("port $port", TorManager.isConnected())
        }
    }

    @Test
    fun `a reported port does not replace a tor that is running`() {
        openPorts += listOf(9050, 6666)
        status("ON", port = 6666)
        runAll()
        assertEquals(9050, TorManager.getProxyPort())

        status("OFF")
        status("ON", port = 6666)
        runAll()
        assertEquals(9050, TorManager.getProxyPort())
    }

    @Test
    fun `off or starting does not make a tor on another port replaceable`() {
        for (spoofed in listOf("OFF", "STARTING")) {
            TorManager.stop()
            openPorts.clear()
            openPorts += 9150
            status("ON", port = 9150)
            runAll()
            assertEquals(9150, TorManager.getProxyPort())

            // 9050 too: any app can open it when Tor listens elsewhere
            openPorts += listOf(9050, 6666)
            status(spoofed)
            assertFalse(TorManager.isConnected())
            status("ON", port = 6666)
            runAll()
            assertEquals(spoofed, 9150, TorManager.getProxyPort())

            status(spoofed)
            TorManager.requestTorStatus(context)
            runAll()
            assertEquals(spoofed, 9150, TorManager.getProxyPort())
        }
    }

    @Test
    fun `a report that is checked at the same time does not replace tor`() {
        openPorts += listOf(9150, 6666)
        status("ON", port = 9150)
        status("ON", port = 6666)
        runAll()
        assertEquals(9150, TorManager.getProxyPort())
    }

    @Test
    fun `tor may move to another port once the old one is closed`() {
        openPorts += 9150
        status("ON", port = 9150)
        runAll()
        openPorts.clear()
        openPorts += 9160
        status("OFF")
        status("ON", port = 9160)
        runAll()
        assertEquals(9160, TorManager.getProxyPort())
    }

    @Test
    fun `off during a probe wins`() {
        openPorts += 9050
        status("ON")
        status("OFF")
        runAll()
        assertFalse(TorManager.isConnected())

        status("ON")
        background.removeFirst()() // The port answered, the result is on its way
        status("OFF")
        runAll()
        assertFalse(TorManager.isConnected())
    }

    @Test
    fun `stop and cleanup drop a running probe`() {
        openPorts += 9050
        status("ON")
        TorManager.stop()
        runAll()
        assertFalse(TorManager.isConnected())

        status("ON")
        TorManager.cleanup(context)
        runAll()
        assertFalse(TorManager.isConnected())
    }

    @Test
    fun `start uses a running proxy without asking InviZible`() {
        installInviZible()
        openPorts += 9050
        var result: Boolean? = null
        TorManager.start(context, openInviZible = true) { result = it }
        runAll()
        assertEquals(true, result)
        assertTrue(TorManager.isConnected())
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `connecting again listens for the status again`() {
        openPorts += 9050
        TorManager.cleanup(context)
        TorManager.stop()
        clearMocks(context, answers = false)
        TorManager.start(context)
        runAll()
        assertTrue(TorManager.isConnected())
        // The three-argument form is for Android 13+, unit tests run as SDK 0
        verify(exactly = 1) { context.registerReceiver(any(), any()) }
    }

    @Test
    fun `start opens InviZible only when asked to`() {
        installInviZible()
        TorManager.start(context)
        runAll()
        assertEquals(TorManager.TorState.STARTING, TorManager.state)
        verify(exactly = 0) { context.startActivity(any()) }

        TorManager.stop()
        TorManager.start(context, openInviZible = true)
        runAll()
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `start without a proxy or InviZible says so`() {
        var result: Boolean? = null
        TorManager.start(context) { result = it }
        runAll()
        assertEquals(false, result)
        assertEquals(TorManager.TorState.INVIZIBLE_NOT_INSTALLED, TorManager.state)
    }

    @Test
    fun `it is known whether tor was lost or never started`() {
        openPorts += 9050
        status("ON")
        runAll()
        assertFalse(TorManager.wasLost)
        assertTrue(TorManager.lastConnectedAt > 0)
        openPorts.clear()
        status("STARTING")
        assertTrue(TorManager.startingSince >= TorManager.lastConnectedAt)
        // Nothing answers after a start: that is not a loss.
        status("ON")
        runAll()
        assertEquals(TorManager.TorState.ERROR, TorManager.state)
        assertFalse(TorManager.wasLost)
    }

    /** The user opens InviZible, touches "Start" there and comes back. A station waits for that long. */
    @Test
    fun `tor has a minute to start`() {
        installInviZible()
        val results = mutableListOf<Boolean>()
        TorManager.start(context, openInviZible = true) { results += it }
        runAll()
        val (limit, end) = later.single()
        assertEquals(60_000, limit)
        // A status without a port that answers changes nothing yet.
        status("STARTING")
        status("ON")
        runAll()
        assertEquals(TorManager.TorState.STARTING, TorManager.state)
        openPorts += 9050
        status("ON")
        runAll()
        assertEquals(TorManager.TorState.CONNECTED, TorManager.state)
        assertEquals(listOf(true), results)
        openPorts.clear()
        end()
        runAll()
        assertEquals("the limit is over with the start", TorManager.TorState.CONNECTED, TorManager.state)
    }

    @Test
    fun `tor that does not start in a minute is an error`() {
        installInviZible()
        val results = mutableListOf<Boolean>()
        TorManager.start(context) { results += it }
        runAll()
        later.single().second()
        runAll()
        assertEquals(TorManager.TorState.ERROR, TorManager.state)
        assertFalse(TorManager.wasLost)
        assertEquals(listOf(false), results)
    }

    @Test
    fun `whoever cancels a start hears nothing of it later`() {
        installInviZible()
        val results = mutableListOf<Boolean>()
        TorManager.start(context) { results += it }
        runAll()
        TorManager.stop()
        TorManager.start(context)
        runAll()
        later.first().second()
        runAll()
        assertEquals("the second one still has time", TorManager.TorState.STARTING, TorManager.state)
        assertEquals(emptyList<Boolean>(), results)
    }

    private fun installInviZible() {
        every { context.packageManager.getPackageInfo(any<String>(), any<Int>()) } returns mockk()
        every { context.packageManager.getLaunchIntentForPackage(any()) } returns mockk(relaxed = true)
    }
}
