package com.opensource.i2pradio.ui.browse

import android.app.Application
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserRepository
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserResult
import com.opensource.i2pradio.data.radioregistry.RadioRegistryRepository
import com.opensource.i2pradio.data.radioregistry.RadioRegistryResult
import com.opensource.i2pradio.data.radioregistry.RadioRegistryStation
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/** Lists that Force Tor refused while Tor was down load again once it is up. */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseViewModelTorRetryTest {

    private var blocked = false
    private lateinit var viewModel: BrowseViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        // Encrypted storage and Room need a device
        mockkObject(PreferencesHelper, RadioDatabase.Companion)
        every { RadioDatabase.getDatabase(any()) } returns mockk(relaxed = true)
        every { PreferencesHelper.isRadioBrowserApiDisabled(any()) } returns false
        every { PreferencesHelper.isRadioRegistryApiDisabled(any()) } returns false
        mockkConstructor(RadioBrowserRepository::class, RadioRegistryRepository::class)
        every { anyConstructed<RadioBrowserRepository>().isTorRequiredButNotConnected() } answers { blocked }
        every { anyConstructed<RadioRegistryRepository>().isTorRequiredButNotConnected() } answers { blocked }
        val browser = RadioBrowserResult.Error("not under test")
        coEvery { anyConstructed<RadioBrowserRepository>().searchStations(any(), any(), any(), any(), any(), any(), any()) } returns browser
        coEvery { anyConstructed<RadioBrowserRepository>().getByCountryCode(any(), any(), any()) } returns browser
        coEvery { anyConstructed<RadioBrowserRepository>().getByLanguage(any(), any(), any()) } returns browser
        coEvery { anyConstructed<RadioBrowserRepository>().getTopVoted(any(), any()) } returns browser
        coEvery { anyConstructed<RadioBrowserRepository>().getTopClicked(any(), any()) } returns browser
        coEvery { anyConstructed<RadioBrowserRepository>().getRecentlyChanged(any(), any()) } returns browser
        coEvery { anyConstructed<RadioBrowserRepository>().getCountries() } returns browser
        coEvery { anyConstructed<RadioBrowserRepository>().getTags(any()) } returns browser
        coEvery { anyConstructed<RadioBrowserRepository>().getLanguages(any()) } returns browser
        val registry = RadioRegistryResult.Error("not under test")
        coEvery { anyConstructed<RadioRegistryRepository>().getGenres() } returns registry
        coEvery { anyConstructed<RadioRegistryRepository>().getTorStations(any(), any()) } returns registry
        coEvery { anyConstructed<RadioRegistryRepository>().getI2pStations(any(), any()) } returns registry
        coEvery { anyConstructed<RadioRegistryRepository>().getAllPrivacyStations(any(), any()) } returns registry
        coEvery { anyConstructed<RadioRegistryRepository>().getStationsByGenre(any(), any()) } returns registry
        coEvery { anyConstructed<RadioRegistryRepository>().searchStations(any(), any(), any(), any()) } returns registry

        // Browse opens while Tor is connected, so nothing is refused yet
        viewModel = BrowseViewModel(mockk<Application>(relaxed = true))
    }

    @After
    fun tearDown() {
        unmockkObject(PreferencesHelper, RadioDatabase.Companion)
        unmockkConstructor(RadioBrowserRepository::class, RadioRegistryRepository::class)
        ArchTaskExecutor.getInstance().setDelegate(null)
        Dispatchers.resetMain()
    }

    /** [load] is refused, then Tor connects. */
    private fun refuseThenConnect(load: () -> Unit) {
        blocked = true
        viewModel.refreshTorWarning()
        load()
        blocked = false
        viewModel.refreshTorWarning()
    }

    @Test
    fun `the list of all privacy stations loads again`() {
        refuseThenConnect { viewModel.loadAllPrivacyStations() }
        coVerify(timeout = 5000, exactly = 2) { anyConstructed<RadioRegistryRepository>().getAllPrivacyStations(any(), any()) }
    }

    @Test
    fun `the tor and i2p lists load again`() {
        refuseThenConnect { viewModel.loadApiTorStations() }
        coVerify(timeout = 5000, exactly = 2) { anyConstructed<RadioRegistryRepository>().getTorStations(any(), 100) }
        refuseThenConnect { viewModel.loadApiI2pStations() }
        coVerify(timeout = 5000, exactly = 2) { anyConstructed<RadioRegistryRepository>().getI2pStations(any(), 100) }
    }

    @Test
    fun `stations stay in the list until the answer comes`() {
        val station = mockk<RadioRegistryStation>(relaxed = true)
        coEvery { anyConstructed<RadioRegistryRepository>().getAllPrivacyStations(any(), any()) } returns
            RadioRegistryResult.Success(listOf(station))
        val seen = CopyOnWriteArrayList<Int>()
        viewModel.loadAllPrivacyStations()
        viewModel.stations.observeForever { seen += it.size }
        val deadline = System.currentTimeMillis() + 5000
        while (seen.last() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        seen.clear()

        refuseThenConnect { viewModel.loadAllPrivacyStations() }
        coVerify(timeout = 5000, exactly = 3) { anyConstructed<RadioRegistryRepository>().getAllPrivacyStations(any(), any()) }
        assertFalse(0 in seen)
    }

    @Test
    fun `a genre filter is kept`() {
        viewModel.loadAllPrivacyStations()
        refuseThenConnect { viewModel.filterByRegistryGenre("jazz") }
        coVerify(timeout = 5000, exactly = 2) { anyConstructed<RadioRegistryRepository>().getStationsByGenre("jazz", null) }
        assertEquals("jazz", viewModel.selectedRegistryGenre.value)
    }

    @Test
    fun `a privacy search is repeated`() {
        coEvery { anyConstructed<RadioRegistryRepository>().getTorStations(any(), any()) } returns
            RadioRegistryResult.Success(emptyList())
        viewModel.loadApiTorStations()
        refuseThenConnect { viewModel.search("news") }
        coVerify(timeout = 5000, exactly = 2) { anyConstructed<RadioRegistryRepository>().searchStations("news", "tor", any(), any()) }
    }

    @Test
    fun `nothing loads twice when nothing was refused`() {
        viewModel.loadAllPrivacyStations()
        coVerify(timeout = 5000, exactly = 1) { anyConstructed<RadioRegistryRepository>().getAllPrivacyStations(any(), any()) }
        blocked = true
        viewModel.refreshTorWarning()
        blocked = false
        viewModel.refreshTorWarning()
        Thread.sleep(200)
        coVerify(exactly = 1) { anyConstructed<RadioRegistryRepository>().getAllPrivacyStations(any(), any()) }
    }
}
