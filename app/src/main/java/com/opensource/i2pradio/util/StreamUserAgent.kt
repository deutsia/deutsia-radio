package com.opensource.i2pradio.util

/**
 * User-Agent sent to audio stream servers: playlist resolution, playback,
 * recording and Android Auto. Kept in one place so every code path that
 * talks to a stream host identifies itself the same way.
 *
 * It is the name of the app, so that a station can refuse it. Do NOT change it
 * to get around that, see [com.opensource.i2pradio.playback.NoThirdPartyApps].
 */
object StreamUserAgent {
    const val VALUE = "DeutsiaRadio/1.0"
}
