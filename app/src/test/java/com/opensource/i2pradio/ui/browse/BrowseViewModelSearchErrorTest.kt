package com.opensource.i2pradio.ui.browse

import android.app.Application
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserRepository
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserResult
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserStation
import com.opensource.i2pradio.data.radioregistry.RadioRegistryRepository
import com.opensource.i2pradio.data.radioregistry.RadioRegistryResult
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** A search tells a directory that is down from one that has no such station. */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseViewModelSearchErrorTest {

    private val none = RadioBrowserResult.Success(emptyList<RadioBrowserStation>())
    private val down = RadioBrowserResult.Error("down")

    /** Answers of the searches by name, tag and country. */
    private var byName: RadioBrowserResult<List<RadioBrowserStation>> = none
    private var byTag: RadioBrowserResult<List<RadioBrowserStation>> = none
    private var byCountry: RadioBrowserResult<List<RadioBrowserStation>> = none
    private lateinit var viewModel: BrowseViewModel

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
        viewModel = BrowseViewModel(mockk<Application>(relaxed = true))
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
}
