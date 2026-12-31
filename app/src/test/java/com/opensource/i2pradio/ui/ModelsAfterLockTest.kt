package com.opensource.i2pradio.ui

import android.app.Application
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.data.Played
import com.opensource.i2pradio.data.PlayedRecently
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.ui.browse.BrowsePage
import com.opensource.i2pradio.ui.browse.BrowseViewModel
import com.opensource.i2pradio.ui.connection.ConnectionModel
import com.opensource.i2pradio.ui.library.LibraryModel
import com.opensource.i2pradio.utils.HiddenSettings
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.Stored
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The app was left right after the user had changed something, which locks an encrypted library. */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelsAfterLockTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val app = mockk<Application>(relaxed = true)
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    @Volatile private var stored = LibraryView(genres = setOf("Rock"))

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        every { app.applicationContext } returns app
        every { app.filesDir } returns folder.root
        every { app.cacheDir } returns folder.root
        every { app.noBackupFilesDir } returns folder.root
        every { app.getSystemService(any<Class<*>>()) } returns null
        mockkObject(PreferencesHelper, RadioDatabase.Companion, LibraryLock, HiddenSettings)
        every { HiddenSettings.read(any(), any()) } returns Stored(emptyMap())
        every { LibraryLock.isEncrypted(any()) } returns true
        every { PreferencesHelper.getLibraryView(any()) } answers { stored }
        every { PreferencesHelper.setLibraryView(any(), any()) } answers { stored = secondArg() }
        every { PreferencesHelper.getPinnedPlaces(any()) } returns emptySet()
        every { PreferencesHelper.changes(any()) } returns emptyFlow()
        every { PreferencesHelper.keepsHistory(any()) } returns true
        every { RadioDatabase.isLocked(any()) } returns false
        every { RadioDatabase.changes } returns changes
        every { RadioDatabase.getDatabase(any()) } returns mockk(relaxed = true)
        every { RadioDatabase.openOrNull() } returns null
        every { RadioDatabase.isOpen(any()) } returns true
        mockkConstructor(RadioRepository::class, PlayedRecently::class)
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

    private fun lock() {
        every { RadioDatabase.isLocked(any()) } returns true
        every { RadioDatabase.isOpen(any()) } returns false
    }

    private fun logIn() {
        every { RadioDatabase.isLocked(any()) } returns false
        every { RadioDatabase.isOpen(any()) } returns true
        changes.tryEmit(Unit)
    }

    @Test
    fun `a genre gets its new name after the login, and the list its filter only then`() {
        var tries = 0
        coEvery { anyConstructed<RadioRepository>().renameGenres(any(), any()) } answers {
            if (tries++ == 0) {
                lock()
                throw CancellationException("closed")
            }
        }
        val model = LibraryModel(app)
        model.renameGenres(setOf("Rock"), "Metal")
        wait("The waiting") { changes.subscriptionCount.value == 1 }
        assertEquals(setOf("Rock"), stored.genres)
        logIn()
        wait("The filter") { stored.genres == setOf("Metal") }
        assertEquals(2, tries)
        assertEquals(setOf("Metal"), model.view.value.genres)
    }

    @Test
    fun `what was played is deleted after the login`() {
        val rows = mutableListOf(Played(RadioStation(name = "One", streamUrl = "http://one.example"), 1))
        coEvery { anyConstructed<PlayedRecently>().all() } answers { rows.toList() }
        var tries = 0
        coEvery { anyConstructed<PlayedRecently>().clear() } answers {
            if (tries++ == 0) {
                lock()
                throw CancellationException("closed")
            }
            rows.clear()
        }
        val model = BrowseViewModel(app)
        model.open(BrowsePage.PLAYED)
        assertEquals(1, model.played!!.size)
        model.clearPlayed()
        wait("The waiting") { changes.subscriptionCount.value == 1 }
        logIn()
        wait("The end") { rows.isEmpty() }
        assertEquals(2, tries)
    }

    @Test
    fun `it is shown again if it could not be deleted`() {
        coEvery { anyConstructed<PlayedRecently>().all() } returns listOf(Played(RadioStation(name = "One", streamUrl = "http://one.example"), 1))
        coEvery { anyConstructed<PlayedRecently>().clear() } throws IllegalArgumentException("full")
        val model = BrowseViewModel(app)
        model.open(BrowsePage.PLAYED)
        model.clearPlayed()
        wait("The list") { model.played?.size == 1 }
        coVerify { anyConstructed<PlayedRecently>().clear() }
    }

    @Test
    fun `the login of the proxy and what was looked for go with the lock`() {
        every { PreferencesHelper.getCustomProxy(any()) } returns ProxySettings(host = "10.0.0.1", port = 1080, username = "me")
        every { PreferencesHelper.getCustomProxyPasswordOrNull(any()) } returns "secret"
        val connection = ConnectionModel(app)
        connection.openProxy()
        assertEquals("secret", connection.form.password)
        connection.libraryLocked()
        assertEquals("" to "", connection.form.host to connection.form.password.orEmpty())
        connection.libraryOpened()
        assertEquals("secret", connection.form.password)
        connection.change(connection.form.copy(host = "typed"))
        connection.libraryLocked()
        assertEquals("typed", connection.form.host)

        val browse = BrowseViewModel(app)
        browse.find("words")
        browse.libraryLocked()
        assertEquals("", browse.choice.query)

        coEvery { anyConstructed<RadioRepository>().getAllStations() } returns flowOf(listOf(RadioStation(id = 1, name = "One", streamUrl = "http://one.example", genre = "Rock")))
        coEvery { anyConstructed<RadioRepository>().initializePresetStations(any()) } returns Unit
        val library = LibraryModel(app)
        library.opened()
        wait("The list") { library.page?.shown?.size == 1 }
        library.libraryLocked()
        assertNull(library.page)
        assertEquals(LibraryView(), library.view.value)
        library.opened()
        wait("The list") { library.page?.shown?.size == 1 }
        assertEquals(setOf("Rock"), library.view.value.genres)
    }
}
