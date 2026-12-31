package com.opensource.i2pradio.util

import android.util.Log
import android.util.Xml
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves playlist pointer URLs (.pls / .m3u / .asx / .xspf) into direct stream URLs.
 *
 * URL resolution is kept strictly separate from format/codec detection:
 * this class only answers the question "where is the real stream?". It does
 * NOT decide the ExoPlayer source type - that happens downstream using
 * additional signals (codec hint, hls hint, URL extension, content-type).
 *
 * Resolution is bounded by MAX_DEPTH so chained pointers (.pls -> .m3u ->
 * stream) work, but we abort before infinite recursion. Every request goes through
 * the OkHttpClient of the caller, and so over the route of the station.
 *
 * No address and no text of an exception goes to the log: both can name a station.
 */
object PlaylistResolver {

    private const val TAG = "PlaylistResolver"

    /** Maximum chained pointer resolutions (pls -> m3u -> stream is 2 hops). */
    const val MAX_DEPTH: Int = 2

    private const val MAX_PLAYLIST_BYTES = 256 * 1024L

    /** Enough to tell a playlist from a stream. */
    private const val START_BYTES = 512L

    // In-memory cache of successful resolutions. Avoids the extra HTTP
    // round-trip on repeat plays / station switches during the same session.
    // Cache lives for the process lifetime with a per-entry TTL so pointer
    // files that rotate their target URL aren't pinned forever. An old entry
    // only stands in when the pointer can't be read. Failures are
    // NEVER cached - a transient network blip shouldn't pin a dead station.
    //
    // Safety: we only store public URLs (the pointer input and the stream it
    // resolved to) plus the hlsDetected flag. No proxy / auth / credential
    // state. The proxy transport used to reach these URLs is determined at
    // each play time - this cache does NOT bypass the proxy pipeline.
    private const val CACHE_TTL_MS = 60L * 60L * 1000L  // 1 hour
    private const val CACHE_MAX_ENTRIES = 256

