package com.opensource.i2pradio.ui.library

import android.app.Application
import android.content.ContentResolver
import android.content.res.Resources
import android.net.Uri
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class EditorModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val content = mockk<ContentResolver>(relaxed = true)
    private val app = mockk<Application>(relaxed = true)
    private val resources = mockk<Resources>(relaxed = true)
    private val station = RadioStation(
        id = 9, name = "One", streamUrl = "https://one.example/live", genre = "Other", useProxy = true, proxyType = "CUSTOM", proxyHost = "10.0.0.1", proxyPort = 1080,
        proxyPassword = "stored", coverArtUri = "https://one.example/old.png"
    )
    private val other = station.copy(id = 10, name = "Two", coverArtUri = null)

    /** What the library has. */
    @Volatile
    private var now = station
    private val model by lazy { EditorModel(app) }

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        every { app.filesDir } returns folder.root
        every { app.contentResolver } returns content
        mockkObject(PreferencesHelper, RadioDatabase.Companion, RadioStationPasswordHelper)
        every { PreferencesHelper.isEmbeddedTorEnabled(any()) } returns false
        every { RadioDatabase.isLocked(any()) } returns false
        every { RadioDatabase.getDatabase(any()) } returns mockk(relaxed = true)
        every { RadioStationPasswordHelper.getPasswordOrNull(any(), any()) } answers { secondArg<RadioStation>().proxyPassword }
        every { RadioStationPasswordHelper.withNewPassword(any(), any(), any()) } answers { secondArg<RadioStation>().copy(proxyPassword = thirdArg()) }
        mockkConstructor(RadioRepository::class)
        coEvery { anyConstructed<RadioRepository>().getStationById(any()) } answers { now }
        coEvery { anyConstructed<RadioRepository>().updateStation(any()) } answers { now = firstArg() }
        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } answers { mockk { every { this@mockk.toString() } returns "file:copy" } }
    }

    @After
    fun tearDown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun wait(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            assertTrue("$what never came", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    /** A picture whose source waits for [ready]. */
    private fun slowPicture(ready: CountDownLatch, read: CountDownLatch = CountDownLatch(1)): Uri = mockk<Uri>().also { uri ->
        every { content.openInputStream(uri) } answers {
            object : InputStream() {
                override fun read(): Int {
                    ready.await()
                    return -1
                }

                override fun close() = read.countDown()
            }
        }
    }

    /** As after the app was ended behind the picker. */
    private fun endedAndBack(): EditorModel {
        val saved = model.form!!.saved()
        return EditorModel(app).apply { restore(saved, false, model.isPasswordTyped) }
    }

    @Test
    fun `a typed password is asked for again and never replaced by the old one`() {
        model.open(resources, station)
        model.change(model.form!!.copy(host = "10.0.0.2", password = "typed"))
        val back = endedAndBack()
        assertTrue(back.isPasswordLost)
        assertEquals("", back.form!!.password)
        // Ended once more before it was typed
        assertTrue(back.isPasswordTyped)
        val saved = CopyOnWriteArrayList<RadioStation>()
        back.save(resources, {}, { saved += it })
        wait("The station") { saved.isNotEmpty() }
        assertEquals("10.0.0.2" to "", now.proxyHost to now.proxyPassword)
    }

    @Test
    fun `typing it again ends the question`() {
        model.open(resources, null)
        model.change(model.form!!.copy(chosen = ProxyType.CUSTOM, password = "typed"))
        val back = endedAndBack()
        assertTrue(back.isPasswordLost)
        back.change(back.form!!.copy(password = "t"))
        assertFalse(back.isPasswordLost)
    }

    @Test
    fun `a password that nobody has touched comes from the library`() {
        model.open(resources, station)
        model.change(model.form!!.copy(name = "New"))
        val back = endedAndBack()
        wait("The password") { back.form!!.password == "stored" }
        assertFalse(back.isPasswordLost)
        assertFalse(back.isPasswordTyped)
    }

    @Test
    fun `a slow picture does not land on the next page`() {
        val ready = CountDownLatch(1)
        val read = CountDownLatch(1)
        model.open(resources, station)
        model.useImage(slowPicture(ready, read))
        model.open(resources, other)
        ready.countDown()
        read.await()
        Thread.sleep(300)
        assertEquals("", model.form!!.cover)
        assertTrue(model.errors.isEmpty())
    }

    @Test
    fun `a slow picture comes to the station that was saved meanwhile`() {
        val ready = CountDownLatch(1)
        model.open(resources, station)
        model.useImage(slowPicture(ready))
        model.change(model.form!!.copy(name = "New"))
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.save(resources, {}, { saved += it })
        assertNull(model.form)
        wait("The station") { saved.size == 1 }
        assertEquals("New" to station.coverArtUri, now.name to now.coverArtUri)
        ready.countDown()
        wait("The picture") { saved.size == 2 }
        assertEquals("New" to "file:copy", now.name to now.coverArtUri)
    }

    @Test
    fun `a cover that was chosen later stays`() {
        val ready = CountDownLatch(1)
        val read = CountDownLatch(1)
        model.open(resources, station)
        model.useImage(slowPicture(ready, read))
        model.change(model.form!!.copy(cover = ""))
        ready.countDown()
        read.await()
        Thread.sleep(300)
        assertEquals("", model.form!!.cover)
    }
}
