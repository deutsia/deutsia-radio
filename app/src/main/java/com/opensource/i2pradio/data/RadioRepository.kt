package com.opensource.i2pradio.data

import android.content.Context
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.FirstLogos
import com.opensource.i2pradio.util.OwnPictures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class RadioRepository(private val context: Context) {
    private val library = OpenLibrary(context)
    private val radioDao get() = library.dao

    /** Every station, again after every change. [LibraryView] puts them in order. */
    fun getAllStations(): Flow<List<RadioStation>> = radioDao.getAllStations()

    /** The stations of all these genres get another one, or none of them does. */
    suspend fun renameGenres(genres: Collection<String>, to: String) = withContext(Dispatchers.IO) {
        radioDao.renameGenres(genres, to)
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

    /** The queue for skipping: what the library shows now. */
    suspend fun getQueueStations(view: LibraryView): List<RadioStation> = view.of(getAllStationsSync())

    suspend fun insertStation(station: RadioStation): Long {
        return withContext(Dispatchers.IO) {
            OwnPictures.writePending()
            radioDao.insertStation(station.withShortTexts())
        }
    }

    /** See [RadioDao.importStations]. */
    suspend fun importStations(stations: List<RadioStation>, replaceExisting: Boolean): Int {
        return withContext(Dispatchers.IO) {
            OwnPictures.writePending()
            ScheduleRepository.changingStations(context) { radioDao.importStations(stations, replaceExisting) }
        }
    }

    suspend fun updateStation(station: RadioStation) {
        withContext(Dispatchers.IO) {
            OwnPictures.writePending()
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
            ScheduleRepository.changingStations(context) { radioDao.deleteAll(stationIds) }
        }
    }

    /** Put a deleted station back as it was, at its old place. */
    suspend fun restoreStation(station: RadioStation) {
        withContext(Dispatchers.IO) {
            ScheduleRepository.changingStations(context) { radioDao.insertRow(station) }
        }
    }

    suspend fun getStationById(id: Long): RadioStation? {
        return withContext(Dispatchers.IO) {
            radioDao.getStationById(id)
        }
    }

    /** The station that plays, as the library has it: by its address if it came from a directory and has no id. */
    suspend fun findStation(id: Long, streamUrl: String, uuid: String?): RadioStation? = withContext(Dispatchers.IO) {
        if (id > 0L) radioDao.getStationById(id)
        else uuid?.let { radioDao.getStationByRadioBrowserUuid(it) }?.takeIf { it.streamUrl == streamUrl }
            ?: radioDao.getStationByStreamUrl(streamUrl)
    }

    suspend fun setLiked(stationId: Long, liked: Boolean) {
        withContext(Dispatchers.IO) {
            radioDao.setLiked(stationId, liked)
        }
    }

    suspend fun updateLastPlayedAt(stationId: Long) = PlayHistory.write(context) {
        radioDao.updateLastPlayedAt(stationId, System.currentTimeMillis())
    }

    /** The bundled stations, once. Whoever calls it while they are being written waits for them. */
    suspend fun initializePresetStations(context: Context) = withContext(Dispatchers.IO) {
        presets.withLock {
            if (!PreferencesHelper.arePresetsInitialized(context)) {
                val stations = DefaultStations.getPresetStations(context)
                FirstLogos.begin(context, stations)
                radioDao.insertStations(stations)
                PreferencesHelper.setPresetsInitialized(context, true)
            }
        }
    }

    private companion object {
        val presets = Mutex()
    }
}