    private data class CacheEntry(
        val resolvedUrl: String,
        val hlsDetected: Boolean,
        val expiresAt: Long
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    /**
     * Result of a resolution attempt.
     *
     * - [Resolved]: returned URL is a direct stream (possibly same as input
     *   if no resolution was needed). [hlsDetected] is true when the probe
     *   saw HLS content (either via Content-Type or body signature), even
     *   if the URL extension suggested otherwise. Callers should OR this
     *   with any catalog hlsHint when picking the media source.
     * - [Failed]: URL was a pointer but couldn't be parsed / fetched, or an
     *   ordinary address that was only looked at. [Failed.status] is an error of
     *   the server, [Failed.isUnreachable] says that there was no answer.
     */
    sealed class Result {
        data class Resolved(
            val url: String,
            val hlsDetected: Boolean = false
        ) : Result()
        data class Failed(val reason: String, val status: Int? = null, val isUnreachable: Boolean = false) : Result()
    }

    /**
     * Resolve a URL that may be a playlist pointer into a direct stream URL.
     *
     * This performs blocking I/O and MUST be called from a worker thread.
     *
     * @param originalUrl URL as provided by the station source (may already
     *                    be a direct stream).
     * @param httpClient  Has the route of the station, and says how long to wait.
     * @param mayFetch    Asked before a URL found inside a playlist is fetched.
     *                    False means it needs a different route than
     *                    [httpClient] provides (e.g. a .onion stream listed in
     *                    a clearnet playlist): it is then returned as the
     *                    result without being contacted.
     * @return [Result.Resolved] with the final direct URL, or [Result.Failed]
     *         if resolution failed.
     */
    fun resolve(
        originalUrl: String,
        httpClient: OkHttpClient,
        mayFetch: (String) -> Boolean
    ): Result {
        cacheLookup(originalUrl)?.let { cached ->
            Log.d(TAG, "Resolver cache hit")
            return Result.Resolved(cached.resolvedUrl, cached.hlsDetected)
        }
        val result = resolveInternal(originalUrl, httpClient, mayFetch, depth = 0)
        if (result is Result.Resolved) {
            cachePut(originalUrl, result.url, result.hlsDetected)
            return result
        }
        // The server of the playlist may be down while the stream is not.
        return cache[originalUrl]?.let { Result.Resolved(it.resolvedUrl, it.hlsDetected) } ?: result
    }

    /**
     * Whether the caller can skip resolution entirely because authoritative
     * catalog signals (Radio Browser's hls flag / codec field) already tell
     * us the stream shape. This is purely an optimisation: when we know the
     * content is HLS, ExoPlayer's HLS media source will follow any chained
     * manifests itself; when we know the content is a direct audio codec,
     * there's nothing to resolve.
     *
     * Returns false for URLs with an explicit pointer extension (.pls, .m3u,
     * .asx, .xspf, .wax, .wvx) - those always need parsing because the URL
     * itself is not a stream and ExoPlayer can't read them.
     *
     * IMPORTANT: this does NOT affect proxy routing. When the caller skips
     * resolution, ExoPlayer still makes its request through the station's
     * configured proxy. We're only skipping the resolver's probe request.
     */
    fun canSkipWithHints(url: String, hlsHint: Boolean, codecHint: String): Boolean {
        // Never skip resolution for known pointer extensions - they MUST be
        // parsed to get the underlying stream URL, regardless of hints.
        if (extensionHint(url) != PointerFormat.NONE) return false
        if (hlsHint) return true
        return isDirectAudioCodecHint(codecHint)
    }

    /**
     * Whether a Radio Browser codec hint describes a direct audio stream we
     * can hand straight to ExoPlayer's progressive source. Video containers
     * (H.264/HEVC MPEG-TS or MP4) and ambiguous / unknown values return
     * false so we still probe to detect HLS-served-as-something-else.
     */
    private fun isDirectAudioCodecHint(codecHint: String): Boolean {
        if (codecHint.isBlank()) return false
        val upper = codecHint.uppercase()
        if (upper.startsWith("UNKNOWN")) return false
        // Anything with a video codec token needs further inspection - we
        // currently can't tell from the codec alone whether the stream is
        // a plain MPEG-TS or an HLS segment list.
        if (upper.contains("H.264") || upper.contains("H264") ||
            upper.contains("HEVC") || upper.contains("H.265")) {
            return false
        }
        return when (upper.substringBefore(',').trim()) {
            "MP3", "AAC", "AAC+", "OGG", "OPUS", "FLAC", "MP4", "M4A", "WAV" -> true
            else -> false
        }
    }

    /**
     * Where the playlist led to is not answering. The playlist may name another server by now, so
     * it is read again. The known address is only used if that fails.
     */
    fun forget(url: String) {
        cache.computeIfPresent(url) { _, entry -> entry.copy(expiresAt = 0) }
    }

    fun forgetAll() = cache.clear()

    private fun cacheLookup(url: String): CacheEntry? =
        cache[url]?.takeIf { System.currentTimeMillis() <= it.expiresAt }

    private fun cachePut(url: String, resolvedUrl: String, hlsDetected: Boolean) {
        // Bound the cache to avoid unbounded growth across a long-running
        // session. Simple strategy: clear when we hit the ceiling. A proper
        // LRU isn't worth the complexity here - 256 entries is far more than
        // the typical favourites list.
        if (cache.size >= CACHE_MAX_ENTRIES) {
            cache.clear()
        }
        cache[url] = CacheEntry(
            resolvedUrl = resolvedUrl,
            hlsDetected = hlsDetected,
            expiresAt = System.currentTimeMillis() + CACHE_TTL_MS
        )
    }

    private fun resolveInternal(
        url: String,
        httpClient: OkHttpClient,
        mayFetch: (String) -> Boolean,
        depth: Int
    ): Result {
        if (depth > MAX_DEPTH) {
            Log.w(TAG, "Exceeded max resolution depth ($MAX_DEPTH)")
            return Result.Failed("pointer chain too deep")
        }

        // Non-HTTP schemes can't be probed with OkHttp and never serve a
        // playlist pointer in the first place - MMS, RTMP, and friends are
        // always direct transports. Short-circuit before any network work.
        if (url.startsWith("mms://", ignoreCase = true) ||
            url.startsWith("rtmp://", ignoreCase = true) ||
            url.startsWith("rtmps://", ignoreCase = true)) {
            return Result.Resolved(url)
        }

        val extHint = extensionHint(url)
        // If the URL has a clearly-direct extension, short-circuit and skip
        // the network round-trip. Anything ambiguous (extensionless, .php,
        // ?format=pls) falls through to a content-type probe.
        if (extHint == PointerFormat.NONE && !hasAmbiguousExtension(url)) {
            return Result.Resolved(url)
        }

        // For known pointer extensions, no need to probe - just download.
        val formatFromExt = extHint
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", StreamUserAgent.VALUE)
            .header("Accept", "*/*")
            .build()

        val body: String
        val contentType: String
        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.Failed("HTTP ${response.code}", status = response.code)
                }
                contentType = response.header("Content-Type").orEmpty().lowercase()

                // If the server returns an HTML page (common with misconfigured
                // icecast servers whose root URL shows a status page rather
                // than the stream), there's no audio to play. Fail fast with
                // a clear reason instead of feeding HTML to ExoPlayer's
                // extractors, which would just error out a few reconnect
                // attempts later. If the ending names a playlist, the server may
                // have the type wrong here too, as scripts often do.
                if (isHtmlContentType(contentType) &&
                    (extHint == PointerFormat.NONE || isHtml(response.peekBody(START_BYTES).string(), extHint))) {
                    Log.w(TAG, "Server returned HTML - not a stream")
                    return Result.Failed("got HTML (status page?) instead of audio")
                }

                // Direct audio content-type (audio/mpeg, audio/aac, audio/ogg,
                // etc. - NOT the m3u/scpls playlist variants). No need to read
                // the body at all; it's the actual audio stream. Only if the
                // ending names a playlist, the server may have the type wrong.
                if (isDirectAudioContentType(contentType) &&
                    (extHint == PointerFormat.NONE || !isText(response.peekBody(START_BYTES).bytes()))) {
                    return Result.Resolved(url)
                }

                // Nothing names a playlist: it may be a live stream, which would
                // take many seconds to fill the whole limit.
                if (extHint == PointerFormat.NONE && formatFromContentType(contentType) == null) {
                    val start = response.peekBody(START_BYTES).bytes().toString(Charsets.UTF_8)
                    if (start.isNotEmpty() && !start.trimStart().startsWith("#EXTM3U")) return Result.Resolved(url)
                }

                body = readBoundedBody(response)
                    ?: return Result.Failed("empty playlist body")

                // Body-level HLS sniff FIRST: this handles the common case
                // of .pls / .m3u URLs whose servers respond with an HLS
                // playlist directly (e.g. SR's p2_128.pls). The body is
                // authoritative - if it starts with #EXTM3U and has segment
                // / stream directives, it's HLS no matter what the URL
                // extension or Content-Type said.
                if (looksLikeHls(body)) {
                    Log.d(TAG, "HLS body signature - treating as HLS")
                    return Result.Resolved(url, hlsDetected = true)
                }

                val format = formatFromExt.takeUnless { it == PointerFormat.NONE }
                    ?: formatFromContentType(contentType)
                    ?: return Result.Resolved(url)  // Not a recognised pointer

                val parsed = when (format) {
                    PointerFormat.PLS -> parsePls(body)
                    PointerFormat.M3U -> parseM3u(body)
                    PointerFormat.ASX -> parseAsx(body)
                    PointerFormat.XSPF -> parseXspf(body)
                    PointerFormat.NONE -> null
                } ?: return Result.Failed("no entries in ${format.name} playlist")

                val next = absolutise(url, parsed)
                Log.d(TAG, "Resolved ${format.name} pointer (depth=$depth)")
                if (!mayFetch(next)) return Result.Resolved(next)
                return resolveInternal(next, httpClient, mayFetch, depth + 1)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Playlist fetch failed: ${e.javaClass.simpleName}")
            return Result.Failed(e.javaClass.simpleName, isUnreachable = e is IOException)
        }
    }

    /**
     * Whether a Content-Type clearly identifies a direct audio stream (not a
     * playlist pointer or HLS manifest). Covers common shoutcast / icecast /
     * HTTP audio content-types. Deliberately excludes the m3u / mpegurl /
     * x-scpls types - those need body-level sniffing because the same
     * content-types are used for both pointer playlists and HLS manifests.
     */
    private fun isDirectAudioContentType(contentType: String): Boolean {
        val ct = contentType.substringBefore(';').trim()
        // Any audio/* that isn't a playlist container or HLS manifest.
        if (ct.startsWith("audio/") &&
            !ct.contains("mpegurl") &&
            !ct.contains("scpls")) {
            return true
        }
        return ct == "application/ogg"
    }

    /**
     * Whether a Content-Type indicates an HTML document. Used to fail
     * fast on icecast/shoutcast admin pages that sit at the stream URL
     * (the server returns the info page instead of audio bytes when a
     * non-player UA or missing Icy-MetaData header is used).
     */
    private fun isHtmlContentType(contentType: String): Boolean {
        val ct = contentType.substringBefore(';').trim()
        return ct == "text/html" || ct == "application/xhtml+xml"
    }

    /** Of the playlists, ASX and XSPF begin with a bracket too. */
    private fun isHtml(start: String, format: PointerFormat): Boolean {
        val text = start.trimStart { it.isWhitespace() || it == '\uFEFF' }
        return if (format == PointerFormat.ASX || format == PointerFormat.XSPF) HTML_START.containsMatchIn(text) else text.startsWith("<")
    }

    private val HTML_START = Regex("<(!doctype\\s+)?html", RegexOption.IGNORE_CASE)

    // ---------------------------------------------------------------------
    // Format detection
    // ---------------------------------------------------------------------

    private enum class PointerFormat { NONE, PLS, M3U, ASX, XSPF }

    private fun extensionHint(url: String): PointerFormat {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".pls") -> PointerFormat.PLS
            // .m3u8 is HLS, NOT a playlist pointer - leave it alone.
            path.endsWith(".m3u") -> PointerFormat.M3U
            path.endsWith(".asx") ||
                path.endsWith(".wax") ||
                path.endsWith(".wvx") -> PointerFormat.ASX
            path.endsWith(".xspf") -> PointerFormat.XSPF
            else -> PointerFormat.NONE
        }
    }

    /** Whether the address itself says that it is a playlist. All others are only looked at. */
    fun namesPlaylist(url: String) = extensionHint(url) != PointerFormat.NONE

    private fun hasAmbiguousExtension(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val hasQuery = '?' in url
        val lastDot = path.lastIndexOf('.')
        val lastSlash = path.lastIndexOf('/')
        val extIsUnknown = lastDot < 0 || lastDot < lastSlash
        val knownAudio = path.endsWith(".mp3") || path.endsWith(".aac") ||
            path.endsWith(".ogg") || path.endsWith(".opus") ||
            path.endsWith(".flac") || path.endsWith(".m4a") ||
            path.endsWith(".m3u8") || path.endsWith(".mpd") ||
            path.endsWith(".ts") || path.endsWith(".wav")
        // Extensionless, query-heavy (e.g. ?format=pls), or script extensions
        // (.php / .aspx) should be probed via Content-Type.
        return !knownAudio && (extIsUnknown || hasQuery ||
            path.endsWith(".php") || path.endsWith(".aspx"))
    }

    private fun formatFromContentType(contentType: String): PointerFormat? {
        return when {
            contentType.contains("scpls") ||
                contentType.contains("application/pls+xml") -> PointerFormat.PLS
            contentType.contains("mpegurl") -> PointerFormat.M3U
            contentType.contains("video/x-ms-asf") ||
                contentType.contains("video/x-ms-wax") ||
                contentType.contains("video/x-ms-wvx") -> PointerFormat.ASX
            contentType.contains("application/xspf+xml") -> PointerFormat.XSPF
            else -> null
        }
    }

    /** Sound has bytes that no text has. */
    private fun isText(start: ByteArray): Boolean =
        start.isNotEmpty() && start.none { it in 0..8 || it in 14..31 }

    private fun looksLikeHls(body: String): Boolean {
        // Every real HLS playlist has one of these. #EXTINF alone is no proof:
        // a plain .m3u names its stations with it.
        if (!body.trimStart().startsWith("#EXTM3U")) return false
        return body.contains("#EXT-X-STREAM-INF") ||
            body.contains("#EXT-X-TARGETDURATION") ||
            body.contains("#EXT-X-MEDIA-SEQUENCE")
    }

    // ---------------------------------------------------------------------
    // Parsers
    // ---------------------------------------------------------------------

    /**
     * Parse a PLS file. Picks File1= if present, otherwise the first FileN=.
     */
    internal fun parsePls(body: String): String? {
        var firstAny: String? = null
        var file1: String? = null
        body.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (!line.startsWith("File", ignoreCase = true)) return@forEach
            val eq = line.indexOf('=')
            if (eq <= 0) return@forEach
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            if (value.isEmpty()) return@forEach
            if (key.equals("File1", ignoreCase = true)) {
                file1 = value
            }
            if (firstAny == null && key.length > 4 &&
                key.substring(4).all { it.isDigit() }) {
                firstAny = value
            }
        }
        return file1 ?: firstAny
    }

    /**
     * Parse an M3U file (non-HLS). First line that looks like a URL wins.
     * Comment lines (# ...) are skipped.
     */
    internal fun parseM3u(body: String): String? {
        body.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEach
            if (line.startsWith("#")) return@forEach
            if (line.startsWith("http://", ignoreCase = true) ||
                line.startsWith("https://", ignoreCase = true) ||
                line.startsWith("mms://", ignoreCase = true)) {
                return line
            }
        }
        return null
    }

    /**
     * Parse an ASX / WAX / WVX file. Finds the first <Ref href="..."/> inside
     * the first <Entry>, falling back to the first <Ref> anywhere.
     */
    internal fun parseAsx(body: String): String? {
        return parseXmlHrefOrLocation(body, preferredTag = "ref", hrefAttr = "href")
    }

    /**
     * Parse an XSPF file. Finds the first <location> inside <track>.
     */
    internal fun parseXspf(body: String): String? {
        return parseXmlHrefOrLocation(body, preferredTag = "location", hrefAttr = null)
    }

    private fun parseXmlHrefOrLocation(
        body: String,
        preferredTag: String,
        hrefAttr: String?
    ): String? {
        return try {
            val parser = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                setInput(StringReader(body))
            }
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG &&
                    parser.name.equals(preferredTag, ignoreCase = true)) {
                    if (hrefAttr != null) {
                        for (i in 0 until parser.attributeCount) {
                            if (parser.getAttributeName(i).equals(hrefAttr, ignoreCase = true)) {
                                val v = parser.getAttributeValue(i)?.trim()
                                if (!v.isNullOrEmpty()) return v
                            }
                        }
                    } else {
                        val text = parser.nextText()?.trim()
                        if (!text.isNullOrEmpty()) return text
                    }
                }
                event = parser.next()
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "XML parse failed: ${e.javaClass.simpleName}")
            null
        }
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun absolutise(baseUrl: String, resolved: String): String {
        if (resolved.startsWith("http://", ignoreCase = true) ||
            resolved.startsWith("https://", ignoreCase = true) ||
            resolved.startsWith("mms://", ignoreCase = true)) {
            return resolved
        }
        return try {
            java.net.URI(baseUrl).resolve(resolved).toString()
        } catch (e: Exception) {
            resolved
        }
    }

    private fun readBoundedBody(response: Response): String? {
        val body = response.body ?: return null
        val stream = body.byteStream()
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val n = stream.read(buffer)
            if (n <= 0) break
            total += n
            if (total > MAX_PLAYLIST_BYTES) {
                Log.w(TAG, "Playlist exceeded ${MAX_PLAYLIST_BYTES / 1024}KB - truncating")
                out.write(buffer, 0, (buffer.size - (total - MAX_PLAYLIST_BYTES).toInt()).coerceAtLeast(0))
                break
            }
            out.write(buffer, 0, n)
        }
        if (out.size() == 0) return null
        return out.toString(Charsets.UTF_8.name())
    }
}
