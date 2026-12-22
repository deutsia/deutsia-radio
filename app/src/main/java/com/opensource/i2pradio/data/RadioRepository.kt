package com.opensource.i2pradio.data

import android.content.Context
import androidx.lifecycle.LiveData
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class SortOrder {
    DEFAULT,         // Liked first, then presets, then by added time
    NAME,            // Alphabetical by name
    RECENTLY_PLAYED, // Most recently played first
    LIKED,           // Only liked stations
    GENRE,           // Sorted by genre alphabetically, then by name
    CUSTOM           // User-defined order (move up/down)
}

class RadioRepository(private val context: Context) {
    private val radioDao = RadioDatabase.getDatabase(context).radioDao()

    val allStations: LiveData<List<RadioStation>> = radioDao.getAllStations()

    fun getStationsSorted(sortOrder: SortOrder): LiveData<List<RadioStation>> {
        return when (sortOrder) {
            SortOrder.DEFAULT -> radioDao.getAllStations()
            SortOrder.NAME -> radioDao.getAllStationsSortedByName()
            SortOrder.RECENTLY_PLAYED -> radioDao.getAllStationsSortedByRecentlyPlayed()
            SortOrder.LIKED -> radioDao.getLikedStations()
            SortOrder.GENRE -> radioDao.getAllStationsSortedByGenre()
            SortOrder.CUSTOM -> radioDao.getAllStationsSortedByCustom()
        }
    }

    fun getStationsByGenreSorted(genre: String, sortOrder: SortOrder): LiveData<List<RadioStation>> {
        return when (sortOrder) {
            SortOrder.DEFAULT -> radioDao.getStationsByGenreDefault(genre)
            SortOrder.NAME -> radioDao.getStationsByGenreSortedByName(genre)
            SortOrder.RECENTLY_PLAYED -> radioDao.getStationsByGenreSortedByRecentlyPlayed(genre)
            SortOrder.LIKED -> radioDao.getLikedStationsByGenre(genre)
            SortOrder.GENRE -> radioDao.getStationsByGenreDefault(genre) // Same as default when filtered by genre
            SortOrder.CUSTOM -> radioDao.getStationsByGenreDefault(genre) // Manual reorder only applies to the full, unfiltered list
        }
    }

    fun getAllGenres(): LiveData<List<String>> = radioDao.getAllGenres()

    suspend fun getAllGenresSync(): List<String> {
        return withContext(Dispatchers.IO) {
            radioDao.getAllGenresSync()
        }
    }

    suspend fun renameGenre(oldGenre: String, newGenre: String) {
        withContext(Dispatchers.IO) {
            radioDao.renameGenre(oldGenre, newGenre)
        }
    }

    suspend fun countStationsByGenre(genre: String): Int {
        return withContext(Dispatchers.IO) {
            radioDao.countStationsByGenre(genre)
        }
    }

    // Persist a new custom order. Reassigns sequential positions to every station
    // in the given order, so values stay distinct regardless of prior state.
    suspend fun setStationOrder(orderedIds: List<Long>) {
        withContext(Dispatchers.IO) {
            radioDao.setDisplayOrder(orderedIds)
        }
    }

    suspend fun getAllStationsSync(): List<RadioStation> {
        return withContext(Dispatchers.IO) {
            radioDao.getAllStationsSync()
        }
    }

    // Library in custom order as a flat list, used as the playback queue.
    suspend fun getStationsByCustomOrderSync(): List<RadioStation> {
        return withContext(Dispatchers.IO) {
            radioDao.getStationsByCustomOrderSync()
        }
    }

    // The playback queue for skip-next/previous: the library in the given sort and
    // genre filter, matching what the user currently sees in the library list.
    suspend fun getQueueStations(sortOrder: SortOrder, genreFilter: String?): List<RadioStation> {
        return withContext(Dispatchers.IO) {
            if (genreFilter != null) {
                when (sortOrder) {
                    SortOrder.NAME -> radioDao.getStationsByGenreNameSync(genreFilter)
                    SortOrder.RECENTLY_PLAYED -> radioDao.getStationsByGenreRecentlyPlayedSync(genreFilter)
                    SortOrder.LIKED -> radioDao.getLikedStationsByGenreSync(genreFilter)
                    // DEFAULT, GENRE and CUSTOM all fall back to the genre's default order
                    else -> radioDao.getStationsByGenreDefaultSync(genreFilter)
                }
            } else {
                when (sortOrder) {
                    SortOrder.DEFAULT -> radioDao.getAllStationsSync()
                    SortOrder.NAME -> radioDao.getStationsByNameSync()
                    SortOrder.RECENTLY_PLAYED -> radioDao.getStationsByRecentlyPlayedSync()
                    SortOrder.LIKED -> radioDao.getLikedStationsSync()
                    SortOrder.GENRE -> radioDao.getStationsByGenreOrderSync()
                    SortOrder.CUSTOM -> radioDao.getStationsByCustomOrderSync()
                }
            }
        }
    }

    fun getLikedStations(): LiveData<List<RadioStation>> = radioDao.getLikedStations()

    suspend fun insertStation(station: RadioStation): Long {
        return withContext(Dispatchers.IO) {
            radioDao.insertStation(station)
        }
    }

    /** See [RadioDao.importStations]. */
    suspend fun importStations(stations: List<RadioStation>, replaceExisting: Boolean): Int {
        return withContext(Dispatchers.IO) {
            ScheduleRepository.changingStations(context) { radioDao.importStations(stations, replaceExisting) }
        }
    }

    suspend fun updateStation(station: RadioStation) {
        withContext(Dispatchers.IO) {
            ScheduleRepository.changingStations(context) { radioDao.updateStation(station) }
        }
    }

    suspend fun deleteStation(station: RadioStation) {
        withContext(Dispatchers.IO) {
            ScheduleRepository.changingStations(context) { radioDao.deleteStation(station) }
        }
    }

    suspend fun deleteStationsByIds(stationIds: List<Long>) {
        withContext(Dispatchers.IO) {
            ScheduleRepository.changingStations(context) { radioDao.deleteStationsByIds(stationIds) }
        }
    }

    suspend fun getStationById(id: Long): RadioStation? {
        return withContext(Dispatchers.IO) {
            radioDao.getStationById(id)
        }
    }

    suspend fun toggleLike(stationId: Long) {
        withContext(Dispatchers.IO) {
            radioDao.toggleLike(stationId)
        }
    }

    suspend fun updateLastPlayedAt(stationId: Long) {
        withContext(Dispatchers.IO) {
            radioDao.updateLastPlayedAt(stationId, System.currentTimeMillis())
        }
    }

    suspend fun initializePresetStations(context: Context) {
        withContext(Dispatchers.IO) {
            // Check if we've already initialized presets
            if (PreferencesHelper.arePresetsInitialized(context)) {
                return@withContext
            }

            // Add preset stations from bundled JSON
            radioDao.insertStations(DefaultStations.getPresetStations(context))

            // Mark as initialized
            PreferencesHelper.setPresetsInitialized(context, true)
        }
    }

    /**
     * Clear all cached API stations that are not liked by the user.
     * This removes leftover cache entries from the old caching system.
     */
    suspend fun clearUnlikedCachedStations() {
        withContext(Dispatchers.IO) {
            // Delete all cached stations older than now (i.e., all of them)
            radioDao.deleteStaleCachedStations(System.currentTimeMillis() + 1)
        }
    }
}
