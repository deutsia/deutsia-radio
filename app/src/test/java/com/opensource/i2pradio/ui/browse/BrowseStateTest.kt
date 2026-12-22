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
}
