package com.opensource.i2pradio.data.radioregistry

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.StationSource
import com.opensource.i2pradio.data.StationTexts
import org.json.JSONObject

/**
 * Data class representing a radio station from the Radio Registry API.
 * Maps to the JSON response structure from api.deutsia.com
 *
 * The Radio Registry API provides privacy-focused Tor and I2P radio stations.
 */
data class RadioRegistryStation(
    val id: String,
    val name: String,
    val streamUrl: String,
    val homepage: String?,
    val faviconUrl: String?,
    val genre: String?,
    val codec: String?,
    val bitrate: Int?,
    val language: String?,
    val network: String,  // "tor" or "i2p"
    val country: String?,
    val countryCode: String?,
    val isOnline: Boolean,
    val lastCheckTime: String?,
    val status: String,  // "approved", "pending", "rejected"
    val checkCount: Int,
    val checkOkCount: Int,
    val submittedAt: String?,
    val createdAt: String?,
    val updatedAt: String?
) {
    companion object {
        /**
         * Parse a RadioRegistryStation from a JSONObject
         */
        fun fromJson(json: JSONObject): RadioRegistryStation {
            // A null of the server would be read as the word "null".
            fun text(name: String) = if (json.isNull(name)) null else StationTexts.name(json.optString(name)).takeIf { it.isNotEmpty() }
            fun address(name: String) = if (json.isNull(name)) null else StationTexts.addressOrNull(json.optString(name))?.takeIf { it.isNotEmpty() }
            return RadioRegistryStation(
                id = StationTexts.name(json.optString("id", "")),
                name = StationTexts.name(json.optString("name", "").trim()),
                streamUrl = address("streamUrl").orEmpty(),
                homepage = address("homepage"),
                faviconUrl = address("faviconUrl"),
                genre = text("genre"),
                codec = text("codec"),
                bitrate = json.optInt("bitrate", 0).takeIf { it > 0 },
                language = text("language"),
                network = json.optString("network", ""),
                country = text("country"),
                countryCode = text("countryCode"),
                isOnline = json.optBoolean("lastCheckOk", false),
                lastCheckTime = text("lastCheckTime"),
                status = json.optString("status", "approved"),
                checkCount = json.optInt("checkCount", 0),
                checkOkCount = json.optInt("checkOkCount", 0),
                submittedAt = text("submittedAt"),
                createdAt = text("createdAt"),
                updatedAt = text("updatedAt")
            )
        }
    }

    /**
     * Check if this station uses Tor
     */
    val isTorStation: Boolean
        get() = network.equals("tor", ignoreCase = true) || streamUrl.contains(".onion")

    /**
     * Check if this station uses I2P
     */
    val isI2pStation: Boolean
        get() = network.equals("i2p", ignoreCase = true) || streamUrl.contains(".i2p")

    /**
     * Get the appropriate proxy type for this station
     */
    fun getProxyType(): ProxyType {
        return when {
            isTorStation -> ProxyType.TOR
            isI2pStation -> ProxyType.I2P
            else -> ProxyType.NONE
        }
    }

    /**
     * Get the primary genre (without network indicator).
     * Strips network tags (I2P, Tor) from the genre string since the API
     * may include them as a prefix (e.g., "I2P,Electronic").
     */
    fun getPrimaryGenre(): String {
        val genreText = genre ?: return "Other"
        val networkTags = setOf("i2p", "tor")
        val parts = genreText.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.lowercase() !in networkTags }
        return parts.firstOrNull() ?: "Other"
    }

    /**
     * Convert to the app's RadioStation model for playback
     */
    fun toRadioStation(): RadioStation {
        val proxyType = getProxyType()
        val defaultPort = proxyType.getDefaultPort()
        val defaultHost = proxyType.getDefaultHost()

        return RadioStation(
            id = 0,  // Will be assigned by Room if saved
            name = name,
            streamUrl = streamUrl,
            proxyHost = defaultHost,
            proxyPort = defaultPort,
            useProxy = proxyType != ProxyType.NONE,
            proxyType = proxyType.name,
            genre = getPrimaryGenre(),
            coverArtUri = faviconUrl,
            isPreset = false,
            isLiked = false,
            source = StationSource.RADIOBROWSER.name,  // Reusing this source type
            radioBrowserUuid = "registry_$id",  // Prefix to distinguish from RadioBrowser UUIDs
            bitrate = bitrate ?: 0,
            codec = codec ?: "",
            country = country ?: "",
            countryCode = countryCode ?: "",
            homepage = homepage ?: ""
        )
    }
}

/**
 * Response wrapper for station list endpoint
 */
data class StationListResponse(
    val stations: List<RadioRegistryStation>,
    val total: Int,
    val online: Int,
    /** As it came, to be kept. */
    val body: String = ""
) {
    companion object {
        fun fromJson(json: JSONObject): StationListResponse {
            val stationsArray = json.optJSONArray("stations") ?: org.json.JSONArray()
            val stations = mutableListOf<RadioRegistryStation>()

            for (i in 0 until stationsArray.length()) {
                try {
                    val station = RadioRegistryStation.fromJson(stationsArray.getJSONObject(i))
                    if (station.name.isNotEmpty() && station.streamUrl.isNotEmpty()) {
                        stations.add(station)
                    }
                } catch (e: Exception) {
                    // Skip malformed entries
                }
            }

            return StationListResponse(
                stations = stations,
                total = json.optInt("total", stations.size),
                online = json.optInt("online", stations.count { it.isOnline }),
                body = json.toString()
            )
        }
    }
}

/**
 * Response wrapper for stats endpoint
 */
data class StatsResponse(
    val totalStations: Int,
    val onlineStations: Int,
    val torStations: Int,
    val i2pStations: Int,
    val pendingSubmissions: Int,
    val lastHealthCheck: String?
) {
    companion object {
        fun fromJson(json: JSONObject): StatsResponse {
            return StatsResponse(
                totalStations = json.optInt("total_stations", 0),
                onlineStations = json.optInt("online_stations", 0),
                torStations = json.optInt("tor_stations", 0),
                i2pStations = json.optInt("i2p_stations", 0),
                pendingSubmissions = json.optInt("pending_submissions", 0),
                lastHealthCheck = json.optString("last_health_check", "").takeIf { it.isNotEmpty() }
            )
        }
    }
}

/**
 * Result wrapper for Radio Registry API calls
 */
sealed class RadioRegistryResult<out T> {
    data class Success<T>(val data: T) : RadioRegistryResult<T>()
    data class Error(val message: String, val exception: Exception? = null) : RadioRegistryResult<Nothing>()
    data object Loading : RadioRegistryResult<Nothing>()
}
