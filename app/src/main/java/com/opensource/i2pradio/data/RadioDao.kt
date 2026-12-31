package com.opensource.i2pradio.data

import androidx.room.*
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamRouter
import kotlinx.coroutines.flow.Flow

@Dao
interface RadioDao {
    // In no useful order, see LibraryView
    @Query("SELECT * FROM radio_stations")
    fun getAllStations(): Flow<List<RadioStation>>

    // Custom order as a plain list, for the playback queue (skip next/previous)
    @Query("SELECT * FROM radio_stations ORDER BY displayOrder ASC, id ASC")
    suspend fun getStationsByCustomOrderSync(): List<RadioStation>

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

    // Reassign every station using oldGenre to newGenre. Used to rename a genre,
    // or to delete one by moving its stations to "Other".
    @Query("UPDATE radio_stations SET genre = :newGenre WHERE genre = :oldGenre")
    suspend fun renameGenre(oldGenre: String, newGenre: String)

    @Transaction
    suspend fun renameGenres(genres: Collection<String>, newGenre: String) = genres.forEach { renameGenre(it, newGenre) }

    // Get all stations synchronously for search filtering
    @Query("SELECT * FROM radio_stations ORDER BY isLiked DESC, isPreset DESC, addedTimestamp ASC")
    suspend fun getAllStationsSync(): List<RadioStation>

    @Query("SELECT * FROM radio_stations WHERE id = :id")
    suspend fun getStationById(id: Long): RadioStation?

    @Query("SELECT * FROM radio_stations WHERE id IN (:ids)")
    fun observeStationsByIds(ids: List<Long>): Flow<List<RadioStation>>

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

    // Old versions of SQLite take 999 values at most
    @Transaction
    suspend fun deleteAll(ids: List<Long>) = ids.chunked(900).forEach { deleteStationsByIds(it) }

    @Query("DELETE FROM radio_stations")
    suspend fun deleteAllStations()

    @Query("UPDATE radio_stations SET isLiked = :liked WHERE id = :id")
    suspend fun setLiked(id: Long, liked: Boolean)

    // Update last played timestamp
    @Query("UPDATE radio_stations SET lastPlayedAt = :timestamp WHERE id = :id")
    suspend fun updateLastPlayedAt(id: Long, timestamp: Long)

    @Query("UPDATE radio_stations SET lastPlayedAt = 0 WHERE lastPlayedAt != 0")
    suspend fun forgetLastPlayed()

    // ==================== RadioBrowser Integration ====================

    // Get station by RadioBrowser UUID (for deduplication)
    @Query("SELECT * FROM radio_stations WHERE radioBrowserUuid = :uuid LIMIT 1")
    suspend fun getStationByRadioBrowserUuid(uuid: String): RadioStation?

    // Check if a RadioBrowser station is already saved
    @Query("SELECT COUNT(*) FROM radio_stations WHERE radioBrowserUuid = :uuid")
    suspend fun countByRadioBrowserUuid(uuid: String): Int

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
     * A station that was there before keeps its id: the player, a recording and the schedules know it by that.
     *
     * @return how many were added
     */
    @Transaction
    suspend fun importStations(stations: List<RadioStation>, replaceExisting: Boolean): Int {
        require(stations.isNotEmpty()) { "Nothing to import" }
        val before = if (replaceExisting) getAllStationsSync() else emptyList()
        if (replaceExisting) deleteAllStations()
        val added = withKnownIds(stationsToAdd(stations, getAllStreamUrls(), withNames = replaceExisting), before)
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

    /** What tells which stations were played, and when. */
    @Transaction
    suspend fun forgetPlayed() {
        clearBrowseHistory()
        forgetLastPlayed()
    }
}

/**
 * The stations whose address is not in the library, and that are not earlier in the list. A library can have an address twice, for example
 * directly and over Tor. [withNames] also keeps those that only have another name: the list takes the place of such a library.
 */
internal fun stationsToAdd(stations: List<RadioStation>, existingUrls: Collection<String>, withNames: Boolean = false): List<RadioStation> {
    val existing = existingUrls.toHashSet()
    val known = HashSet<Any>()
    return stations.filter { it.streamUrl !in existing && known.add(listOf(it.streamUrl, it.way(), if (withNames) it.name else "")) }
}

/** What decides how the address is reached. */
private fun RadioStation.way(): List<Any> {
    val chosen = if (useProxy) getProxyTypeEnum() else ProxyType.NONE
    val type = StreamRouter.pinToNetwork(chosen, ProxySettings(), streamUrl).first
    // A file can have another host or port for Tor than the library, which means nothing.
    return if (type == ProxyType.CUSTOM) listOf(type, proxyHost, proxyPort, customProxyProtocol) else listOf(type)
}

/** [stations] with the ids that they had in the library [before]. A schedule of a Tor station must not get the direct one of the same address. */
private fun withKnownIds(stations: List<RadioStation>, before: List<RadioStation>): List<RadioStation> {
    val left = before.groupByTo(HashMap()) { it.streamUrl }
    val single = left.filterValues { it.size == 1 }.keys.toSet()
    val ids = arrayOfNulls<Long>(stations.size)
    for (isSame in listOf<(RadioStation, RadioStation) -> Boolean>(
        { old, new -> old.name == new.name && old.way() == new.way() },
        { old, new -> old.way() == new.way() },
        { old, _ -> old.streamUrl in single }
    )) stations.forEachIndexed { i, new ->
        val same = left[new.streamUrl].orEmpty()
        if (ids[i] == null) same.firstOrNull { isSame(it, new) }?.let {
            ids[i] = it.id
            left[new.streamUrl] = (same - it).toMutableList()
        }
    }
    return stations.mapIndexed { i, station -> station.copy(id = ids[i] ?: station.id) }
}
