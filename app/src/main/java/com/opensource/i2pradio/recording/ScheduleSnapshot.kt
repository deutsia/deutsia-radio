package com.opensource.i2pradio.recording

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamRouter
import org.json.JSONObject

/** All that is needed to run a schedule without the library. Holds a readable proxy login. */
data class ScheduleSnapshot(
    val scheduleId: Long,
    val stationId: Long,
    val stationName: String,
    val station: StationRoute,
    val hlsHint: Boolean,
    val codecHint: String,
    val timing: ScheduleTiming
) {
    fun toSource() = RecordingSource(stationId, station, hlsHint, codecHint)

    // The generated version would print the name of the station.
    override fun toString() = "ScheduleSnapshot($scheduleId, $station)"

    internal fun toJson(): String = JSONObject()
        .put("scheduleId", scheduleId)
        .put("stationId", stationId)
        .put("stationName", stationName)
        .put("url", station.url)
        .put("proxyType", station.type.name)
        .put("proxyHost", station.proxy.host)
        .put("proxyPort", station.proxy.port)
        .put("proxyProtocol", station.proxy.protocol)
        .put("proxyUsername", station.proxy.username)
        .put("proxyPassword", station.proxy.password)
        .put("proxyAuthType", station.proxy.authType)
        .put("proxyTimeout", station.proxy.connectionTimeoutSeconds)
        .put("hlsHint", hlsHint)
        .put("codecHint", codecHint)
        .put("weekdays", timing.weekdays)
        .put("epochDay", timing.epochDay)
        .put("startMinute", timing.startMinute)
        .put("endMinute", timing.endMinute)
        .put("timeZone", timing.timeZone)
        .toString()

    companion object {
        /** @param password the station's proxy password, decrypted */
        fun of(schedule: ScheduledRecording, station: RadioStation, password: String): ScheduleSnapshot {
            // As for playback, see PlayIntentFactory
            val (type, proxy) = StreamRouter.pinToNetwork(
                station.getProxyTypeEnum(),
                ProxySettings(
                    host = if (station.useProxy) station.proxyHost else "",
                    port = station.proxyPort,
                    protocol = station.customProxyProtocol,
                    username = station.proxyUsername,
                    password = password,
                    authType = station.proxyAuthType,
                    connectionTimeoutSeconds = station.proxyConnectionTimeout
                ),
                station.streamUrl
            )
            return ScheduleSnapshot(
                scheduleId = schedule.id,
                stationId = station.id,
                stationName = station.name,
                station = StationRoute(station.streamUrl, type, proxy),
                hlsHint = station.hlsHint,
                codecHint = station.codecHint,
                timing = schedule.timing
            )
        }

        /**
         * Nothing is replaced by a default: without its proxy type a Tor station would
         * look like one to connect to directly.
         * @throws Exception if anything is missing or unknown
         */
        internal fun fromJson(json: String): ScheduleSnapshot = JSONObject(json).run {
            ScheduleSnapshot(
                scheduleId = getLong("scheduleId"),
                stationId = getLong("stationId"),
                stationName = getString("stationName"),
                station = StationRoute(
                    getString("url"),
                    ProxyType.valueOf(getString("proxyType")),
                    ProxySettings(
                        host = getString("proxyHost"),
                        port = getInt("proxyPort"),
                        protocol = getString("proxyProtocol"),
                        username = getString("proxyUsername"),
                        password = getString("proxyPassword"),
                        authType = getString("proxyAuthType"),
                        connectionTimeoutSeconds = getInt("proxyTimeout")
                    )
                ),
                hlsHint = getBoolean("hlsHint"),
                codecHint = getString("codecHint"),
                timing = ScheduleTiming(
                    weekdays = getInt("weekdays"),
                    epochDay = getLong("epochDay"),
                    startMinute = getInt("startMinute"),
                    endMinute = getInt("endMinute"),
                    timeZone = getString("timeZone")
                )
            )
        }
    }
}
