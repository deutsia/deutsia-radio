package com.opensource.i2pradio.data

import android.content.Context
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The last 75 stations that were played from Browse. Only in the library of this phone, and encrypted with it. */
class PlayedRecently(private val context: Context) {
    private val library = OpenLibrary(context)

    suspend fun all(): List<Played> = withContext(Dispatchers.IO) {
        // Earlier versions could write a station twice.
        library.dao.getBrowseHistory().distinctBy { it.radioBrowserUuid }.map { it.played() }
    }

    suspend fun add(station: RadioStation) {
        val uuid = station.radioBrowserUuid
        if (uuid == null || !station.tellsItsNetwork()) return
        PlayHistory.write(context) {
            val dao = library.dao
            // The directory can have another address or name for it by now, so its entry is replaced.
            val known = dao.getBrowseHistory().firstOrNull { it.radioBrowserUuid == uuid }
            dao.insertBrowseHistory(
                BrowseHistory(
                    id = known?.id ?: 0, radioBrowserUuid = uuid, visitedAt = System.currentTimeMillis(), stationName = station.name,
                    streamUrl = station.streamUrl, coverArtUri = station.coverArtUri, country = station.country, genre = station.genre
                )
            )
            if (known == null) dao.deleteOldBrowseHistory()
        }
    }

    suspend fun clear() = PlayHistory.delete { library.dao.clearBrowseHistory() }
}

class Played(val station: RadioStation, val at: Long)

private val RadioStation.addressNetwork get() = StreamRouter.pinToNetwork(ProxyType.NONE, ProxySettings(), streamUrl).first

/**
 * The list keeps only the address. A Tor station whose address does not show that it is one would
 * be played directly from there, so it is not kept.
 */
internal fun RadioStation.tellsItsNetwork() = network == Network.WEB || addressNetwork != ProxyType.NONE

internal fun BrowseHistory.played(): Played {
    val station = RadioStation(
        name = stationName, streamUrl = streamUrl, coverArtUri = coverArtUri, country = country, genre = genre.ifBlank { "Other" },
        source = StationSource.RADIOBROWSER.name, radioBrowserUuid = radioBrowserUuid, addedTimestamp = visitedAt
    )
    val proxy = station.addressNetwork
    return Played(
        if (proxy == ProxyType.NONE) station else station.copy(
            useProxy = true, proxyType = proxy.name, proxyHost = proxy.getDefaultHost(), proxyPort = proxy.getDefaultPort()
        ),
        visitedAt
    )
}
