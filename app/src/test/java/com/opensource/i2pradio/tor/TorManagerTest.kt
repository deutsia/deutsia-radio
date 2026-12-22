package com.opensource.i2pradio.tor

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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

    private val oldMain = TorManager.runOnMain
    private val oldBackground = TorManager.runInBackground
    private val oldProbe = TorManager.isPortOpen

    @Before
    fun setUp() {
        every { context.applicationContext } returns context
        every { context.packageManager.getPackageInfo(any<String>(), any<Int>()) } throws
            PackageManager.NameNotFoundException()
        TorManager.runInBackground = { background.addLast(it) }
        TorManager.runOnMain = { main.addLast(it) }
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

    private fun installInviZible() {
        every { context.packageManager.getPackageInfo(any<String>(), any<Int>()) } returns mockk()
        every { context.packageManager.getLaunchIntentForPackage(any()) } returns mockk(relaxed = true)
    }
}
