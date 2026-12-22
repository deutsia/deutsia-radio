package com.opensource.i2pradio.util

/**
 * User-Agent sent to audio stream servers: playlist resolution, playback,
 * recording and Android Auto. Kept in one place so every code path that
 * talks to a stream host identifies itself the same way.
 *
 * SomaFM's ice*.somafm.com servers close the TLS connection with no HTTP
 * response when the User-Agent starts with "DeutsiaRadio" (checked with curl:
 * only the User-Agent differed, and "Deutsia/1.0" streamed normally).
 *
 * Keep this honest and app-identifying. Do NOT replace it with another
 * client's User-Agent to work around a block.
 */
object StreamUserAgent {
    const val VALUE = "Deutsia/1.0"
}
