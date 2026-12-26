package com.opensource.i2pradio.data

import android.content.Context
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class PlayedRecentlyTest {
    private val context = mockk<Context>(relaxed = true)
    private val rows = mutableListOf<BrowseHistory>()
    private val station = RadioStation(
        name = "One", streamUrl = "https://old.example/live", genre = "Jazz", country = "Ireland", radioBrowserUuid = "u", coverArtUri = "https://old.example/logo.png"
    )

    @Before
    fun setUp() {
        mockkObject(PreferencesHelper, RadioDatabase.Companion)
        every { PreferencesHelper.keepsHistory(any()) } returns true
        val dao = mockk<RadioDao>(relaxed = true)
        every { RadioDatabase.getDatabase(any()) } returns mockk { every { radioDao() } returns dao }
        coEvery { dao.getBrowseHistory() } answers { rows.sortedByDescending { it.visitedAt } }
        coEvery { dao.countBrowseHistoryByUuid(any()) } answers { rows.count { it.radioBrowserUuid == firstArg() } }
        // As REPLACE does it
        coEvery { dao.insertBrowseHistory(any()) } answers {
            val row = firstArg<BrowseHistory>().let { if (it.id == 0L) it.copy(id = rows.size + 1L) else it }
            rows.removeAll { it.id == row.id }
            rows += row
            row.id
        }
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `a station that is played again brings its new address`() = runBlocking {
        val played = PlayedRecently(context)
        played.add(station)
        played.add(station.copy(name = "Two", radioBrowserUuid = "v"))
        val before = rows.first { it.radioBrowserUuid == "u" }.visitedAt
        played.add(station.copy(name = "One FM", streamUrl = "https://new.example/live", genre = "Blues", country = "Wales", coverArtUri = null))
        assertEquals(2, rows.size)
        val now = rows.single { it.radioBrowserUuid == "u" }
        assertEquals(
            listOf("One FM", "https://new.example/live", "Blues", "Wales", null), now.run { listOf(stationName, streamUrl, genre, country, coverArtUri) }
        )
        assertEquals(true, now.visitedAt >= before)
    }
}
