package com.opensource.i2pradio.ui.connection

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyAuthType
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.net.ProxySettings

enum class ProxyField { HOST, PORT, TIMEOUT }

/** The proxy as it is typed. It knows neither the screen nor what is stored. */
data class ProxyForm(
    val protocol: ProxyProtocol = ProxyProtocol.HTTP,
    val host: String = "",
    val port: String = "8080",
    val user: String = "",
    val password: String = "",
    val auth: ProxyAuthType = ProxyAuthType.NONE,
    val timeout: String = "30"
) {
    /** What has to be corrected, with the text that says so. */
    fun errors(): Map<ProxyField, Int> = buildMap {
        if (host.isBlank()) put(ProxyField.HOST, R.string.error_proxy_host_required)
        if ((port.trim().toIntOrNull() ?: 0) !in 1..65535) put(ProxyField.PORT, R.string.error_proxy_port_invalid)
        if (seconds() !in 1..3600) put(ProxyField.TIMEOUT, R.string.conn_timeout_invalid)
    }

    private fun seconds() = if (timeout.isBlank()) 30 else timeout.trim().toIntOrNull() ?: 0

    /** Only without [errors]. */
    fun settings() = ProxySettings(host.trim(), port.trim().toInt(), protocol.name, user, password, auth.name, seconds())

    // The generated version would print the login.
    override fun toString() = "ProxyForm($protocol)"

    companion object {
        /** Nothing stored has a protocol that nobody chose. */
        fun of(proxy: ProxySettings) = if (proxy.host.isBlank()) ProxyForm() else ProxyForm(
            ProxyProtocol.fromString(proxy.protocol), proxy.host, proxy.port.toString(), proxy.username, proxy.password,
            ProxyAuthType.fromString(proxy.authType), proxy.connectionTimeoutSeconds.takeIf { it > 0 }?.toString() ?: "30"
        )
    }
}

/** What a proxy without a host is stored as. */
val NO_PROXY = ProxySettings(port = 8080, connectionTimeoutSeconds = 30)
