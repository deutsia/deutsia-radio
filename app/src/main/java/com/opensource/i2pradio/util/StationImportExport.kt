package com.opensource.i2pradio.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.google.gson.stream.JsonWriter
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.StationTexts
import com.opensource.i2pradio.data.hasLongAddress
import com.opensource.i2pradio.data.withShortTexts
import com.opensource.i2pradio.net.StreamRouter
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.buffer
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException

/**
 * Utility class for importing and exporting radio stations in various formats.
 * Supports CSV, JSON, M3U, and PLS formats.
 */
object StationImportExport {

    // Cover art above this raw size is made smaller, to prevent runaway export file sizes.
    private const val MAX_INLINE_IMAGE_BYTES = 2 * 1024 * 1024

    // All covers of one file together. It must stay far below the limit for an import.
    private const val MAX_INLINE_COVERS_CHARS = 32 * 1024 * 1024

    // The picker offers every file, also a recording of some hundred MB.
    private const val MAX_IMPORT_BYTES = 64 * 1024 * 1024
    private const val MAX_ERROR_CHARS = 200
    private const val MAX_LINES_OF_RECORD = 20

    /**
     * Supported file formats for import/export
     */
    enum class FileFormat(val extension: String, val mimeType: String, val displayName: String) {
        CSV("csv", "text/csv", "CSV"),
        JSON("json", "application/json", "JSON"),
        M3U("m3u", "audio/x-mpegurl", "M3U Playlist"),
        PLS("pls", "audio/x-scpls", "PLS Playlist")
    }

    /**
     * Result of an import operation
     */
    data class ImportResult(
        val stations: List<RadioStation>,
        val errors: List<String>,
        val format: FileFormat?
    )

    // ==================== EXPORT FUNCTIONS ====================

