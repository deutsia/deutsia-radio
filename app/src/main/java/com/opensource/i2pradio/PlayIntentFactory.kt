package com.opensource.i2pradio

import android.content.Context
import android.content.Intent
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamRouter

/**
 * The only place that turns a station into a request for [RadioService], and
 * back into its proxy settings. A request that left out a proxy field would
 * silently fall back to a default and use the wrong proxy, or no login.
 *
 * The intents carry a decrypted password: only for explicit intents to our own
 * service, and never to be logged.
 */
object PlayIntentFactory {

    const val STREAM_URL = "stream_url"
    const val STATION_NAME = "station_name"
    const val COVER_ART_URI = "cover_art_uri"
    const val HLS_HINT = "hls_hint"
    const val CODEC_HINT = "codec_hint"
    /** Only for the colour of the drawn plate, which goes by it. */
    const val RADIO_BROWSER_UUID = "radio_browser_uuid"
    /** The id that the station had before it was deleted and saved again. */
    const val FORMER_ID = "former_station_id"
    /** The address that the station had before it was edited. */
    const val FORMER_URL = "former_stream_url"
    private const val PROXY_TYPE = "proxy_type"
    private const val PROXY_HOST = "proxy_host"
    private const val PROXY_PORT = "proxy_port"
    private const val PROXY_PROTOCOL = "custom_proxy_protocol"
    private const val PROXY_USERNAME = "proxy_username"
    private const val PROXY_PASSWORD = "proxy_password"
    private const val PROXY_AUTH_TYPE = "proxy_auth_type"
    private const val PROXY_TIMEOUT = "proxy_connection_timeout"

    fun play(context: Context, station: RadioStation): Intent =
        build(context, RadioService.ACTION_PLAY, station)

    /** Continue a running recording with [station]. */
    fun switchRecording(context: Context, station: RadioStation): Intent =
        build(context, RadioService.ACTION_SWITCH_RECORDING_STREAM, station)

    /** Tell the service that [station] in the library has new settings, and maybe another address than its [formerUrl]. */
    fun stationEdited(context: Context, station: RadioStation, formerUrl: String? = null): Intent =
        build(context, RadioService.ACTION_STATION_EDITED, station).putExtra(FORMER_URL, formerUrl)

    /** Tell the service that [station], which it may know without an id or by its [former] one, is in the library now. */
    fun stationSaved(context: Context, station: RadioStation, former: Long = 0): Intent =
        build(context, RadioService.ACTION_STATION_SAVED, station).putExtra(FORMER_ID, former)

    private fun build(context: Context, action: String, station: RadioStation): Intent {
        val password = RadioStationPasswordHelper.getDecryptedPassword(context, station)
        return Intent(context, RadioService::class.java).setAction(action).apply {
            extras(station, password).forEach { (key, value) ->
                when (value) {
                    is Int -> putExtra(key, value)
                    is Long -> putExtra(key, value)
                    is Boolean -> putExtra(key, value)
                    else -> putExtra(key, value as String?)
                }
            }
        }
    }

    /** Everything the service needs to know, free of Android types for testing. */
    internal fun extras(station: RadioStation, password: String): Map<String, Any?> = mapOf(
        STREAM_URL to station.streamUrl,
        STATION_NAME to station.name,
        COVER_ART_URI to station.coverArtUri,
        RADIO_BROWSER_UUID to station.radioBrowserUuid,
        HLS_HINT to station.hlsHint,
        CODEC_HINT to station.codecHint,
        RadioService.EXTRA_STATION_ID to station.id,
        PROXY_TYPE to station.getProxyTypeEnum().name,
        PROXY_HOST to if (station.useProxy) station.proxyHost else "",
        PROXY_PORT to station.proxyPort,
        PROXY_PROTOCOL to station.customProxyProtocol,
        PROXY_USERNAME to station.proxyUsername,
        PROXY_PASSWORD to password,
        PROXY_AUTH_TYPE to station.proxyAuthType,
        PROXY_TIMEOUT to station.proxyConnectionTimeout
    )

    /** The station's proxy type and settings, see [StreamRouter.pinToNetwork]. */
    fun routeFrom(intent: Intent, stationUrl: String): Pair<ProxyType, ProxySettings> =
        StreamRouter.pinToNetwork(
            ProxyType.fromString(intent.getStringExtra(PROXY_TYPE)),
            ProxySettings(
                host = intent.getStringExtra(PROXY_HOST) ?: "",
                port = intent.getIntExtra(PROXY_PORT, 4444),
                protocol = intent.getStringExtra(PROXY_PROTOCOL) ?: "HTTP",
                username = intent.getStringExtra(PROXY_USERNAME) ?: "",
                password = intent.getStringExtra(PROXY_PASSWORD) ?: "",
                authType = intent.getStringExtra(PROXY_AUTH_TYPE) ?: "NONE",
                connectionTimeoutSeconds = intent.getIntExtra(PROXY_TIMEOUT, 30)
            ),
            stationUrl
        )
}
