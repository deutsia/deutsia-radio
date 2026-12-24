package com.opensource.i2pradio.data.radiobrowser

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation

/**
 * This catalog station with what the user's library knows about it: its id, so
 * that next and previous work, its like state and its proxy.
 *
 * A saved station without a proxy never removes the Tor or I2P proxy that the
 * catalog asks for.
 */
internal fun RadioStation.withLibraryState(saved: RadioStation?): RadioStation {
    if (saved == null) return this
    val known = copy(id = saved.id, isLiked = saved.isLiked)
    if (saved.getProxyTypeEnum() == ProxyType.NONE) return known
    return known.copy(
        useProxy = saved.useProxy,
        proxyType = saved.proxyType,
        proxyHost = saved.proxyHost,
        proxyPort = saved.proxyPort,
        customProxyProtocol = saved.customProxyProtocol,
        proxyUsername = saved.proxyUsername,
        proxyPassword = saved.proxyPassword,
        proxyAuthType = saved.proxyAuthType,
        proxyDnsResolution = saved.proxyDnsResolution,
        proxyConnectionTimeout = saved.proxyConnectionTimeout,
        proxyBypassLocalAddresses = saved.proxyBypassLocalAddresses
    )
}
