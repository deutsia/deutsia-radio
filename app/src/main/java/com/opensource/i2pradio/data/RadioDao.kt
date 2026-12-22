package com.opensource.i2pradio.data

import androidx.lifecycle.LiveData
import androidx.room.*

@Dao
interface RadioDao {
    // Default sorting: liked first, then presets, then by added time (oldest first)
    @Query("SELECT * FROM radio_stations ORDER BY isLiked DESC, isPreset DESC, addedTimestamp ASC")
    fun getAllStations(): LiveData<List<RadioStation>>

    // Sort by name alphabetically
    @Query("SELECT * FROM radio_stations ORDER BY isLiked DESC, name ASC")
    fun getAllStationsSortedByName(): LiveData<List<RadioStation>>

    // Sort by recently played
    @Query("SELECT * FROM radio_stations ORDER BY isLiked DESC, lastPlayedAt DESC")
    fun getAllStationsSortedByRecentlyPlayed(): LiveData<List<RadioStation>>

    // Get only liked stations
    @Query("SELECT * FROM radio_stations WHERE isLiked = 1 ORDER BY name ASC")
    fun getLikedStations(): LiveData<List<RadioStation>>

    // Sort by genre (alphabetically by genre, then by station name)
    @Query("SELECT * FROM radio_stations ORDER BY genre ASC, name ASC")
    fun getAllStationsSortedByGenre(): LiveData<List<RadioStation>>

    // User-defined custom order (drag/move up-down)
    @Query("SELECT * FROM radio_stations ORDER BY displayOrder ASC, id ASC")
    fun getAllStationsSortedByCustom(): LiveData<List<RadioStation>>

    // Custom order as a plain list, for the playback queue (skip next/previous)
    @Query("SELECT * FROM radio_stations ORDER BY displayOrder ASC, id ASC")
    suspend fun getStationsByCustomOrderSync(): List<RadioStation>

    // Synchronous queue snapshots mirroring each sort/filter, so skip-next/previous
    // walks stations in the same order the user currently sees them.
    @Query("SELECT * FROM radio_stations ORDER BY isLiked DESC, name ASC")
    suspend fun getStationsByNameSync(): List<RadioStation>

    @Query("SELECT * FROM radio_stations ORDER BY isLiked DESC, lastPlayedAt DESC")
    suspend fun getStationsByRecentlyPlayedSync(): List<RadioStation>

    @Query("SELECT * FROM radio_stations WHERE isLiked = 1 ORDER BY name ASC")
    suspend fun getLikedStationsSync(): List<RadioStation>

    @Query("SELECT * FROM radio_stations ORDER BY genre ASC, name ASC")
    suspend fun getStationsByGenreOrderSync(): List<RadioStation>

    @Query("SELECT * FROM radio_stations WHERE genre = :genre ORDER BY isLiked DESC, isPreset DESC, addedTimestamp ASC")
    suspend fun getStationsByGenreDefaultSync(genre: String): List<RadioStation>

    @Query("SELECT * FROM radio_stations WHERE genre = :genre ORDER BY isLiked DESC, name ASC")
    suspend fun getStationsByGenreNameSync(genre: String): List<RadioStation>

    @Query("SELECT * FROM radio_stations WHERE genre = :genre ORDER BY isLiked DESC, lastPlayedAt DESC")
    suspend fun getStationsByGenreRecentlyPlayedSync(genre: String): List<RadioStation>

    @Query("SELECT * FROM radio_stations WHERE genre = :genre AND isLiked = 1 ORDER BY name ASC")
    suspend fun getLikedStationsByGenreSync(genre: String): List<RadioStation>

    // Persist a station's position in the custom order
    @Query("UPDATE radio_stations SET displayOrder = :order WHERE id = :id")
    suspend fun updateDisplayOrder(id: Long, order: Int)

    // Give the stations the positions they have in this list, all of them or none
    @Transaction
    suspend fun setDisplayOrder(orderedIds: List<Long>) {
        orderedIds.forEachIndexed { index, id -> updateDisplayOrder(id, index) }
    }

    // The position after the last station in the custom order
    @Query("SELECT COALESCE(MAX(displayOrder), -1) + 1 FROM radio_stations")
    suspend fun nextDisplayOrder(): Int

