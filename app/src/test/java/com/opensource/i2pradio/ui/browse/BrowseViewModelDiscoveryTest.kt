package com.opensource.i2pradio.ui.browse

import android.app.Application
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.radiobrowser.BrowseCategory
import com.opensource.i2pradio.data.radiobrowser.CountryInfo
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserRepository
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserResult
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserStation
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

private typealias Browser = RadioBrowserResult<List<RadioBrowserStation>>
private typealias Registry = RadioRegistryResult<List<RadioRegistryStation>>

/** Discovery mode ends every load, says why it failed, and never shows an old answer after a newer one. */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseViewModelDiscoveryTest {

    private val down: Browser = RadioBrowserResult.Error("down")
    private val registryDown: Registry = RadioRegistryResult.Error("Value <!DOCTYPE cannot be converted")

    private var blocked = false
    private var usa: suspend () -> Browser = { stations(1) }
    private var others: suspend () -> Browser = { stations(1) }
    private var tor: suspend () -> Registry = { registryStations(1) }
    private var i2p: suspend () -> Registry = { registryStations(1) }

    private fun stations(count: Int): Browser =
        RadioBrowserResult.Success(List(count) { mockk<RadioBrowserStation>(relaxed = true) })
    private fun registryStations(count: Int): Registry =
        RadioRegistryResult.Success(List(count) { mockk<RadioRegistryStation>(relaxed = true) })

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
        every { anyConstructed<RadioBrowserRepository>().isTorRequiredButNotConnected() } answers { blocked }
        every { anyConstructed<RadioRegistryRepository>().isTorRequiredButNotConnected() } answers { blocked }
        coEvery { anyConstructed<RadioBrowserRepository>().searchStations(any(), any(), any(), any(), any(), any(), any()) } returns stations(0)
        coEvery { anyConstructed<RadioBrowserRepository>().getStationInfoByUuids(any()) } returns emptyMap()
        coEvery { anyConstructed<RadioBrowserRepository>().getByCountryCode("US", 10, any()) } coAnswers { usa() }
        coEvery { anyConstructed<RadioBrowserRepository>().getByCountryCode("DE", 10, any()) } coAnswers { others() }
        coEvery { anyConstructed<RadioBrowserRepository>().getByCountryCode(any(), 50, any()) } returns stations(3)
        coEvery { anyConstructed<RadioBrowserRepository>().getByLanguage(any(), any(), any()) } coAnswers { others() }
        coEvery { anyConstructed<RadioBrowserRepository>().getTopVoted(any(), any()) } coAnswers { others() }
        coEvery { anyConstructed<RadioBrowserRepository>().getTopClicked(any(), any()) } coAnswers { others() }
        coEvery { anyConstructed<RadioBrowserRepository>().getRecentlyChanged(any(), any()) } coAnswers { others() }
        coEvery { anyConstructed<RadioBrowserRepository>().getCountries() } returns RadioBrowserResult.Success(emptyList())
        coEvery { anyConstructed<RadioBrowserRepository>().getTags(any()) } returns RadioBrowserResult.Success(emptyList())
        coEvery { anyConstructed<RadioBrowserRepository>().getLanguages(any()) } returns RadioBrowserResult.Success(emptyList())
        coEvery { anyConstructed<RadioRegistryRepository>().getGenres() } returns RadioRegistryResult.Success(emptyList())
        coEvery { anyConstructed<RadioRegistryRepository>().getTorStations(any(), 20) } coAnswers { tor() }
        coEvery { anyConstructed<RadioRegistryRepository>().getI2pStations(any(), 20) } coAnswers { i2p() }
        coEvery { anyConstructed<RadioRegistryRepository>().getAllPrivacyStations(any(), any()) } returns registryDown
    }

    @After
    fun tearDown() {
        unmockkObject(PreferencesHelper, RadioDatabase.Companion)
        unmockkConstructor(RadioBrowserRepository::class, RadioRegistryRepository::class)
        ArchTaskExecutor.getInstance().setDelegate(null)
        Dispatchers.resetMain()
    }

    private fun open(): BrowseViewModel {
        val app = mockk<Application>(relaxed = true)
        every { app.getString(R.string.error_radio_registry_unavailable) } returns "translated outage"
        return BrowseViewModel(app)
    }

    @Test
    fun `a slow old load does not replace the sections of a newer one`() {
        val old = CompletableDeferred<Browser>()
        val oldTor = CompletableDeferred<Registry>()
        usa = { old.await() }
        tor = { oldTor.await() }
        val viewModel = open()
        usa = { stations(2) }
        tor = { registryStations(2) }
        viewModel.retryDiscovery()
        old.complete(stations(7))
        oldTor.complete(registryStations(7))
        assertEquals(2, viewModel.usaStations.value?.size)
        assertEquals(2, viewModel.privacyTorStations.value?.size)
    }

    @Test
    fun `a slow old failure does not end or fail a newer load`() {
        val old = CompletableDeferred<Browser>()
        val oldTor = CompletableDeferred<Registry>()
        usa = { old.await() }
        tor = { oldTor.await() }
        val viewModel = open()
        usa = { CompletableDeferred<Browser>().await() }
        tor = { CompletableDeferred<Registry>().await() }
        viewModel.retryDiscovery()
        old.complete(down)
        oldTor.complete(registryDown)
        assertEquals(true, viewModel.isDiscoveryLoading.value)
        assertEquals(true, viewModel.isPrivacyRadioLoading.value)
        assertNull(viewModel.discoveryError.value)
        assertNull(viewModel.privacyRadioError.value)
    }

    @Test
    fun `a directory that is down ends the load with a reason and is not asked eight times`() {
        usa = { down }
        others = { down }
        tor = { registryDown }
        val viewModel = open()
        assertEquals(false, viewModel.isDiscoveryLoading.value)
        assertEquals("down", viewModel.discoveryError.value)
        assertEquals(false, viewModel.isPrivacyRadioLoading.value)
        assertEquals("without the technical text", "translated outage", viewModel.privacyRadioError.value)
        coVerify(exactly = 0) { anyConstructed<RadioBrowserRepository>().getByCountryCode("DE", any(), any()) }
    }

    @Test
    fun `one section that fails does not keep the others away`() {
        coEvery { anyConstructed<RadioBrowserRepository>().getTopVoted(any(), any()) } returns down
        tor = { registryDown }
        val viewModel = open()
        assertEquals(0, viewModel.topVotedPreviewStations.value?.size)
        assertEquals(1, viewModel.popularStations.value?.size)
        assertEquals(1, viewModel.newStations.value?.size)
        assertEquals(1, viewModel.privacyI2pStations.value?.size)
    }

    @Test
    fun `what was refused without tor loads once tor connects`() {
        blocked = true
        usa = { down }
        tor = { registryDown }
        i2p = { registryDown }
        val viewModel = open()
        assertEquals(true, viewModel.showTorWarning.value)

        blocked = false
        usa = { stations(1) }
        tor = { registryStations(1) }
        i2p = { registryStations(1) }
        viewModel.refreshTorWarning()
        assertEquals(1, viewModel.usaStations.value?.size)
        assertEquals(1, viewModel.newStations.value?.size)
        assertEquals(1, viewModel.privacyI2pStations.value?.size)
        assertNull(viewModel.discoveryError.value)
        assertNull(viewModel.privacyRadioError.value)
    }

    @Test
    fun `sections cut off when tor went away load once it is back`() {
        others = { down }
        val viewModel = open()
        assertNotNull(viewModel.discoveryError.value)
        blocked = true
        viewModel.refreshTorWarning()
        blocked = false
        others = { stations(1) }
        viewModel.refreshTorWarning()
        assertEquals(1, viewModel.newStations.value?.size)
    }

    @Test
    fun `complete sections do not load again when tor comes back`() {
        val viewModel = open()
        blocked = true
        viewModel.refreshTorWarning()
        blocked = false
        viewModel.refreshTorWarning()
        coVerify(exactly = 1) { anyConstructed<RadioBrowserRepository>().getByCountryCode("US", any(), any()) }
        coVerify(exactly = 1) { anyConstructed<RadioRegistryRepository>().getTorStations(any(), 20) }
    }

    @Test
    fun `another view does not start with the stations of the last one`() {
        val viewModel = open()
        viewModel.loadByCountryCode("US")
        assertEquals(3, viewModel.stations.value?.size)
        viewModel.loadAllPrivacyStations()
        assertEquals(0, viewModel.stations.value?.size)
        assertEquals("translated outage", viewModel.loadError.value)
    }

    @Test
    fun `a list by country without its filter becomes the list of all stations`() {
        val viewModel = open()
        viewModel.filterByCountry(CountryInfo("Germany", "DE", 1))
        viewModel.clearCountryFilter()
        assertEquals(BrowseCategory.ALL_STATIONS, viewModel.currentCategory.value)
        assertNull(viewModel.loadError.value)
    }

    @Test
    fun `going back to discovery ends the load for the results`() {
        val viewModel = open()
        val answer = CompletableDeferred<Browser>()
        coEvery { anyConstructed<RadioBrowserRepository>().getByCountryCode(any(), 50, any()) } coAnswers { answer.await() }
        viewModel.loadByCountryCode("US")
        assertEquals(true, viewModel.isLoading.value)
        viewModel.closeResults()
        answer.complete(stations(3))
        assertEquals(false, viewModel.isLoading.value)
        assertEquals(0, viewModel.stations.value?.size)
        assertNull(viewModel.selectedCountry.value)
    }
}