    /**
     * Export stations to CSV format
     *
     * @return how many pictures are not in it
     */
    fun exportToCsv(context: Context, stations: List<RadioStation>, outputStream: OutputStream): Int {
        val covers = CoverExport()
        outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            // Header row
            writer.write("name,url,proxyType,proxyHost,proxyPort,genre,coverArtUri,isLiked,${CustomProxyDetails.NAMES.joinToString(",")}\n")

            for (station in stations) {
                val proxyType = if (station.useProxy) station.proxyType else "NONE"
                val proxyDetails = CustomProxyDetails.of(station)
                val line = (listOf(
                    escapeCsvField(station.name),
                    escapeCsvField(station.streamUrl),
                    proxyType,
                    escapeCsvField(station.proxyHost),
                    station.proxyPort.toString(),
                    escapeCsvField(station.genre),
                    escapeCsvField(covers.encode(context, station.coverArtUri) ?: ""),
                    if (station.isLiked) "true" else "false"
                ) + CustomProxyDetails.NAMES.map { proxyDetails[it].orEmpty() }).joinToString(",")
                writer.write("$line\n")
            }
        }
        return covers.leftOut
    }

    /**
     * Export stations to JSON format
     *
     * @return how many pictures are not in it
     */
    fun exportToJson(context: Context, stations: List<RadioStation>, outputStream: OutputStream): Int {
        val covers = CoverExport()
        // One by one: all covers together may not fit into memory.
        JsonWriter(outputStream.bufferedWriter(Charsets.UTF_8)).use { writer ->
            writer.setIndent("  ")
            writer.beginObject()
            writer.name("version").value(1)
            writer.name("app").value("deutsia radio")
            writer.name("stations").beginArray()
            for (station in stations) {
                val exportedCover = covers.encode(context, station.coverArtUri)
                writer.beginObject()
                writer.name("name").value(station.name)
                writer.name("streamUrl").value(station.streamUrl)
                writer.name("proxyType").value(if (station.useProxy) station.proxyType else "NONE")
                writer.name("proxyHost").value(station.proxyHost)
                writer.name("proxyPort").value(station.proxyPort)
                writer.name("genre").value(station.genre)
                writer.name("coverArtUri").value(exportedCover?.takeIf { it.isNotEmpty() })
                writer.name("isLiked").value(station.isLiked)
                CustomProxyDetails.of(station).forEach { (name, value) -> writer.name(name).value(value) }
                writer.endObject()
            }
            writer.endArray()
            writer.endObject()
        }
        return covers.leftOut
    }

    /**
     * Export stations to M3U format
     *
     * @return how many pictures are not in it
     */
    fun exportToM3u(context: Context, stations: List<RadioStation>, outputStream: OutputStream): Int {
        val covers = CoverExport()
        outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write("#EXTM3U\n")
            writer.write("# deutsia radio Station Export\n\n")

            for (station in stations) {
                // Extended M3U info: #EXTINF:duration,title
                // For streams, duration is -1 (unknown/live)
                val proxyInfo = if (station.useProxy) {
                    when (ProxyType.fromString(station.proxyType)) {
                        ProxyType.I2P -> " [I2P]"
                        ProxyType.TOR -> " [Tor]"
                        ProxyType.CUSTOM -> " [Custom]"
                        ProxyType.NONE -> ""
                    }
                } else ""

                writer.write("#EXTINF:-1,${StationTexts.name(station.name)}$proxyInfo\n")

                // Add custom attributes as comments for import compatibility
                writer.write("#I2PRADIO:genre=${StationTexts.name(station.genre)}\n")
                if (station.useProxy) {
                    writer.write("#I2PRADIO:proxyType=${station.proxyType}\n")
                    writer.write("#I2PRADIO:proxyHost=${station.proxyHost}\n")
                    writer.write("#I2PRADIO:proxyPort=${station.proxyPort}\n")
                    CustomProxyDetails.of(station).forEach { (name, value) ->
                        writer.write("#I2PRADIO:$name=$value\n")
                    }
                }
                val exportedCover = covers.encode(context, station.coverArtUri)
                if (!exportedCover.isNullOrEmpty()) {
                    writer.write("#I2PRADIO:coverArt=$exportedCover\n")
                }
                if (station.isLiked) {
                    writer.write("#I2PRADIO:liked=true\n")
                }

                writer.write("${station.streamUrl}\n\n")
            }
        }
        return covers.leftOut
    }

    /**
     * Export stations to PLS format
     *
     * @return how many pictures are not in it
     */
    fun exportToPls(context: Context, stations: List<RadioStation>, outputStream: OutputStream): Int {
        val covers = CoverExport()
        outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write("[playlist]\n")
            writer.write("NumberOfEntries=${stations.size}\n\n")

            stations.forEachIndexed { index, station ->
                val num = index + 1
                writer.write("File$num=${station.streamUrl}\n")

                val proxyInfo = if (station.useProxy) {
                    when (ProxyType.fromString(station.proxyType)) {
                        ProxyType.I2P -> " [I2P]"
                        ProxyType.TOR -> " [Tor]"
                        ProxyType.CUSTOM -> " [Custom]"
                        ProxyType.NONE -> ""
                    }
                } else ""
                writer.write("Title$num=${StationTexts.name(station.name)}$proxyInfo\n")
                writer.write("Length$num=-1\n")

                // Add custom attributes as comments
                writer.write("; I2PRADIO:genre=${StationTexts.name(station.genre)}\n")
                if (station.useProxy) {
                    writer.write("; I2PRADIO:proxyType=${station.proxyType}\n")
                    writer.write("; I2PRADIO:proxyHost=${station.proxyHost}\n")
                    writer.write("; I2PRADIO:proxyPort=${station.proxyPort}\n")
                    CustomProxyDetails.of(station).forEach { (name, value) ->
                        writer.write("; I2PRADIO:$name=$value\n")
                    }
                }
                val exportedCover = covers.encode(context, station.coverArtUri)
                if (!exportedCover.isNullOrEmpty()) {
                    writer.write("; I2PRADIO:coverArt=$exportedCover\n")
                }
                if (station.isLiked) {
                    writer.write("; I2PRADIO:liked=true\n")
                }
                writer.write("\n")
            }

            writer.write("Version=2\n")
        }
        return covers.leftOut
    }

    // ==================== IMPORT FUNCTIONS ====================

    /**
     * Import stations from a file, auto-detecting format
     */
    fun importFromUri(context: Context, uri: Uri): ImportResult = try {
        // An error can quote the whole file.
        importFile(context, uri).let { it.copy(errors = it.errors.map { error -> error.take(MAX_ERROR_CHARS) }) }
    } catch (e: OutOfMemoryError) {
        ImportResult(emptyList(), listOf("Could not open file"), null)
    } catch (e: StackOverflowError) {
        // Thousands of brackets in each other
        ImportResult(emptyList(), listOf("Could not open file"), null)
    }

    private fun importFile(context: Context, uri: Uri): ImportResult {
        val content = try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                // Excel puts a mark before the text.
                readAtMost(inputStream, MAX_IMPORT_BYTES)?.let { decode(it).removePrefix("\uFEFF") }
            } ?: return ImportResult(emptyList(), listOf("Could not open file"), null)
        } catch (e: Exception) {
            return ImportResult(emptyList(), listOf("Error reading file: ${e.message}"), null)
        }

        // The name comes first, but it can be wrong.
        val byContent = formatOfContent(content)
        val failed = listOfNotNull(formatOfName(fileName(context, uri) ?: uri.toString()), byContent).distinct().map { format ->
            val errors = mutableListOf<String>()
            val result = when (format) {
                FileFormat.CSV -> importFromCsv(context, content, errors)
                FileFormat.JSON -> importFromJson(context, content, errors)
                FileFormat.M3U -> importFromM3u(context, content, errors)
                FileFormat.PLS -> importFromPls(context, content, errors)
            }
            if (result.stations.isNotEmpty()) return result
            result
        }.firstOrNull()

        if (failed != null) {
            // Only a bare list of addresses is safe to read in another way. Anything else in the
            // file may name a proxy, and its stations would be played directly.
            val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
            return if (lines.isNotEmpty() && lines.all { BARE_ADDRESS.matches(it) }) importFromM3u(context, content, mutableListOf()) else failed
        }

        // Try to extract stations from plain text with URLs
        val textResult = importFromPlainText(context, content, mutableListOf())
        return if (textResult.stations.isNotEmpty()) textResult else ImportResult(emptyList(), listOf("Unknown file format"), null)
    }

    /** @return as it was added, or null if its address is too long */
    private fun MutableList<RadioStation>.addShort(station: RadioStation, entry: String, errors: MutableList<String>): RadioStation? {
        if (station.hasLongAddress) {
            errors.add("$entry: Invalid URL")
            return null
        }
        return station.withShortTexts().also(::add)
    }

    /** Null if there is more. */
    private fun readAtMost(input: InputStream, bytes: Int): ByteArray? {
        val source = input.source().buffer()
        return if (source.request(bytes + 1L)) null else source.readByteArray()
    }

    /** Old Windows players do not write UTF-8. */
    private fun decode(bytes: ByteArray): String = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (e: CharacterCodingException) {
        String(bytes, charset("windows-1252"))
    }

    /** What the file is called. The address that the picker gives often has only a number. */
    private fun fileName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    /** SHOUTcast addresses can end with a semicolon. */
    private val BARE_ADDRESS = Regex("""https?://[^\s,;|]+(/;)?""", RegexOption.IGNORE_CASE)

    private fun isWebAddress(url: String) =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun nameFromAddress(url: String) = url.substringAfterLast("/").substringBefore(".")
        .ifBlank { url.toHttpUrlOrNull()?.host ?: url }

    private fun formatOfName(filename: String): FileFormat? {
        val lowerFilename = filename.lowercase()
        return when {
            lowerFilename.endsWith(".csv") -> FileFormat.CSV
            lowerFilename.endsWith(".json") -> FileFormat.JSON
            lowerFilename.endsWith(".m3u") || lowerFilename.endsWith(".m3u8") -> FileFormat.M3U
            lowerFilename.endsWith(".pls") -> FileFormat.PLS
            else -> null
        }
    }

    /**
     * Detect file format from content
     */
    private fun formatOfContent(content: String): FileFormat? {
        val trimmedContent = content.trim()

        // Note: PLS check must come before JSON check because PLS starts with "[playlist]"
        // which would otherwise match the generic "[" check for JSON arrays
        return when {
            trimmedContent.startsWith("[playlist]", ignoreCase = true) -> FileFormat.PLS
            trimmedContent.startsWith("{") || trimmedContent.startsWith("[") -> FileFormat.JSON
            trimmedContent.startsWith("#EXTM3U") ||
                (trimmedContent.contains("#EXTINF:") && trimmedContent.contains("http")) -> FileFormat.M3U
            trimmedContent.contains("name,url", ignoreCase = true) ||
                trimmedContent.contains("name,stream", ignoreCase = true) ||
                trimmedContent.startsWith("name;url", ignoreCase = true) ||
                trimmedContent.startsWith("name;stream", ignoreCase = true) -> FileFormat.CSV
            else -> null
        }
    }

    /**
     * Import stations from CSV content
     */
    private fun importFromCsv(context: Context, content: String, errors: MutableList<String>): ImportResult {
        val stations = mutableListOf<RadioStation>()
        val firstLine = content.lineSequence().firstOrNull { it.isNotBlank() }

        if (firstLine == null) {
            return ImportResult(emptyList(), listOf("Empty CSV file"), FileFormat.CSV)
        }

        // Parse header to get column indices
        // Excel writes semicolons in many languages. An address can have one too.
        val beforeAddress = firstLine.substringBefore("http").trim('"')
            .ifBlank { firstLine }
        val separator = if (';' in beforeAddress && ',' !in beforeAddress) ';' else ','
        val lines = csvRecords(content, separator)
        val header = parseCsvLine(lines[0], separator)
        var nameIdx = header.indexOfFirst { it.lowercase() in listOf("name", "title", "station") }
        var urlIdx = header.indexOfFirst { it.lowercase() in listOf("url", "streamurl", "stream_url", "stream") }
        val proxyTypeIdx = header.indexOfFirst { it.lowercase() in PROXY_TYPE_NAMES }
        val proxyHostIdx = header.indexOfFirst { it.lowercase() in listOf("proxyhost", "proxy_host") }
        val proxyPortIdx = header.indexOfFirst { it.lowercase() in listOf("proxyport", "proxy_port") }
        val genreIdx = header.indexOfFirst { it.lowercase() in listOf("genre", "category") }
        val coverArtIdx = header.indexOfFirst { it.lowercase() in listOf("coverarturi", "cover_art", "coverart", "image") }
        val likedIdx = header.indexOfFirst { it.lowercase() in listOf("isliked", "liked", "favorite") }

        val proxyDetailIdx = CustomProxyDetails.NAMES.associateWith { name ->
            header.indexOfFirst { it.trim().equals(name, ignoreCase = true) }
        }

        // Without a header the first line is a station.
        val firstAddress = header.indexOfFirst { isWebAddress(it.trim()) }
        if (firstAddress != -1) {
            urlIdx = firstAddress
            nameIdx = if (firstAddress == 0) 1 else 0
        }

        val noColumns = "CSV must have 'name' and 'url' columns"
        if (nameIdx == -1 || urlIdx == -1) {
            errors.add(noColumns)
            return ImportResult(emptyList(), errors, FileFormat.CSV)
        }

        // Parse data rows
        for (i in (if (firstAddress == -1) 1 else 0) until lines.size) {
            try {
                val fields = parseCsvLine(lines[i], separator)
                if (fields.size <= maxOf(nameIdx, urlIdx)) {
                    errors.add("Row $i: Not enough columns")
                    continue
                }

                val name = fields.getOrNull(nameIdx)?.trim() ?: ""
                val url = fields.getOrNull(urlIdx)?.trim() ?: ""

                if (name.isEmpty() || url.isEmpty()) {
                    errors.add("Row $i: Name or URL is empty")
                    continue
                }

                // No column is known to have the proxy type, but one of the others may name it.
                val others = if (proxyTypeIdx != -1) emptyList() else
                    fields.filterIndexed { index, field -> index !in listOf(nameIdx, urlIdx, genreIdx) && field.isNotBlank() }
                val namedTypes = others.mapNotNull(::proxyTypeNamed)
                if (firstAddress != -1 && (!isWebAddress(url) || url.any { it.isWhitespace() } ||
                        others.isNotEmpty() && namedTypes.isEmpty() || hidesProxyType(name) || hidesProxyType(url))) {
                    // Not sure what is what. A station meant for a proxy must not become a direct one.
                    errors.add("Row $i: $noColumns")
                    continue
                }

                val proxyTypeStr = fields.getOrNull(proxyTypeIdx) ?: namedTypes.firstOrNull { it != ProxyType.NONE }?.name.orEmpty()
                // Auto-detect proxy type from URL if not explicitly set to something other than NONE
                val proxyType = if (namesNoProxy(proxyTypeStr)) detectProxyTypeFromUrl(url) else proxyTypeNamed(proxyTypeStr)
                if (proxyType == null) {
                    // It is meant for a proxy, so it may not become direct.
                    errors.add("Row $i: $UNKNOWN_PROXY")
                    continue
                }
                val useProxy = proxyType != ProxyType.NONE

                val station = RadioStation(
                    name = name,
                    streamUrl = url,
                    proxyType = proxyType.name,
                    proxyHost = fields.getOrNull(proxyHostIdx)?.trim() ?: proxyType.getDefaultHost(),
                    proxyPort = fields.getOrNull(proxyPortIdx)?.toIntOrNull() ?: proxyType.getDefaultPort(),
                    useProxy = useProxy,
                    genre = fields.getOrNull(genreIdx)?.trim() ?: "Other",
                    coverArtUri = materializeImportedCoverArt(
                        context,
                        fields.getOrNull(coverArtIdx)?.trim()?.takeIf { it.isNotEmpty() }
                    ),
                    isLiked = fields.getOrNull(likedIdx)?.trim()?.lowercase() in listOf("true", "1", "yes")
                )
                val proxyDetails = CustomProxyDetails()
                proxyDetailIdx.forEach { (column, index) -> proxyDetails.read(column, fields.getOrNull(index)) }

                stations.addShort(proxyDetails.applyTo(station), "Row $i", errors)
            } catch (e: Exception) {
                errors.add("Row $i: ${e.message}")
            }
        }

        if (firstAddress != -1 && stations.isEmpty()) return ImportResult(emptyList(), listOf(noColumns), FileFormat.CSV)
        return ImportResult(stations, errors, FileFormat.CSV)
    }

    private val PROXY_TYPE_NAMES = listOf("proxytype", "proxy_type", "proxy")
    private val NO_PROXY = setOf("", "NONE", "NULL", "FALSE", "DIRECT")

    private const val UNKNOWN_PROXY = "Unknown proxy type"

    private fun namesNoProxy(field: String) = field.trim().uppercase() in NO_PROXY

    private fun proxyTypeNamed(field: String) = ProxyType.entries.firstOrNull { it.name.equals(field.trim(), ignoreCase = true) }

    /** The line was cut at the wrong places, and the proxy type is still in this field. */
    private fun hidesProxyType(field: String) = field.split(',', ';', '\t').drop(1).any { proxyTypeInField(it) != null }

    /** The way to a station that a word in a text names. [type] is null if the text does not say it clearly. */
    private class NamedWay(val type: ProxyType?)

    private val ADDRESS_IN_TEXT = Regex("""(https?://[^\s<>"{}|\\^`\[\]]+)""", RegexOption.IGNORE_CASE)
    private val FIELD_END = Regex("""[,;|\t\n=:()\[\]{}"'<>]|\s[-\u2013\u2014]\s""")

    /** Small letters make "custom" an ordinary word. */
    private val WAY_WORD = Regex("""(?<![\p{L}\p{N}])((?i:tor|i2p|proxy)|CUSTOM)(?![\p{L}\p{N}])""")

    private val NAMED_FIELD = Regex("""\s*(proxy(?:[_ ]?type)?|type)\s*[=:](.*)""", RegexOption.IGNORE_CASE)

    /** The proxy type in a part of a line, such as "TOR" or "proxy=TOR". */
    private fun proxyTypeInField(part: String): ProxyType? =
        proxyTypeNamed((NAMED_FIELD.matchEntire(part)?.groupValues?.get(2) ?: part).trim(' ', '"', ')'))

    /** A field that sticks to an address, as the words that [namedWay] looks for. Null if it is a part of the address. */
    private fun fieldAfterAddress(part: String): String? {
        proxyTypeInField(part)?.let { return it.name }
        // A proxy that it does not know.
        if (NAMED_FIELD.matchEntire(part)?.groupValues?.get(1)?.startsWith("proxy", ignoreCase = true) == true) return "proxy"
        return part.takeIf { it.none { char -> char in "./=&?%" } }
    }

    /** What [line] says beside its addresses. Null if it names no proxy type. */
    private fun namedWay(line: String): NamedWay? {
        // Without spaces, the fields after an address look like a part of it.
        val rest = ADDRESS_IN_TEXT.replace(line) { address ->
            "\n" + address.value.split(',', ';', '(').drop(1).mapNotNull(::fieldAfterAddress).joinToString("\n")
        }
        val types = rest.split(FIELD_END).mapNotNull { proxyTypeNamed(it.trim(' ', '#', '*', '\u2022', '-', '.')) }.toSet()
        val proxies = types - ProxyType.NONE
        val words = WAY_WORD.findAll(rest).map { it.value.lowercase() }.toSet()
        return when {
            proxies.isNotEmpty() -> NamedWay(proxies.singleOrNull())
            types.isNotEmpty() && (words - "proxy").isEmpty() -> NamedWay(ProxyType.NONE)
            words.isNotEmpty() -> NamedWay(null)
            else -> null
        }
    }

    /** [address] as found in [line], without the fields after it, if one of those is a proxy type. */
    private fun withoutFields(address: String, line: String): String {
        val separator = listOf(',', ';').firstOrNull { separator ->
            line.split(separator).any { proxyTypeInField(it) != null }
        } ?: '('.takeIf { address.split(it).drop(1).any { part -> proxyTypeInField(part.substringBefore(')')) != null } } ?: return address
        return address.substringBefore(separator)
    }

    /** The address at the start of [line], without what [named] was read from. */
    private fun addressAtStart(line: String, named: NamedWay?): String =
        if (named?.type == null) line else ADDRESS_IN_TEXT.matchAt(line, 0)?.let { withoutFields(it.value, line) } ?: line

    /** Null if the station may be meant for a proxy, but it is not clear for which. */
    private fun proxyTypeFor(url: String, named: NamedWay?): ProxyType? {
        val detected = detectProxyTypeFromUrl(url)
        return when {
            named == null || named.type == ProxyType.NONE -> detected
            detected != ProxyType.NONE && named.type != ProxyType.CUSTOM -> detected
            else -> named.type
        }
    }

    /**
     * Import stations from JSON content
     */
    private fun importFromJson(context: Context, content: String, errors: MutableList<String>): ImportResult {
        val stations = mutableListOf<RadioStation>()

        try {
            val json = if (content.trim().startsWith("[")) {
                JSONArray(content)
            } else {
                val rootObj = JSONObject(content)
                // Support multiple common array key names
                val arrayKeys = listOf("stations", "playlist", "items", "streams", "radios", "channels")
                var foundArray: JSONArray? = null
                for (key in arrayKeys) {
                    foundArray = rootObj.optJSONArray(key)
                    if (foundArray != null && foundArray.length() > 0) break
                }
                foundArray ?: JSONArray()
            }

            for (i in 0 until json.length()) {
                try {
                    // Handle both object entries and plain string URLs
                    val element = json.get(i)

                    if (element is String) {
                        // Plain URL string - create station from URL
                        val named = namedWay(element)
                        val url = addressAtStart(element.trim(), named)
                        val proxyType = proxyTypeFor(url, named)
                        if (!isWebAddress(url) || proxyType == null) {
                            errors.add("Entry $i: Invalid URL")
                            continue
                        }

                        // Generate name from URL
                        val name = url.substringAfter("//")
                            .substringBefore("/")
                            .replace(Regex("""^www\."""), "")
                            .split(".").firstOrNull()
                            ?.replaceFirstChar { it.uppercase() }
                            ?: "Radio Station $i"

                        val useProxy = proxyType != ProxyType.NONE

                        val station = RadioStation(
                            name = name,
                            streamUrl = url,
                            proxyType = proxyType.name,
                            proxyHost = if (useProxy) proxyType.getDefaultHost() else "",
                            proxyPort = if (useProxy) proxyType.getDefaultPort() else 0,
                            useProxy = useProxy,
                            genre = "Other",
                            coverArtUri = null,
                            isLiked = false
                        )
                        stations.addShort(station, "Entry $i", errors)
                        continue
                    }

                    // Handle object entries
                    val obj = element as? JSONObject
                    if (obj == null) {
                        errors.add("Entry $i: Not a station")
                        continue
                    }
                    // Android reads a null as the word "null".
                    fun text(key: String) = if (obj.isNull(key)) null else obj.optString(key)
                    fun firstOf(vararg keys: String) = keys.firstNotNullOfOrNull { key -> text(key)?.takeIf { it.isNotEmpty() } }.orEmpty()
                    val name = firstOf("name", "title", "station")
                    val url = firstOf("streamUrl", "url", "stream", "src", "source")

                    if (name.isEmpty() || url.isEmpty()) {
                        errors.add("Entry $i: Missing name or URL")
                        continue
                    }

                    val proxyKey = obj.keys().asSequence().filter { it.lowercase() in PROXY_TYPE_NAMES }
                        .minByOrNull { PROXY_TYPE_NAMES.indexOf(it.lowercase()) }
                    val proxyTypeStr = proxyKey?.let(::text).orEmpty()
                    // Auto-detect proxy type from URL if not explicitly set
                    val proxyType = if (namesNoProxy(proxyTypeStr)) detectProxyTypeFromUrl(url) else proxyTypeNamed(proxyTypeStr)
                    if (proxyType == null) {
                        // It is meant for a proxy, so it may not become direct.
                        errors.add("Entry $i: $UNKNOWN_PROXY")
                        continue
                    }
                    val useProxy = proxyType != ProxyType.NONE

                    val station = RadioStation(
                        name = name,
                        streamUrl = url,
                        proxyType = proxyType.name,
                        proxyHost = text("proxyHost") ?: proxyType.getDefaultHost(),
                        proxyPort = obj.optInt("proxyPort", proxyType.getDefaultPort()),
                        useProxy = useProxy,
                        genre = text("genre") ?: "Other",
                        coverArtUri = materializeImportedCoverArt(
                            context,
                            text("coverArtUri")?.takeIf { it.isNotEmpty() }
                        ),
                        isLiked = obj.optBoolean("isLiked", false)
                    )
                    val proxyDetails = CustomProxyDetails()
                    CustomProxyDetails.NAMES.forEach { proxyDetails.read(it, text(it)) }

                    stations.addShort(proxyDetails.applyTo(station), "Entry $i", errors)
                } catch (e: Exception) {
                    errors.add("Entry $i: ${e.message}")
                }
            }
        } catch (e: Exception) {
            errors.add("Invalid JSON format: ${e.message}")
        }

        return ImportResult(stations, errors, FileFormat.JSON)
    }

    /**
     * Import stations from M3U content
     */
    private fun importFromM3u(context: Context, content: String, errors: MutableList<String>): ImportResult {
        val stations = mutableListOf<RadioStation>()
        val lines = content.lines()

        var currentName: String? = null
        var currentGenre = "Other"
        var currentProxyType = ProxyType.NONE
        var isProxyUnknown = false
        var currentProxyHost = ""
        var currentProxyPort = 0
        var currentProxyDetails = CustomProxyDetails()
        var currentCoverArt: String? = null
        var currentLiked = false
        var entry = 0

        for (line in lines) {
            val trimmed = line.trim()

            when {
                trimmed.startsWith("#EXTINF:") -> {
                    // Parse: #EXTINF:duration,title [info]
                    var inQuotes = false
                    val comma = trimmed.indexOfFirst {
                        if (it == '"') inQuotes = !inQuotes
                        it == ',' && !inQuotes
                    }
                    val info = (if (comma >= 0) trimmed.substring(comma + 1) else trimmed.substringAfter(",")).trim()
                    // Remove proxy indicators from name
                    currentName = info.replace(Regex("\\s*\\[(I2P|Tor|Custom)\\]\\s*$", RegexOption.IGNORE_CASE), "").trim()

                    // Detect proxy type from indicator
                    when {
                        info.contains("[I2P]", ignoreCase = true) -> {
                            currentProxyType = ProxyType.I2P
                            currentProxyHost = ProxyType.I2P.getDefaultHost()
                            currentProxyPort = ProxyType.I2P.getDefaultPort()
                        }
                        info.contains("[Tor]", ignoreCase = true) -> {
                            currentProxyType = ProxyType.TOR
                            currentProxyHost = ProxyType.TOR.getDefaultHost()
                            currentProxyPort = ProxyType.TOR.getDefaultPort()
                        }
                        info.contains("[Custom]", ignoreCase = true) -> {
                            currentProxyType = ProxyType.CUSTOM
                            // Custom proxy requires explicit host/port from metadata
                        }
                    }
                }
                trimmed.startsWith("#I2PRADIO:") -> {
                    // Parse custom I2P Radio attributes
                    val attr = trimmed.substringAfter("#I2PRADIO:")
                    val (key, value) = attr.split("=", limit = 2).let {
                        it.getOrElse(0) { "" } to it.getOrElse(1) { "" }
                    }
                    when (key.lowercase()) {
                        "genre" -> currentGenre = value
                        "proxytype" -> {
                            currentProxyType = ProxyType.fromString(value)
                            isProxyUnknown = !namesNoProxy(value) && proxyTypeNamed(value) == null
                            if (currentProxyHost.isEmpty()) {
                                currentProxyHost = currentProxyType.getDefaultHost()
                                currentProxyPort = currentProxyType.getDefaultPort()
                            }
                        }
                        "proxyhost" -> currentProxyHost = value
                        "proxyport" -> currentProxyPort = value.toIntOrNull() ?: currentProxyPort
                        "coverart" -> currentCoverArt = value.takeIf { it.isNotEmpty() }
                        "liked" -> currentLiked = value.lowercase() in listOf("true", "1", "yes")
                        else -> currentProxyDetails.read(key, value)
                    }
                }
                trimmed.isNotEmpty() && !trimmed.startsWith("#") -> {
                    // This is a URL line
                    entry++
                    val named = namedWay(trimmed)
                    val url = addressAtStart(trimmed, named)
                    val proxyType = if (currentProxyType == ProxyType.NONE) proxyTypeFor(url, named) else currentProxyType
                    val name = currentName?.takeIf { it.isNotBlank() } ?: nameFromAddress(url)

                    if (isProxyUnknown) {
                        errors.add("Entry $entry: $UNKNOWN_PROXY")
                    } else if (isWebAddress(url) && proxyType != null) {
                        val useProxy = proxyType != ProxyType.NONE
                        val station = RadioStation(
                            name = name,
                            streamUrl = url,
                            proxyType = proxyType.name,
                            proxyHost = if (useProxy) (currentProxyHost.takeIf { it.isNotEmpty() } ?: proxyType.getDefaultHost()) else "",
                            proxyPort = if (useProxy) (currentProxyPort.takeIf { it > 0 } ?: proxyType.getDefaultPort()) else 0,
                            useProxy = useProxy,
                            genre = currentGenre,
                            coverArtUri = materializeImportedCoverArt(context, currentCoverArt),
                            isLiked = currentLiked
                        )
                        stations.addShort(currentProxyDetails.applyTo(station), "Entry $entry", errors)
                    } else {
                        errors.add("Entry $entry: Invalid URL")
                    }

                    // Reset for next entry
                    currentName = null
                    currentGenre = "Other"
                    currentProxyType = ProxyType.NONE
                    isProxyUnknown = false
                    currentProxyHost = ""
                    currentProxyPort = 0
                    currentProxyDetails = CustomProxyDetails()
                    currentCoverArt = null
                    currentLiked = false
                }
            }
        }

        // A list of local music has an error for every line. That there is no station says enough.
        return ImportResult(stations, if (stations.isEmpty()) emptyList() else errors, FileFormat.M3U)
    }

    /**
     * Import stations from PLS content
     */
    private fun importFromPls(context: Context, content: String, errors: MutableList<String>): ImportResult {
        val stations = mutableListOf<RadioStation>()
        val lines = content.lines()

        // Parse PLS entries - collect File, Title, and attributes
        val files = mutableMapOf<Int, String>()
        val titles = mutableMapOf<Int, String>()
        val genres = mutableMapOf<Int, String>()
        val proxyTypes = mutableMapOf<Int, ProxyType>()
        val unknownProxies = mutableSetOf<Int>()
        val proxyHosts = mutableMapOf<Int, String>()
        val proxyPorts = mutableMapOf<Int, Int>()
        val proxyDetails = mutableMapOf<Int, CustomProxyDetails>()
        val coverArts = mutableMapOf<Int, String>()
        val liked = mutableMapOf<Int, Boolean>()

        var currentEntryNum = 0

        for (line in lines) {
            val trimmed = line.trim()

            when {
                trimmed.startsWith("File", ignoreCase = true) -> {
                    val match = Regex("File(\\d+)=(.+)", RegexOption.IGNORE_CASE).find(trimmed)
                    if (match != null) {
                        val num = match.groupValues[1].toIntOrNull() ?: continue
                        files[num] = match.groupValues[2]
                        currentEntryNum = num
                    }
                }
                trimmed.startsWith("Title", ignoreCase = true) -> {
                    val match = Regex("Title(\\d+)=(.+)", RegexOption.IGNORE_CASE).find(trimmed)
                    if (match != null) {
                        val num = match.groupValues[1].toIntOrNull() ?: continue
                        var title = match.groupValues[2]

                        // Detect and remove proxy indicators
                        when {
                            title.contains("[I2P]", ignoreCase = true) -> {
                                proxyTypes[num] = ProxyType.I2P
                                title = title.replace(Regex("\\s*\\[I2P\\]\\s*", RegexOption.IGNORE_CASE), "")
                            }
                            title.contains("[Tor]", ignoreCase = true) -> {
                                proxyTypes[num] = ProxyType.TOR
                                title = title.replace(Regex("\\s*\\[Tor\\]\\s*", RegexOption.IGNORE_CASE), "")
                            }
                            title.contains("[Custom]", ignoreCase = true) -> {
                                proxyTypes[num] = ProxyType.CUSTOM
                                title = title.replace(Regex("\\s*\\[Custom\\]\\s*", RegexOption.IGNORE_CASE), "")
                            }
                        }
                        titles[num] = title.trim()
                    }
                }
                trimmed.startsWith("; I2PRADIO:") -> {
                    val attr = trimmed.substringAfter("; I2PRADIO:")
                    val (key, value) = attr.split("=", limit = 2).let {
                        it.getOrElse(0) { "" } to it.getOrElse(1) { "" }
                    }
                    when (key.lowercase()) {
                        "genre" -> genres[currentEntryNum] = value
                        "proxytype" -> {
                            proxyTypes[currentEntryNum] = ProxyType.fromString(value)
                            if (!namesNoProxy(value) && proxyTypeNamed(value) == null) unknownProxies += currentEntryNum
                        }
                        "proxyhost" -> proxyHosts[currentEntryNum] = value
                        "proxyport" -> proxyPorts[currentEntryNum] = value.toIntOrNull() ?: 0
                        "coverart" -> coverArts[currentEntryNum] = value
                        "liked" -> liked[currentEntryNum] = value.lowercase() in listOf("true", "1", "yes")
                        else -> proxyDetails.getOrPut(currentEntryNum) { CustomProxyDetails() }.read(key, value)
                    }
                }
            }
        }

        // Build stations from parsed data
        for ((num, file) in files) {
            if (num in unknownProxies) {
                errors.add("Entry $num: $UNKNOWN_PROXY")
                continue
            }
            val named = namedWay(file)
            val url = addressAtStart(file, named)
            // Auto-detect proxy type from URL if not explicitly set
            val detectedProxyType = proxyTypes[num]?.takeIf { it != ProxyType.NONE } ?: proxyTypeFor(url, named)
            if (!isWebAddress(url) || detectedProxyType == null) {
                errors.add("Entry $num: Invalid URL")
                continue
            }

            val title = titles[num]?.takeIf { it.isNotBlank() } ?: nameFromAddress(url)
            val useProxy = detectedProxyType != ProxyType.NONE

            val station = RadioStation(
                name = title,
                streamUrl = url,
                proxyType = detectedProxyType.name,
                proxyHost = proxyHosts[num] ?: detectedProxyType.getDefaultHost(),
                proxyPort = proxyPorts[num] ?: detectedProxyType.getDefaultPort(),
                useProxy = useProxy,
                genre = genres[num] ?: "Other",
                coverArtUri = materializeImportedCoverArt(context, coverArts[num]?.takeIf { it.isNotEmpty() }),
                isLiked = liked[num] ?: false
            )
            stations.addShort((proxyDetails[num] ?: CustomProxyDetails()).applyTo(station), "Entry $num", errors)
        }

        // A list of local music has an error for every line. That there is no station says enough.
        return ImportResult(stations, if (stations.isEmpty()) emptyList() else errors, FileFormat.PLS)
    }

    // ==================== HELPER FUNCTIONS ====================

    /**
     * Escape a field for CSV output
     */
    private fun escapeCsvField(field: String): String {
        return if (field.contains(",") || field.contains("\"") || field.contains("\n") || field.contains("\r")) {
            "\"${field.replace("\"", "\"\"")}\""
        } else {
            field
        }
    }

    /** The lines that are not blank. A quoted field can go over several of them. */
    private fun csvRecords(content: String, separator: Char): List<String> {
        val lines = content.lines()
        val records = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            var record = lines[i++]
            if (endsInQuotes(record, separator)) {
                // A quote that nobody closes must not cost more than its own line.
                val last = (i until minOf(i + MAX_LINES_OF_RECORD, lines.size)).firstOrNull { to ->
                    !endsInQuotes(lines.subList(i - 1, to + 1).joinToString("\n"), separator)
                }
                if (last != null) {
                    record = lines.subList(i - 1, last + 1).joinToString("\n")
                    i = last + 1
                }
            }
            if (record.isNotBlank()) records.add(record)
        }
        return records
    }

    /** Whether a field begins with a quote that does not end it in [text]. */
    private fun endsInQuotes(text: String, separator: Char): Boolean {
        var i = 0
        while (true) {
            if (i < text.length && text[i] == '"') {
                do {
                    i = text.indexOf('"', i + 1)
                    if (i == -1) return true
                    // Two of them stand for one.
                } while (text.getOrNull(++i) == '"')
                while (text.getOrNull(i) == ' ') i++
                if (i < text.length && text[i] != separator) return true
            }
            i = text.indexOf(separator, i) + 1
            if (i == 0) return false
        }
    }

    /**
     * Parse a CSV line, handling quoted fields
     */
    private fun parseCsvLine(line: String, separator: Char): List<String> {
        val fields = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0

        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        // Escaped quote
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == separator && !inQuotes -> {
                    fields.add(current.toString())
                    current.clear()
                }
                else -> current.append(c)
            }
            i++
        }
        fields.add(current.toString())

        return fields
    }

    /**
     * A cover art URI is "local" when it doesn't point at a network resource — i.e. it's a
     * file://, content://, bare path, or similar. Those references won't resolve after the
     * export file is moved to another device, so we inline them as data URIs on export.
     */
    private fun isLocalCoverArt(uri: String): Boolean {
        if (uri.isEmpty()) return false
        if (uri.startsWith("data:", ignoreCase = true)) return false
        return !SecureImageLoader.isRemoteUrl(uri)
    }

    /** The covers of one file. */
    private class CoverExport {
        private var charsLeft = MAX_INLINE_COVERS_CHARS

        var leftOut = 0
            private set

        /**
         * Encode a cover art URI for export. Network URLs are returned unchanged; local URIs
         * are read and re-emitted as base64 data URIs, smaller if the picture is larger than
         * [MAX_INLINE_IMAGE_BYTES] or no longer fits into the file. If that fails, the original
         * URI is returned as a best-effort fallback. One of an encrypted library means nothing
         * outside of it, so there is none then.
         *
         * @throws IOException if the library was locked meanwhile
         */
        fun encode(context: Context, coverArt: String?): String? {
            if (coverArt.isNullOrEmpty() || !isLocalCoverArt(coverArt)) return coverArt
            val isOwn = OwnPictures.nameOf(coverArt) != null
            // Earlier versions took every address from a file, also that of a private file of the app.
            if (!isOwn && !coverArt.startsWith("content:")) return null
            (whole(context, coverArt, isOwn) ?: smaller(context, coverArt))?.let {
                charsLeft -= it.length
                return it
            }
            if (OwnPictures.isHidden(coverArt) && RadioDatabase.openOrNull() == null) throw IOException("The library was locked")
            leftOut++
            return coverArt.takeUnless(OwnPictures::isHidden)
        }

        private fun whole(context: Context, coverArt: String, isOwn: Boolean): String? = try {
            OwnPictures.open(context, coverArt)?.use { readAtMost(it, MAX_INLINE_IMAGE_BYTES) }?.let { bytes ->
                val mime = context.contentResolver.getType(Uri.parse(coverArt))?.takeIf { it.startsWith("image/") }
                    ?: guessImageMime(bytes)
                if (isOwn || mime.startsWith("image/")) dataUri(mime, bytes) else null
            }
        } catch (_: Exception) {
            null
        }

        private fun smaller(context: Context, coverArt: String): String? =
            OwnPictures.smaller(context, coverArt)?.takeIf { it.size <= MAX_INLINE_IMAGE_BYTES }?.let { dataUri("image/webp", it) }

        private fun dataUri(mime: String, bytes: ByteArray): String? =
            "data:$mime;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}".takeIf { it.length <= charsLeft }
    }

    /**
     * If the given cover art is a data URI produced by [CoverExport], decode
     * it to a picture of the app and return its address. Web addresses are returned unchanged.
     * Of the others only those that the user has chosen on this phone are: any other one could
     * lead to a private file of the app.
     */
    private fun materializeImportedCoverArt(context: Context, coverArt: String?): String? {
        if (coverArt.isNullOrEmpty() || SecureImageLoader.isRemoteUrl(coverArt)) return coverArt
        if (!coverArt.startsWith("data:", ignoreCase = true)) return OwnPictures.chosenOrNull(context, coverArt)
        return try {
            val comma = coverArt.indexOf(',')
            if (comma <= 5) return null
            val header = coverArt.substring(5, comma)
            val body = coverArt.substring(comma + 1)
            val parts = header.split(";")
            if (parts.none { it.equals("base64", ignoreCase = true) }) return null
            val mime = parts.firstOrNull().orEmpty()
            val bytes = Base64.decode(body, Base64.DEFAULT)
            OwnPictures.save(context, bytes, mimeToExtension(mime))
        } catch (_: Exception) {
            null
        }
    }

    private fun guessImageMime(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "image/png"
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        bytes.size >= 3 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() -> "image/gif"
        bytes.size >= 12 && bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte() -> "image/webp"
        else -> "application/octet-stream"
    }

    private fun mimeToExtension(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        else -> "img"
    }

    /**
     * Auto-detect proxy type from URL
     */
    private fun detectProxyTypeFromUrl(url: String): ProxyType {
        return when {
            !StreamRouter.isHiddenServiceUrl(url) -> ProxyType.NONE
            // By the host, and only if that cannot be read by the whole address.
            url.toHttpUrlOrNull()?.host?.trimEnd('.')?.endsWith(".onion") ?: url.contains(".onion", ignoreCase = true) -> ProxyType.TOR
            else -> ProxyType.I2P
        }
    }

    /**
     * Extract cover art URL from various text patterns
     */
    private fun extractCoverArt(text: String): String? {
        // Try to find image URLs in common patterns
        val imagePatterns = listOf(
            Regex("""(?:cover|art|image|logo)[:=]\s*([^\s,;"'\n]+\.(?:jpg|jpeg|png|gif|webp))""", RegexOption.IGNORE_CASE),
            Regex("""(https?://[^\s,;"'\n]+\.(?:jpg|jpeg|png|gif|webp))""", RegexOption.IGNORE_CASE),
            Regex(""""([^"]+\.(?:jpg|jpeg|png|gif|webp))" """, RegexOption.IGNORE_CASE)
        )

        for (pattern in imagePatterns) {
            val match = pattern.find(text)
            if (match != null) {
                return match.groupValues.getOrNull(1)?.trim()
            }
        }
        return null
    }

    /**
     * Import stations from plain text containing URLs
     * This is a fallback for malformed files that just contain stream URLs
     */
    private fun importFromPlainText(context: Context, content: String, errors: MutableList<String>): ImportResult {
        val stations = mutableListOf<RadioStation>()
        val lines = content.lines()

        var currentName: String? = null
        var currentCoverArt: String? = null
        // What a line without an address says about those after it: a heading about all, a name about one.
        var wayAbove: NamedWay? = null
        var isHeading = false
        var endsWithBlock = false
        var entry = 0
        // The stations since the last empty line or heading for which nothing named a proxy, by their entry.
        val unnamed = mutableMapOf<Int, RadioStation>()

        for ((lineNum, line) in lines.withIndex()) {
            val trimmed = line.trim()
            val urls = ADDRESS_IN_TEXT.findAll(trimmed).map { it.value }.toList()
            val named = namedWay(trimmed)
            if (urls.isEmpty() && named != null) {
                wayAbove = named
                endsWithBlock = false
                isHeading = named.type != null || trimmed.startsWith("#") || trimmed.endsWith(":")
                val isRemark = !trimmed.endsWith(":") && (named.type != null || !trimmed.startsWith("#"))
                // After an address, it can also belong to that one.
                if (isRemark && named.type != ProxyType.NONE && unnamed.isNotEmpty()) {
                    for ((number, station) in unnamed) if (!station.useProxy) {
                        stations.removeAll { it === station }
                        errors.add("Entry $number: Invalid URL")
                    }
                    // Then it says nothing sure about the next ones, until something else does.
                    if (!trimmed.startsWith("#")) {
                        wayAbove = NamedWay(null)
                        endsWithBlock = NAMED_FIELD.matches(trimmed)
                    }
                }
                if (isRemark || trimmed.endsWith(":")) unnamed.clear()
            }
            if (trimmed.isEmpty()) {
                unnamed.clear()
                if (endsWithBlock) wayAbove = null
                endsWithBlock = false
            }
            if (trimmed.isEmpty() || trimmed.startsWith("#") && !trimmed.contains("http")) continue

            // Try to extract cover art from this line
            val coverArt = extractCoverArt(trimmed)
            if (coverArt != null && currentCoverArt == null) {
                currentCoverArt = coverArt
            }

            val way = named ?: wayAbove
            for (address in urls) {
                val url = if (named?.type == null) address else withoutFields(address, trimmed)
                // Skip image URLs as they're cover art
                if (url.matches(Regex(""".*\.(?:jpg|jpeg|png|gif|webp)$""", RegexOption.IGNORE_CASE))) {
                    if (currentCoverArt == null) currentCoverArt = url
                    continue
                }

                // Check if this looks like a stream URL
                if (!url.contains("stream", ignoreCase = true) &&
                    !url.endsWith(".mp3") && !url.endsWith(".m3u") &&
                    !url.endsWith(".pls") && !url.endsWith(".ogg") &&
                    !url.endsWith(".aac") && !url.contains("radio", ignoreCase = true) &&
                    !url.contains(".i2p") && !url.contains(".onion")) {
                    // Might be an image or other URL, try to use as cover art
                    if (url.matches(Regex(""".*\.(?:jpg|jpeg|png|gif|webp)""", RegexOption.IGNORE_CASE))) {
                        if (currentCoverArt == null) currentCoverArt = url
                    }
                    continue
                }

                entry++
                if (!isHeading) wayAbove = null
                val proxyType = proxyTypeFor(url, way)
                if (proxyType == null) {
                    errors.add("Entry $entry: Invalid URL")
                    currentName = null
                    currentCoverArt = null
                    continue
                }

                // Try to extract station name from the line
                val name = when {
                    // If there's text before the URL, use it as name
                    trimmed.indexOf(url) > 0 -> {
                        val beforeUrl = trimmed.substring(0, trimmed.indexOf(url)).trim()
                        // Remove common prefixes
                        beforeUrl.replace(Regex("""^[#\-*•]\s*"""), "")
                               .replace(Regex("""[:=]\s*$"""), "")
                               .trim()
                               .takeIf { it.isNotEmpty() && it.length < 100 }
                    }
                    // Check previous line for a name
                    lineNum > 0 && currentName != null -> currentName
                    // Use URL-based name
                    else -> null
                } ?: url.substringAfter("//")
                       .substringBefore("/")
                       .replace(Regex("""^www\."""), "")
                       .split(".").firstOrNull()
                       ?.replaceFirstChar { it.uppercase() }
                       ?: "Radio Station"

                val useProxy = proxyType != ProxyType.NONE

                val station = RadioStation(
                    name = name,
                    streamUrl = url,
                    proxyType = proxyType.name,
                    proxyHost = if (useProxy) proxyType.getDefaultHost() else "",
                    proxyPort = if (useProxy) proxyType.getDefaultPort() else 0,
                    useProxy = useProxy,
                    genre = "Other",
                    coverArtUri = materializeImportedCoverArt(context, currentCoverArt),
                    isLiked = false
                )

                val added = stations.addShort(station, "Entry $entry", errors)
                if (added != null && (way == null || way.type == ProxyType.NONE)) unnamed[entry] = added
                currentName = null
                currentCoverArt = null
            }

            // If line has no URLs but has text, might be a station name for next line
            if (urls.isEmpty() && trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                currentName = trimmed.take(100) // Limit name length
            }
        }

        if (stations.isEmpty()) {
            errors.add("No valid stream URLs found in file")
        }

        return ImportResult(stations, errors, null)
    }
}