    @Query("SELECT * FROM radio_stations WHERE genre = :genre ORDER BY addedTimestamp DESC")
    fun getStationsByGenre(genre: String): LiveData<List<RadioStation>>

    // Get stations by genre with different sort orders
    @Query("SELECT * FROM radio_stations WHERE genre = :genre ORDER BY isLiked DESC, isPreset DESC, addedTimestamp ASC")
    fun getStationsByGenreDefault(genre: String): LiveData<List<RadioStation>>

    @Query("SELECT * FROM radio_stations WHERE genre = :genre ORDER BY isLiked DESC, name ASC")
    fun getStationsByGenreSortedByName(genre: String): LiveData<List<RadioStation>>

    @Query("SELECT * FROM radio_stations WHERE genre = :genre ORDER BY isLiked DESC, lastPlayedAt DESC")
    fun getStationsByGenreSortedByRecentlyPlayed(genre: String): LiveData<List<RadioStation>>

    @Query("SELECT * FROM radio_stations WHERE genre = :genre AND isLiked = 1 ORDER BY name ASC")
    fun getLikedStationsByGenre(genre: String): LiveData<List<RadioStation>>

    // Get all unique genres
    @Query("SELECT DISTINCT genre FROM radio_stations ORDER BY genre ASC")
    fun getAllGenres(): LiveData<List<String>>

    // Synchronous version for immediate access
    @Query("SELECT DISTINCT genre FROM radio_stations ORDER BY genre ASC")
    suspend fun getAllGenresSync(): List<String>

    // Reassign every station using oldGenre to newGenre. Used to rename a genre,
    // or to delete one by moving its stations to "Other".
    @Query("UPDATE radio_stations SET genre = :newGenre WHERE genre = :oldGenre")
    suspend fun renameGenre(oldGenre: String, newGenre: String)

    // Count how many stations currently use a given genre
    @Query("SELECT COUNT(*) FROM radio_stations WHERE genre = :genre")
    suspend fun countStationsByGenre(genre: String): Int

    // Get all stations synchronously for search filtering
    @Query("SELECT * FROM radio_stations ORDER BY isLiked DESC, isPreset DESC, addedTimestamp ASC")
    suspend fun getAllStationsSync(): List<RadioStation>

    @Query("SELECT * FROM radio_stations WHERE id = :id")
    suspend fun getStationById(id: Long): RadioStation?

    // Find an existing station by its stream URL (used to avoid saving duplicates
    // of a station that's already in the library under a different source/UUID).
    @Query("SELECT * FROM radio_stations WHERE streamUrl = :streamUrl LIMIT 1")
    suspend fun getStationByStreamUrl(streamUrl: String): RadioStation?

    // Writes the row as it is. Use insertStation, which gives it a position.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRow(station: RadioStation): Long

    // Add a station at the end of the custom order
    @Transaction
    suspend fun insertStation(station: RadioStation): Long =
        insertRow(station.copy(displayOrder = nextDisplayOrder()))

    @Update
    suspend fun updateStation(station: RadioStation)

    @Delete
    suspend fun deleteStation(station: RadioStation)

    @Query("DELETE FROM radio_stations WHERE id = :id")
    suspend fun deleteStationById(id: Long)

    @Query("DELETE FROM radio_stations WHERE id IN (:ids)")
    suspend fun deleteStationsByIds(ids: List<Long>)

    @Query("DELETE FROM radio_stations")
    suspend fun deleteAllStations()

    // Toggle like status
    @Query("UPDATE radio_stations SET isLiked = NOT isLiked WHERE id = :id")
    suspend fun toggleLike(id: Long)

    // Update last played timestamp
    @Query("UPDATE radio_stations SET lastPlayedAt = :timestamp WHERE id = :id")
    suspend fun updateLastPlayedAt(id: Long, timestamp: Long)

    // ==================== RadioBrowser Integration ====================

    // Get station by RadioBrowser UUID (for deduplication)
    @Query("SELECT * FROM radio_stations WHERE radioBrowserUuid = :uuid LIMIT 1")
    suspend fun getStationByRadioBrowserUuid(uuid: String): RadioStation?

