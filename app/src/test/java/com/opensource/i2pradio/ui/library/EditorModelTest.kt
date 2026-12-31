package com.opensource.i2pradio.ui.library

import android.app.Application
import android.content.ContentResolver
import android.content.res.Resources
import android.net.Uri
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.LostChange
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.recording.ScheduleCopyMark
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryLock
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.File
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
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
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val model by lazy { EditorModel(app) }

    private val mark by lazy { File(folder.root, "change_waits") }

    @Before
    fun setUp() {
        // A new process
        LostChange::class.java.getDeclaredField("isLost").apply { isAccessible = true }.set(LostChange, null)
        Dispatchers.setMain(Dispatchers.Unconfined)
        every { app.filesDir } returns folder.root
        every { app.applicationContext } returns app
        every { app.noBackupFilesDir } returns folder.root
        every { app.contentResolver } returns content
        mockkObject(PreferencesHelper, RadioDatabase.Companion, RadioStationPasswordHelper, LibraryLock)
        every { LibraryLock.isEncrypted(any()) } returns false
        every { PreferencesHelper.isEmbeddedTorEnabled(any()) } returns false
        every { RadioDatabase.isLocked(any()) } returns false
        every { RadioDatabase.changes } returns changes
        every { RadioDatabase.getDatabase(any()) } returns mockk(relaxed = true)
        every { RadioDatabase.isOpen(any()) } returns true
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

    /** A picture is being read. One that is given up before that is never opened. */
    private val opened = CountDownLatch(1)

    /** A picture whose source waits for [ready]. */
    private fun slowPicture(ready: CountDownLatch, read: CountDownLatch = CountDownLatch(1)): Uri = mockk<Uri>().also { uri ->
        every { content.openInputStream(uri) } answers {
            opened.countDown()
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
        // Not without a word
        assertEquals(mapOf(FormField.PASSWORD to R.string.auth_enter_password), back.errors)
        assertEquals("", back.form!!.password)
        assertEquals(station, now)
        // The user wants it without one
        back.save(resources, {}, { saved += it })
        assertNull(back.form)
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
        wait("The reading") { opened.count == 0L }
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
        wait("The reading") { opened.count == 0L }
        model.change(model.form!!.copy(cover = ""))
        ready.countDown()
        read.await()
        Thread.sleep(300)
        assertEquals("", model.form!!.cover)
    }

    @Test
    fun `a picture waits until the library is open again`() {
        val ready = CountDownLatch(1)
        model.open(resources, station)
        model.useImage(slowPicture(ready))
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 1 }
        every { RadioDatabase.isLocked(any()) } returns true
        ready.countDown()
        wait("The waiting") { changes.subscriptionCount.value == 1 }
        Thread.sleep(300)
        assertEquals(station.coverArtUri, now.coverArtUri)
        every { RadioDatabase.isLocked(any()) } returns false
        changes.tryEmit(Unit)
        wait("The picture") { saved.size == 2 }
        assertEquals("file:copy", now.coverArtUri)
    }

    @Test
    fun `a picture that is lost with the app is told, also if it was still copied`() {
        every { LibraryLock.isEncrypted(any()) } returns true
        val ready = CountDownLatch(1)
        model.open(resources, station)
        model.useImage(slowPicture(ready))
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 1 }
        wait("The mark") { mark.exists() }
        every { RadioDatabase.isLocked(any()) } returns true
        ready.countDown()
        wait("The waiting") { changes.subscriptionCount.value == 1 }
        assertTrue(mark.exists())
        assertFalse(LostChange.isLost(app))
        every { RadioDatabase.isLocked(any()) } returns false
        changes.tryEmit(Unit)
        wait("The picture") { saved.size == 2 }
        wait("The end of it") { !mark.exists() }
    }

    @Test
    fun `without encryption nothing is noted about a picture`() {
        val ready = CountDownLatch(1)
        model.open(resources, station)
        model.useImage(slowPicture(ready))
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 1 }
        Thread.sleep(300)
        assertFalse(mark.exists())
        ready.countDown()
        wait("The picture") { saved.size == 2 }
    }

    @Test
    fun `a picture is written again if the library was closed meanwhile`() {
        val ready = CountDownLatch(1)
        model.open(resources, station)
        model.useImage(slowPicture(ready))
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 1 }
        val before = now
        // What was written to the closed one is lost.
        every { RadioDatabase.isOpen(any()) } answers { now = before; false } andThen true
        ready.countDown()
        wait("The picture") { saved.size == 2 }
        assertEquals("file:copy", now.coverArtUri)
    }

    @Test
    fun `a page that was opened before the picture came does not take it away`() {
        val ready = CountDownLatch(1)
        model.open(resources, station)
        model.useImage(slowPicture(ready))
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 1 }
        model.open(resources, now)
        ready.countDown()
        wait("The picture") { saved.size == 2 }
        model.change(model.form!!.copy(name = "New"))
        model.save(resources, {}, { saved += it })
        wait("The name") { saved.size == 3 }
        assertEquals("New" to "file:copy", now.name to now.coverArtUri)
    }

    @Test
    fun `nor does one that Android ended and restored`() {
        model.open(resources, station)
        now = station.copy(coverArtUri = "file:copy")
        val back = endedAndBack()
        back.change(back.form!!.copy(name = "New"))
        val saved = CopyOnWriteArrayList<RadioStation>()
        back.save(resources, {}, { saved += it })
        wait("The name") { saved.size == 1 }
        assertEquals("New" to "file:copy", now.name to now.coverArtUri)
    }

    @Test
    fun `a cover that was changed before the app was ended is saved`() {
        model.open(resources, station)
        model.change(model.form!!.copy(cover = "https://one.example/new.png"))
        val back = endedAndBack()
        val saved = CopyOnWriteArrayList<RadioStation>()
        back.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 1 }
        assertEquals("https://one.example/new.png", now.coverArtUri)
    }

    @Test
    fun `the picture that was chosen last wins`() {
        val files = mutableListOf("file:second", "file:first")
        every { Uri.fromFile(any()) } answers { val name = files.removeAt(0); mockk { every { this@mockk.toString() } returns name } }
        val first = CountDownLatch(1)
        val firstRead = CountDownLatch(1)
        val second = CountDownLatch(1)
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.open(resources, station)
        model.useImage(slowPicture(first, firstRead))
        model.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 1 }
        Thread.sleep(100)
        model.open(resources, now)
        model.useImage(slowPicture(second))
        model.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 2 }
        second.countDown()
        wait("The picture") { saved.size == 3 }
        first.countDown()
        firstRead.await()
        Thread.sleep(300)
        assertEquals("file:second", now.coverArtUri)
        assertEquals(3, saved.size)
    }

    @Test
    fun `a station is written again if the app was left meanwhile`() {
        model.open(resources, station)
        model.change(model.form!!.copy(name = "New", host = "10.0.0.2"))
        // What was written to the closed one is lost, without any error
        every { RadioDatabase.isOpen(any()) } answers {
            now = station
            every { RadioDatabase.isLocked(any()) } returns true
            false
        } andThen true
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.save(resources, {}, { saved += it })
        wait("The waiting") { changes.subscriptionCount.value == 1 }
        Thread.sleep(300)
        assertTrue(saved.isEmpty())
        // Until then nothing may connect as before
        assertTrue(ScheduleCopyMark.ofAlarms(app).isSet)
        // If the app is ended now, the next one says so
        assertFalse(LostChange.isLost(app))
        assertEquals(0L, mark.length())
        assertTrue(mark.exists())
        every { RadioDatabase.isLocked(any()) } returns false
        changes.tryEmit(Unit)
        wait("The station") { saved.size == 1 }
        assertEquals("New" to "10.0.0.2", now.name to now.proxyHost)
        assertFalse(mark.exists())
    }

    @Test
    fun `a change that was lost with the app is told once, also if another one waits meanwhile`() = runBlocking {
        mark.createNewFile()
        LostChange.whileWaiting(app) { }
        assertTrue(LostChange.isLost(app))
        LostChange.whileWaiting(app) {
            LostChange.told(app)
            assertFalse(LostChange.isLost(app))
            assertTrue("that of now", mark.exists())
        }
        assertFalse(mark.exists())
    }

    @Test
    fun `another name does not hold up what connects to the stations meanwhile`() {
        val marks = listOf("instance", "ofAlarms").map { ScheduleCopyMark::class.java.getDeclaredField(it).apply { isAccessible = true } }
        fun areSet(change: (StationForm) -> StationForm): Boolean {
            marks.forEach { it.set(null, null) }
            val both = listOf(ScheduleCopyMark.get(app), ScheduleCopyMark.ofAlarms(app)).onEach { it.clear(it.beforeReading()) }
            assertTrue(both.none { it.isSet })
            model.open(resources, now)
            model.change(change(model.form!!))
            every { RadioDatabase.isLocked(any()) } returns true
            val saved = CopyOnWriteArrayList<RadioStation>()
            model.save(resources, {}, { saved += it })
            wait("The waiting") { changes.subscriptionCount.value == 1 }
            val areSet = both.map { it.isSet }.distinct().single()
            every { RadioDatabase.isLocked(any()) } returns false
            changes.tryEmit(Unit)
            wait("The station") { saved.size == 1 }
            wait("The end") { changes.subscriptionCount.value == 0 }
            return areSet
        }
        assertFalse(areSet { it.copy(name = "New", genre = "Jazz", cover = "https://one.example/new.png") })
        assertEquals("New", now.name)
        assertTrue(areSet { it.copy(address = "https://one.example/other") })
        assertTrue(areSet { it.copy(chosen = ProxyType.TOR) })
        assertTrue(areSet { it.copy(password = "typed") })
        assertTrue(areSet { it.copy(user = "me") })
    }

    @Test
    fun `nor is it lost if Room ends the write`() {
        model.open(resources, station)
        model.change(model.form!!.copy(name = "New"))
        coEvery { anyConstructed<RadioRepository>().updateStation(any()) } throws CancellationException("closed") andThenAnswer { now = firstArg() }
        every { RadioDatabase.isOpen(any()) } returns false andThen true
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 1 }
        assertEquals("New", now.name)
    }

    @Test
    fun `a new station comes only once although nobody knew that it was written`() {
        val library = CopyOnWriteArrayList<RadioStation>()
        coEvery { anyConstructed<RadioRepository>().getAllStationsSync() } answers { library.toList() }
        coEvery { anyConstructed<RadioRepository>().insertStation(any()) } answers {
            library += firstArg<RadioStation>().copy(id = library.size + 1L, displayOrder = 5)
            library.size.toLong()
        }
        every { RadioDatabase.isOpen(any()) } returns false andThen true
        model.open(resources, null)
        model.change(model.form!!.copy(name = "Three", address = "https://three.example/live"))
        val saved = CopyOnWriteArrayList<RadioStation>()
        model.save(resources, {}, { saved += it })
        wait("The station") { saved.size == 1 }
        assertEquals(listOf("Three"), library.map { it.name })
        assertEquals(library, saved)
    }

    @Test
    fun `the password of a page that nobody has touched goes with the lock`() {
        model.open(resources, station)
        model.libraryLocked()
        assertNull(model.form!!.password)
        model.libraryOpened()
        wait("The password") { model.form!!.password == "stored" }
        // Nothing was changed
        assertTrue(model.askToClose())
    }

    @Test
    fun `a typed password stays`() {
        model.open(resources, station)
        model.change(model.form!!.copy(password = "typed"))
        model.libraryLocked()
        assertEquals("typed", model.form!!.password)
    }
}
