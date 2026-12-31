package com.opensource.i2pradio.data

import androidx.sqlite.db.SupportSQLiteDatabase

/** Files and directories can send texts of any length. Android can't read a row of over 2 MB, and then the library does not open any more. */
internal object StationTexts {
    const val MAX_NAME = 500
    const val MAX_ADDRESS = 8000
    private const val MAX_ROW = 1_000_000

    private val BREAKS = Regex("[\\r\\n]+")

    /** In one line, because each line of an M3U or PLS file is something of its own. */
    fun name(text: String) = text.take(MAX_NAME).replace(BREAKS, " ")

    /** Half an address leads nowhere, or somewhere else. */
    fun addressOrNull(text: String?) = text?.takeIf { it.length <= MAX_ADDRESS }

    /** Rows that earlier versions have taken in. Nobody can delete them, because the list can't be read. */
    fun cutRows(db: SupportSQLiteDatabase) {
        fun isLong(vararg columns: String) = columns.joinToString(" + ") { "ifnull(length(CAST($it AS BLOB)), 0)" } + " > $MAX_ROW"
        fun cut(column: String, length: Int) = "$column = substr($column, 1, $length)"
        val where = isLong("name", "streamUrl", "genre", "coverArtUri", "proxyHost", "radioBrowserUuid", "codec", "codecHint", "country", "countryCode", "homepage")
        db.execSQL(
            "UPDATE radio_stations SET ${listOf("name", "genre", "proxyHost", "radioBrowserUuid", "codec", "codecHint", "country", "countryCode").joinToString { cut(it, MAX_NAME) }}, " +
                "${listOf("streamUrl", "homepage").joinToString { cut(it, MAX_ADDRESS) }}, " +
                "coverArtUri = CASE WHEN length(CAST(coverArtUri AS BLOB)) > $MAX_ADDRESS THEN NULL ELSE coverArtUri END WHERE $where"
        )
        db.execSQL("DELETE FROM browse_history WHERE " + isLong("radioBrowserUuid", "stationName", "streamUrl", "coverArtUri", "country", "genre"))
    }
}

/** Its address or its proxy can't be cut, so it can't be taken. */
internal val RadioStation.hasLongAddress get() = StationTexts.addressOrNull(streamUrl) == null || proxyHost.length > StationTexts.MAX_NAME

internal fun RadioStation.withShortTexts() = copy(
    name = StationTexts.name(name), genre = StationTexts.name(genre), coverArtUri = StationTexts.addressOrNull(coverArtUri),
    radioBrowserUuid = radioBrowserUuid?.takeIf { it.length <= StationTexts.MAX_NAME }, codec = StationTexts.name(codec), codecHint = StationTexts.name(codecHint),
    country = StationTexts.name(country), countryCode = StationTexts.name(countryCode), homepage = StationTexts.addressOrNull(homepage).orEmpty()
)
