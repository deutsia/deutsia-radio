package com.opensource.i2pradio.ui.library

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyAuthType
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamRouter

/** The fields that can be wrong, from the top of the page to its end. */
enum class FormField { COVER, NAME, ADDRESS, HOST, PORT, PASSWORD, TIMEOUT }

/** What the page for a station holds. It knows neither the screen nor the library. */
data class StationForm(
    /** 0 for a new one. */
    val id: Long = 0,
    val name: String = "",
    val address: String = "",
    val genre: String = "",
    val cover: String = "",
    /** What the user has chosen. Null: the address decides. */
    val chosen: ProxyType? = null,
    val host: String = "",
    val port: String = "",
    val protocol: ProxyProtocol = ProxyProtocol.HTTP,
    val user: String = "",
    /** Null until it was read from the station, which keeps it then. */
    val password: String? = null,
    val auth: ProxyAuthType = ProxyAuthType.NONE,
    val timeout: String = "30",
    /** Before anything was changed. */
    val wasAddress: String = address,
    val wasCover: String = cover,
    val wasHidden: Boolean = true,
    /** The station's own proxy before anything was changed, with the password as it is stored. */
    val wasProxy: ProxySettings? = null
) {
    val isNew get() = id == 0L

    /** The network that the address belongs to, or NONE for an ordinary one. */
    val ofAddress: ProxyType get() = StreamRouter.pinToNetwork(ProxyType.NONE, ProxySettings(), address.trim()).first
    val way: ProxyType get() = chosen ?: ofAddress

    /** Tor cannot open an .i2p address, nor I2P an .onion one. */
    val cannotOpen: Boolean
        get() = ofAddress != ProxyType.NONE && ofAddress != way && (way == ProxyType.TOR || way == ProxyType.I2P)

    /** Whether the cover may only be loaded as one of a Tor or I2P station. Nothing is asked for directly while that is open. */
    val hidesCover: Boolean
        get() = wasHidden || address.trim() != wasAddress.trim() || StreamRouter.isHiddenServiceStation(way, address)

    /**
     * As it is while the page is open. A proxy is only used when nothing about it was changed: its
     * address may be half typed. Otherwise the cover waits for Tor, or until the station is saved.
     */
    val logoOwner: LogoOwner
        get() {
            val own = wasProxy?.takeIf { way == ProxyType.CUSTOM && address.trim() == wasAddress.trim() && typedProxy() == it.copy(password = "") }
            return LogoOwner(hidesCover || (own == null && (wasProxy != null || way == ProxyType.CUSTOM)), own)
        }

    private fun typedProxy() = ProxySettings(
        host.trim(), port.trim().toIntOrNull() ?: 0, protocol.name, user.trim(), "", auth.name, timeout.trim().toIntOrNull()?.takeIf { it > 0 } ?: 30
    )

    /** The proxy of one network means nothing to another. */
    fun choose(type: ProxyType?): StationForm {
        if (type == chosen) return this
        val next = copy(chosen = type)
        if (next.way == way && type != null) return next
        return when (next.way) {
            ProxyType.CUSTOM -> next.copy(host = "", port = ProxyType.CUSTOM.getDefaultPort().toString())
            else -> next.withUsualProxy()
        }
    }

    fun withAddress(address: String): StationForm {
        val next = copy(address = address)
        return if (next.way != way) next.withUsualProxy() else next
    }

    private fun withUsualProxy() = copy(
        host = way.getDefaultHost(), port = if (way == ProxyType.NONE) "" else way.getDefaultPort().toString()
    )

    /** Whether the station is reached as [other] says, with the same login. */
    fun connectsLike(other: StationForm): Boolean =
        address.trim() == other.address.trim() && chosen == other.chosen && typedProxy() == other.typedProxy() && password == other.password

    /** What has to be corrected, with the text that says so. [torOfApp] is Tor by InviZible, which needs no address. */
    fun errors(torOfApp: Boolean): Map<FormField, Int> = buildMap {
        if (name.isBlank()) put(FormField.NAME, R.string.edit_name_missing)
        val scheme = address.trim().substringBefore("://", "").lowercase()
        if (address.isBlank()) put(FormField.ADDRESS, R.string.edit_address_missing)
        // Other schemes that were saved before are left alone.
        else if (scheme.isEmpty() || address.trim().substringAfter("://").isBlank()) put(FormField.ADDRESS, R.string.edit_address_invalid)
        if (asksForProxy(torOfApp)) {
            if (host.isBlank()) put(FormField.HOST, R.string.error_proxy_host_required)
            if ((port.trim().toIntOrNull() ?: 0) !in 1..65535) put(FormField.PORT, R.string.error_proxy_port_invalid)
        }
        if (way == ProxyType.CUSTOM && seconds() !in 1..ProxySettings.MAX_TIMEOUT_SECONDS) put(FormField.TIMEOUT, R.string.conn_timeout_invalid)
    }

    private fun seconds() = if (timeout.isBlank()) 30 else timeout.trim().toIntOrNull() ?: 0

    /** Whether host and port are asked for. */
    fun asksForProxy(torOfApp: Boolean) = way != ProxyType.NONE && !(way == ProxyType.TOR && torOfApp)

    /** [station] with what stands here, or a new one. Its password is not in it, see [password]. */
    fun applyTo(station: RadioStation?, torOfApp: Boolean): RadioStation {
        val url = address.trim()
        val custom = way == ProxyType.CUSTOM
        val base = station ?: RadioStation(id = id, name = name, streamUrl = url)
        var host = if (way == ProxyType.NONE) "" else host.trim()
        var port = port.trim().toIntOrNull() ?: way.getDefaultPort()
        if (way == ProxyType.TOR && (torOfApp || StreamRouter.isI2PPreset(host, port))) {
            // Not asked for, so the station keeps what it had, for the time without InviZible.
            val saved = station?.takeIf {
                it.getProxyTypeEnum() == ProxyType.TOR && it.proxyHost.isNotBlank() && it.proxyPort in 1..65535 &&
                    !StreamRouter.isI2PPreset(it.proxyHost, it.proxyPort)
            }
            host = saved?.proxyHost ?: ProxyType.TOR.getDefaultHost()
            port = saved?.proxyPort ?: ProxyType.TOR.getDefaultPort()
        }
        // The address decides again whenever it is changed. A proxy that was typed in is a choice of its own.
        val byAddress = chosen == null && (
            !asksForProxy(torOfApp) || this.host.trim() == way.getDefaultHost() && this.port.trim() == way.getDefaultPort().toString()
        )
        if (byAddress) {
            host = ""
            port = 0
        }
        val sameStream = station?.streamUrl == url
        return base.copy(
            name = name.trim(), streamUrl = url, genre = genre.trim().ifEmpty { OTHER }, coverArtUri = cover.trim().ifEmpty { null },
            useProxy = !byAddress, proxyType = (if (byAddress) ProxyType.NONE else way).name, proxyHost = host, proxyPort = port,
            // These describe the stream itself, so another address voids them.
            hlsHint = sameStream && base.hlsHint, codecHint = if (sameStream) base.codecHint else "",
            bitrate = if (sameStream) base.bitrate else 0, codec = if (sameStream) base.codec else "",
            customProxyProtocol = if (custom) protocol.name else ProxyProtocol.HTTP.name,
            proxyUsername = if (custom) user.trim() else "",
            proxyAuthType = if (custom) auth.name else ProxyAuthType.NONE.name,
            proxyConnectionTimeout = if (custom) timeout.trim().toIntOrNull()?.takeIf { it > 0 } ?: 30 else 30
        )
    }

    /** For the saved state of the screen, which is written to the disk: without the password. */
    fun saved(): ArrayList<String> = arrayListOf(
        id.toString(), name, address, genre, cover, chosen?.name.orEmpty(), host, port, protocol.name, user, auth.name, timeout,
        wasAddress, (wasHidden || wasProxy != null).toString(), wasCover
    )

    override fun toString() = "StationForm($id)"

    companion object {
        /** [password] is null if it can't be read now. It then stays as it is. */
        fun of(station: RadioStation, password: String?): StationForm {
            val type = station.getProxyTypeEnum().takeIf { it != ProxyType.NONE }
            val form = StationForm(
                id = station.id, name = station.name, address = station.streamUrl, genre = station.genre.takeIf { it != OTHER }.orEmpty(),
                cover = station.coverArtUri.orEmpty(), chosen = type, protocol = station.getCustomProxyProtocolEnum(),
                user = station.proxyUsername, password = password, auth = station.getProxyAuthTypeEnum(),
                timeout = station.getEffectiveConnectionTimeout().toString(), wasHidden = station.isHiddenService(), wasProxy = station.logoOwner().proxy
            )
            // Without a type of its own the station may have the address of a proxy that it does not use.
            return if (type == null) form.withUsualProxy() else form.copy(host = station.proxyHost, port = station.proxyPort.toString())
        }

        fun restored(saved: List<String>): StationForm? = runCatching {
            StationForm(
                saved[0].toLong(), saved[1], saved[2], saved[3], saved[4], saved[5].ifEmpty { null }?.let(ProxyType::valueOf), saved[6], saved[7],
                ProxyProtocol.valueOf(saved[8]), saved[9], null, ProxyAuthType.valueOf(saved[10]), saved[11], saved[12], saved[14], saved[13].toBoolean()
            )
        }.getOrNull()
    }
}