    // Check if a RadioBrowser station is already saved
    @Query("SELECT COUNT(*) FROM radio_stations WHERE radioBrowserUuid = :uuid")
    suspend fun countByRadioBrowserUuid(uuid: String): Int

    // Get all stations from RadioBrowser source
    @Query("SELECT * FROM radio_stations WHERE source = 'RADIOBROWSER' ORDER BY cachedAt DESC")
    fun getRadioBrowserStations(): LiveData<List<RadioStation>>

    // Get cached stations by country
    @Query("SELECT * FROM radio_stations WHERE source = 'RADIOBROWSER' AND countryCode = :countryCode ORDER BY name ASC")
    suspend fun getCachedStationsByCountry(countryCode: String): List<RadioStation>

    // Delete stale cached stations (older than given timestamp)
    @Query("DELETE FROM radio_stations WHERE source = 'RADIOBROWSER' AND isLiked = 0 AND cachedAt < :olderThan")
    suspend fun deleteStaleCachedStations(olderThan: Long)

    // Get stations by source
    @Query("SELECT * FROM radio_stations WHERE source = :source ORDER BY name ASC")
    suspend fun getStationsBySource(source: String): List<RadioStation>

    // Add stations at the end of the custom order, all of them or none
    @Transaction
    suspend fun insertStations(stations: List<RadioStation>) {
        val first = nextDisplayOrder()
        stations.forEachIndexed { index, station -> insertRow(station.copy(displayOrder = first + index)) }
    }

    @Query("SELECT streamUrl FROM radio_stations")
    suspend fun getAllStreamUrls(): List<String>

    /**
     * Add the stations whose address is not in the library yet, or put them in the
     * place of the library. If anything goes wrong the library stays as it was.
     *
     * @return how many were added
     */
    @Transaction
    suspend fun importStations(stations: List<RadioStation>, replaceExisting: Boolean): Int {
        require(stations.isNotEmpty()) { "Nothing to import" }
        if (replaceExisting) deleteAllStations()
        val added = stationsToAdd(stations, getAllStreamUrls())
        insertStations(added)
        return added.size
    }

    // Update cached station's verification timestamp
    @Query("UPDATE radio_stations SET lastVerified = :timestamp WHERE id = :id")
    suspend fun updateLastVerified(id: Long, timestamp: Long)

    // Get multiple stations by RadioBrowser UUIDs (batch query to avoid N+1 problem)
    @Query("SELECT * FROM radio_stations WHERE radioBrowserUuid IN (:uuids)")
    suspend fun getStationsByRadioBrowserUuids(uuids: List<String>): List<RadioStation>

    // ==================== Browse History ====================

    // Get browse history, ordered by most recent first, limited to 75 items
    @Query("SELECT * FROM browse_history ORDER BY visitedAt DESC LIMIT 75")
    suspend fun getBrowseHistory(): List<BrowseHistory>

    // Insert a browse history entry
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBrowseHistory(browseHistory: BrowseHistory): Long

    // Delete old browse history entries to keep only the most recent 75
    // This query finds the 75th most recent visitedAt timestamp and deletes everything older
    @Query("""
        DELETE FROM browse_history
        WHERE visitedAt < (
            SELECT visitedAt FROM browse_history
            ORDER BY visitedAt DESC
            LIMIT 1 OFFSET 74
        )
    """)
    suspend fun deleteOldBrowseHistory()

    // Check if a station is already in browse history
    @Query("SELECT COUNT(*) FROM browse_history WHERE radioBrowserUuid = :uuid")
    suspend fun countBrowseHistoryByUuid(uuid: String): Int

    // Update the visitedAt timestamp for an existing browse history entry
    @Query("UPDATE browse_history SET visitedAt = :timestamp WHERE radioBrowserUuid = :uuid")
    suspend fun updateBrowseHistoryTimestamp(uuid: String, timestamp: Long)

    // Clear all browse history
    @Query("DELETE FROM browse_history")
    suspend fun clearBrowseHistory()
}

/** The stations whose address is neither in the library nor earlier in the list. */
internal fun stationsToAdd(stations: List<RadioStation>, existingUrls: Collection<String>): List<RadioStation> {
    val known = existingUrls.toHashSet()
    return stations.filter { known.add(it.streamUrl) }
}
