package com.opensource.i2pradio.util

import com.opensource.i2pradio.data.ProxyAuthType
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation

/**
 * What an exported station says about its own proxy besides type, host and port.
 * The login itself stays out: the file is not encrypted and is meant to be passed on.
 */
internal class CustomProxyDetails {
    private val values = mutableMapOf<String, String>()

    /** Remembers [value] if [name] is one of [NAMES]. Upper and lower case don't matter. */
    fun read(name: String, value: String?) {
        if (value != null && name.lowercase() in LOWERCASE_NAMES) values[name.lowercase()] = value.trim()
    }

    /** Anything missing, as in files of 1.8.1 and older, or not valid gets its default. */
    fun applyTo(station: RadioStation): RadioStation {
        if (station.getProxyTypeEnum() != ProxyType.CUSTOM) return station
        return station.copy(
            customProxyProtocol = ProxyProtocol.fromString(values[PROTOCOL.lowercase()]).name,
            proxyAuthType = ProxyAuthType.fromString(values[AUTH_TYPE.lowercase()]).name,
            proxyConnectionTimeout = values[TIMEOUT.lowercase()]?.toIntOrNull()
                ?.takeIf { it in 1..MAX_TIMEOUT_SECONDS } ?: DEFAULT_TIMEOUT_SECONDS
        )
    }

    companion object {
        private const val PROTOCOL = "customProxyProtocol"
        private const val AUTH_TYPE = "proxyAuthType"
        private const val TIMEOUT = "proxyConnectionTimeout"
        private const val DEFAULT_TIMEOUT_SECONDS = 30
        private const val MAX_TIMEOUT_SECONDS = 3600

        val NAMES = listOf(PROTOCOL, AUTH_TYPE, TIMEOUT)
        private val LOWERCASE_NAMES = NAMES.map { it.lowercase() }

        /** By name, in the order of [NAMES]. Empty for a station without a custom proxy. */
        fun of(station: RadioStation): Map<String, String> {
            if (!station.useProxy || station.getProxyTypeEnum() != ProxyType.CUSTOM) return emptyMap()
            return linkedMapOf(
                PROTOCOL to station.getCustomProxyProtocolEnum().name,
                AUTH_TYPE to station.getProxyAuthTypeEnum().name,
                TIMEOUT to station.getEffectiveConnectionTimeout().toString()
            )
        }
    }
}
