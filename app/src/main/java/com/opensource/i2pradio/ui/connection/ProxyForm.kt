package com.opensource.i2pradio.ui.connection

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyAuthType
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.net.ProxySettings
import java.net.Proxy

enum class ProxyField { HOST, PORT, TIMEOUT }

/** The proxy as it is typed. It knows neither the screen nor what is stored. */
data class ProxyForm(
    val protocol: ProxyProtocol = ProxyProtocol.HTTP,
    val host: String = "",
    val port: String = "8080",
    val user: String = "",
    /** Null if the saved one can't be read now. It then stays as it is. */
    val password: String? = "",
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
    fun settings() = ProxySettings(host.trim(), port.trim().toInt(), protocol.name, user, password.orEmpty(), auth.name, seconds())

    // The generated version would print the login.
    override fun toString() = "ProxyForm($protocol)"

    companion object {
        /** Nothing stored has a protocol that nobody chose. */
        fun of(proxy: ProxySettings, password: String? = proxy.password) = if (proxy.host.isBlank()) ProxyForm() else ProxyForm(
            ProxyProtocol.fromString(proxy.protocol), proxy.host, proxy.port.toString(), proxy.username, password,
            ProxyAuthType.fromString(proxy.authType), proxy.connectionTimeoutSeconds.takeIf { it > 0 }?.toString() ?: "30"
        )
    }
}

/**
 * The ways to log in that can be chosen. A proxy that was saved with NONE and a login always got it
 * as Basic when it asked, and still does, so NONE is shown as that.
 */
val LOGIN_WAYS = listOf(ProxyAuthType.BASIC, ProxyAuthType.DIGEST)
val ProxyAuthType.inEffect get() = if (this == ProxyAuthType.NONE) ProxyAuthType.BASIC else this
val ProxyAuthType.label get() = if (inEffect == ProxyAuthType.DIGEST) R.string.default_auth_digest else R.string.default_auth_basic

/** SOCKS has its own way, and without a login there is nothing to choose. */
fun asksForLoginWay(protocol: ProxyProtocol, user: String, password: String) =
    protocol.toJavaProxyType() == Proxy.Type.HTTP && (user.isNotEmpty() || password.isNotEmpty())

/** What a proxy without a host is stored as. */
val NO_PROXY = ProxySettings(port = 8080, connectionTimeoutSeconds = 30)
