package com.opensource.i2pradio.ui.browse

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowseStateTest {

    private val flags = listOf(false, true)

    @Test
    fun `stations stay whatever happens to the next request`() {
        for (blocked in flags) for (loading in flags) for (failed in flags) {
            assertEquals(BrowseState.LIST, browseState(true, blocked, loading, failed))
        }
    }

    @Test
    fun `without stations a block comes before everything else`() {
        for (loading in flags) for (failed in flags) {
            assertEquals(BrowseState.TOR_BLOCKED, browseState(false, true, loading, failed))
        }
    }

    @Test
    fun `then loading, then the error, and only then that there is nothing`() {
        assertEquals(BrowseState.LOADING, browseState(false, false, loading = true, failed = true))
        assertEquals(BrowseState.LOADING, browseState(false, false, loading = true, failed = false))
        assertEquals(BrowseState.ERROR, browseState(false, false, loading = false, failed = true))
        assertEquals(BrowseState.EMPTY, browseState(false, false, loading = false, failed = false))
    }

    private val full = DirectoryStatus(hasStations = true, complete = true, loading = false, error = null)
    private val loading = DirectoryStatus(hasStations = false, complete = false, loading = true, error = null)
    private val empty = DirectoryStatus(hasStations = false, complete = false, loading = false, error = null)
    private fun down(why: String) = DirectoryStatus(hasStations = false, complete = false, loading = false, error = why)
    private fun partial(why: String) = DirectoryStatus(hasStations = true, complete = false, loading = false, error = why)

    @Test
    fun `radio browser down is an error although the registry has stations`() {
        assertEquals(DiscoveryState(BrowseState.ERROR, "rb", null), discoveryState(down("rb"), full, false))
        assertEquals(DiscoveryState(BrowseState.ERROR, "rb", null), discoveryState(down("rb"), loading, false))
        assertEquals("cut off after some sections", DiscoveryState(BrowseState.ERROR, "rb", null), discoveryState(partial("rb"), full, false))
    }

    @Test
    fun `registry down is said in its own section when there are other stations`() {
        assertEquals(DiscoveryState(BrowseState.LIST, null, "reg"), discoveryState(full, down("reg"), false))
        assertEquals(DiscoveryState(BrowseState.LIST, null, "reg"), discoveryState(full, partial("reg"), false))
        assertEquals(DiscoveryState(BrowseState.LOADING, null, "reg"), discoveryState(loading, down("reg"), false))
    }

    @Test
    fun `there is one error for the page when nothing loaded`() {
        assertEquals(DiscoveryState(BrowseState.ERROR, "rb", null), discoveryState(down("rb"), down("reg"), false))
        assertEquals(DiscoveryState(BrowseState.ERROR, "reg", null), discoveryState(empty, down("reg"), false))
        assertEquals(DiscoveryState(BrowseState.ERROR, "rb", null), discoveryState(down("rb"), null, false))
    }

    @Test
    fun `without tor no directory is blamed`() {
        assertEquals(DiscoveryState(BrowseState.TOR_BLOCKED, null, null), discoveryState(down("rb"), down("reg"), true))
        assertEquals(DiscoveryState(BrowseState.LIST, null, null), discoveryState(down("rb"), full, true))
        assertEquals(DiscoveryState(BrowseState.LIST, null, null), discoveryState(full, down("reg"), true))
    }

    @Test
    fun `an error waits for the load and is not shown over complete sections`() {
        val again = DirectoryStatus(hasStations = true, complete = false, loading = true, error = "rb")
        val kept = DirectoryStatus(hasStations = true, complete = true, loading = false, error = "rb")
        assertEquals(DiscoveryState(BrowseState.LIST, null, null), discoveryState(again, full, false))
        assertEquals(DiscoveryState(BrowseState.LIST, null, null), discoveryState(kept, full, false))
        assertEquals(DiscoveryState(BrowseState.LOADING, null, null), discoveryState(loading, loading, false))
        assertEquals(DiscoveryState(BrowseState.EMPTY, null, null), discoveryState(empty, empty, false))
    }
}
