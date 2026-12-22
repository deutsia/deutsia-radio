package com.opensource.i2pradio.ui.browse

import android.app.Application
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.viewModelScope
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.DefaultStations
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserRepository
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserResult
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserStation
import com.opensource.i2pradio.data.radioregistry.RadioRegistryRepository
import com.opensource.i2pradio.data.radioregistry.RadioRegistryResult
import com.opensource.i2pradio.data.radioregistry.RadioRegistryStation
import com.opensource.i2pradio.data.radioregistry.RequestBlockedException
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A search tells a directory that is down from one that has no such station, and only
 * the latest request decides what is shown.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseViewModelSearchErrorTest {

    private val none = RadioBrowserResult.Success(emptyList<RadioBrowserStation>())
    private val down = RadioBrowserResult.Error("down")

    /** Answers of the searches by name, tag and country. */
    private var byName: RadioBrowserResult<List<RadioBrowserStation>> = none
    private var byTag: RadioBrowserResult<List<RadioBrowserStation>> = none
    private var byCountry: RadioBrowserResult<List<RadioBrowserStation>> = none
    private lateinit var viewModel: BrowseViewModel

    /** Answers of the registry to the whole list and to a search. Open until completed. */
    private val wholeList = CompletableDeferred<RadioRegistryResult<List<RadioRegistryStation>>>()
    private val found = CompletableDeferred<RadioRegistryResult<List<RadioRegistryStation>>>()
    private val registryDown = RadioRegistryResult.Error("Value <!DOCTYPE cannot be converted")
    private fun stations(count: Int) = RadioRegistryResult.Success(List(count) { mockk<RadioRegistryStation>(relaxed = true) })

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        mockkObject(PreferencesHelper, RadioDatabase.Companion)
        every { RadioDatabase.getDatabase(any()) } returns mockk(relaxed = true)
        every { PreferencesHelper.isRadioBrowserApiDisabled(any()) } returns false
        every { PreferencesHelper.isRadioRegistryApiDisabled(any()) } returns false
        mockkConstructor(RadioBrowserRepository::class, RadioRegistryRepository::class)
        every { anyConstructed<RadioBrowserRepository>().isTorRequiredButNotConnected() } returns false
        every { anyConstructed<RadioRegistryRepository>().isTorRequiredButNotConnected() } returns false
        coEvery { anyConstructed<RadioBrowserRepository>().searchStations(any(), any(), any(), any(), any(), any(), any()) } answers {
            when {
                arg<String?>(0) != null -> byName
                arg<String?>(1) != null -> byTag
                arg<String?>(2) != null -> byCountry
                else -> none
            }
        }
        coEvery { anyConstructed<RadioBrowserRepository>().getStationInfoByUuids(any()) } returns emptyMap()
        coEvery { anyConstructed<RadioBrowserRepository>().getByCountryCode(any(), any(), any()) } returns none
        coEvery { anyConstructed<RadioBrowserRepository>().getByLanguage(any(), any(), any()) } returns none
        coEvery { anyConstructed<RadioBrowserRepository>().getTopVoted(any(), any()) } returns none
        coEvery { anyConstructed<RadioBrowserRepository>().getTopClicked(any(), any()) } returns none
        coEvery { anyConstructed<RadioBrowserRepository>().getRecentlyChanged(any(), any()) } returns none
        coEvery { anyConstructed<RadioBrowserRepository>().getCountries() } returns down
        coEvery { anyConstructed<RadioBrowserRepository>().getTags(any()) } returns down
        coEvery { anyConstructed<RadioBrowserRepository>().getLanguages(any()) } returns down
        val registry = RadioRegistryResult.Error("not under test")
        coEvery { anyConstructed<RadioRegistryRepository>().getGenres() } returns registry
        coEvery { anyConstructed<RadioRegistryRepository>().getTorStations(any(), any()) } returns registry
        coEvery { anyConstructed<RadioRegistryRepository>().getI2pStations(any(), any()) } returns registry
        coEvery { anyConstructed<RadioRegistryRepository>().getAllPrivacyStations(any(), any()) } coAnswers { wholeList.await() }
        coEvery { anyConstructed<RadioRegistryRepository>().searchStations(any(), any(), any(), any()) } coAnswers { found.await() }
        val app = mockk<Application>(relaxed = true)
        every { app.getString(R.string.error_radio_registry_unavailable) } returns "translated outage"
        every { app.getString(R.string.error_directory_blocked) } returns "translated refusal"
        viewModel = BrowseViewModel(app)
    }

    @After
    fun tearDown() {
        unmockkObject(PreferencesHelper, RadioDatabase.Companion)
        unmockkConstructor(RadioBrowserRepository::class, RadioRegistryRepository::class)
        ArchTaskExecutor.getInstance().setDelegate(null)
        Dispatchers.resetMain()
    }

    @Test
    fun `the first real error is reported when every search failed`() {
        byName = RadioBrowserResult.Error("first"); byTag = down; byCountry = down
        viewModel.search("jazz")
        assertEquals("first", viewModel.errorMessage.value)
        assertEquals("first", viewModel.loadError.value)
        viewModel.clearError()
        assertEquals("the reason stays after the message was shown", "first", viewModel.loadError.value)
    }

    @Test
    fun `one failed search is reported when the others found nothing`() {
        byTag = down
        viewModel.search("jazz")
        assertEquals("down", viewModel.loadError.value)
    }

    @Test
    fun `stations that were found are shown although a search failed`() {
        byName = down
        byTag = RadioBrowserResult.Success(listOf(mockk<RadioBrowserStation>(relaxed = true)))
        viewModel.search("jazz")
        assertNull(viewModel.loadError.value)
        assertEquals(1, viewModel.stations.value?.size)
    }

    @Test
    fun `no such station is not an error`() {
        viewModel.search("jazz")
        assertNull(viewModel.errorMessage.value)
        assertNull(viewModel.loadError.value)
        assertEquals(false, viewModel.isLoading.value)
    }

    @Test
    fun `the next search clears the error`() {
        byName = down
        viewModel.search("jazz")
        byName = none
        viewModel.search("rock")
        assertNull(viewModel.loadError.value)
    }

    @Test
    fun `a late list does not replace the search that came after it`() {
        viewModel.loadAllPrivacyStations()
        viewModel.search("jazz")
        found.complete(stations(1))
        wholeList.complete(stations(5))
        assertEquals(1, viewModel.stations.value?.size)
    }

    @Test
    fun `a late failure does not end or fail the search that came after it`() {
        viewModel.loadAllPrivacyStations()
        viewModel.search("jazz")
        wholeList.complete(registryDown)
        assertEquals(true, viewModel.isLoading.value)
        assertNull(viewModel.loadError.value)
        found.complete(stations(0))
        assertEquals(false, viewModel.isLoading.value)
        assertNull(viewModel.loadError.value)
    }

    @Test
    fun `built-in stations for a list that failed do not replace a newer search`() {
        val torList = CompletableDeferred<RadioRegistryResult<List<RadioRegistryStation>>>()
        coEvery { anyConstructed<RadioRegistryRepository>().getTorStations(any(), any()) } coAnswers { torList.await() }
        val readingBuiltIn = CountDownLatch(1)
        val searched = CountDownLatch(1)
        mockkObject(DefaultStations)
        try {
            every { DefaultStations.getTorStations(any()) } answers {
                readingBuiltIn.countDown()
                searched.await(5, TimeUnit.SECONDS)
                List(5) { RadioStation(name = "built-in $it", streamUrl = "http://$it.onion/") }
            }
            viewModel.loadApiTorStations()
            torList.complete(registryDown)
            // The search comes while the built-in stations are already being read
            assertEquals(true, readingBuiltIn.await(5, TimeUnit.SECONDS))
            found.complete(stations(1))
            viewModel.search("jazz")
            val load = viewModel.viewModelScope.coroutineContext.job.children.toList()
            searched.countDown()
            runBlocking { withTimeout(5000) { load.forEach { it.join() } } }
            assertEquals(1, viewModel.stations.value?.size)
            assertEquals(false, viewModel.isLoading.value)
        } finally {
            unmockkObject(DefaultStations)
        }
    }

    @Test
    fun `a late registry list does not replace ordinary stations`() {
        viewModel.loadAllPrivacyStations()
        viewModel.loadAllStations()
        wholeList.complete(stations(5))
        assertEquals(0, viewModel.stations.value?.size)
        assertEquals(false, viewModel.isLoading.value)
    }

    @Test
    fun `a refused load ends the one before it`() {
        viewModel.loadAllPrivacyStations()
        every { anyConstructed<RadioBrowserRepository>().isTorRequiredButNotConnected() } returns true
        viewModel.loadAllStations()
        assertEquals(false, viewModel.isLoading.value)
        wholeList.complete(stations(5))
        assertEquals(0, viewModel.stations.value?.size)
    }

    @Test
    fun `a registry failure is explained without the technical text`() {
        wholeList.complete(registryDown)
        viewModel.loadAllPrivacyStations()
        assertEquals("translated outage", viewModel.loadError.value)
        found.complete(RadioRegistryResult.Error("Request blocked", RequestBlockedException()))
        viewModel.search("jazz")
        assertEquals("translated refusal", viewModel.loadError.value)
    }
}
