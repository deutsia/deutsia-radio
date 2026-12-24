package com.opensource.i2pradio.ui.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.net.TorSnapshot
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.parts.PlateLook
import com.opensource.i2pradio.ui.parts.PlatePattern
import com.opensource.i2pradio.ui.state.Doing
import com.opensource.i2pradio.ui.state.RouteNow
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.theme.StationColor
import java.io.File
import java.io.FileOutputStream

private val torUp = TorSnapshot(true, "127.0.0.1", 9050)

val ownRoutes = RouteUiState(RouteInputs(tor = torUp, torIntegrationEnabled = true), TorState.CONNECTED)
val throughTor = ownRoutes.copy(now = RouteNow("Low Tide Radio", Way.TOR, Doing.PLAYING))
val torMissing = RouteUiState(
    RouteInputs(ForceFlags(torAll = true), torIntegrationEnabled = true), TorState.STOPPED,
    refused(BlockReason.TOR_NOT_CONNECTED)
)

private val myProxy = ProxySettings("192.168.1.20", 1080, "SOCKS5")

/** Every state of the route strip, in the order of spec-route-states. */
val stripSamples: List<Triple<String, RouteUiState, Boolean>> = listOf(
    Triple("No rule, nothing playing", ownRoutes, false),
    Triple("Station plays directly", playing("Harbour FM 88.2", Way.DIRECT), false),
    Triple("One station through Tor. Quiet, because the rest is not", throughTor, false),
    Triple("The same on Browse", throughTor, true),
    Triple("One station through I2P", playing("Purple Static", Way.I2P), false),
    Triple("One station through its own proxy", playing("Harbour FM 88.2", Way.PROXY), false),
    Triple("Rule: everything through Tor", rule(ForceFlags(torAll = true)), false),
    Triple("Rule: Tor, I2P stations through I2P", rule(ForceFlags(torExceptI2P = true)), false),
    Triple("Rule: everything through my proxy", rule(ForceFlags(customProxy = true)), false),
    Triple("Rule: my proxy, Tor and I2P on their own", rule(ForceFlags(customProxyExceptTorI2P = true)), false),
    Triple("Connecting to Tor", torMissing.copy(tor = TorState.STARTING), false),
    Triple("Connecting a station", ownRoutes.copy(now = RouteNow("Low Tide Radio", Way.TOR, Doing.CONNECTING)), false),
    Triple("Tor did not start, no rule", RouteUiState(RouteInputs(torIntegrationEnabled = true), TorState.ERROR), false),
    Triple("Blocked, Tor", torMissing, false),
    Triple("Blocked, proxy", RouteUiState(RouteInputs(ForceFlags(customProxy = true))), false),
    Triple("Blocked, InviZible missing", torMissing.copy(tor = TorState.INVIZIBLE_NOT_INSTALLED), false),
    Triple(
        "Blocked, while an I2P station plays on",
        RouteUiState(RouteInputs(ForceFlags(torExceptI2P = true)), TorState.STOPPED, RouteNow("Purple Static", Way.I2P, Doing.PLAYING)), false
    ),
    Triple("Blocked, nothing answers at Tor's port, no rule", ownRoutes.copy(now = refused(BlockReason.TOR_NOT_CONNECTED)), false),
    Triple("The station's own proxy is not valid", ownRoutes.copy(now = refused(BlockReason.STATION_PROXY_INVALID)), false)
)

/** A recording has its own connection, which can differ from the player and from the rule. */
val recordingSamples: List<Triple<String, RouteUiState, Boolean>> = listOf(
    Triple("Plays through Tor, records another station directly", throughTor.copy(recording = Way.DIRECT), false),
    Triple("The rule came later than the recording", rule(ForceFlags(torAll = true)).copy(now = throughTor.now, recording = Way.DIRECT), false),
    Triple("Nothing plays, a recording runs directly", ownRoutes.copy(recording = Way.DIRECT), false),
    Triple("Blocked, while a recording runs directly", torMissing.copy(recording = Way.DIRECT), false),
    Triple("Blocked, while an I2P station is recorded", torMissing.copy(recording = Way.I2P), false),
    Triple("The rule Tor came later than an I2P recording", rule(ForceFlags(torAll = true)).copy(now = throughTor.now, recording = Way.I2P), false),
    Triple("The same, nothing plays", rule(ForceFlags(torAll = true)).copy(recording = Way.I2P), false)
)

private fun refused(why: BlockReason) = RouteNow("Low Tide Radio", Way.BLOCKED, Doing.REFUSED, why)
private fun playing(name: String, way: Way) = ownRoutes.copy(now = RouteNow(name, way, Doing.PLAYING))
private fun rule(force: ForceFlags) = RouteUiState(RouteInputs(force, torUp, true, myProxy), TorState.CONNECTED)

/** The stations of the library mockups, also in Arabic. */
fun sampleStations(context: Context, arabic: Boolean): List<RadioStation> {
    fun station(
        name: String, genre: String, country: String, liked: Boolean = false, url: String = "https://radio.invalid/live",
        type: ProxyType = ProxyType.NONE, plate: Pair<StationColor, PlatePattern>? = null, logo: String? = null
    ) = RadioStation(
        name = name, streamUrl = url, genre = genre, country = country, isLiked = liked, proxyType = type.name,
        coverArtUri = logo, radioBrowserUuid = plate?.let(::idFor) ?: name
    )
    val kanal = logo(context, "kanal", 0xFFF7E600.toInt(), 0xFFF7E600.toInt(), 0xFF111111.toInt(), "16")
    val harbour = logo(context, "harbour", 0xFFFFFFFF.toInt(), 0xFF0E4DA4.toInt(), 0xFFFFFFFF.toInt(), "HARBOUR")
    val wklm = logo(context, "wklm", 0xFF111111.toInt(), 0xFF111111.toInt(), 0xFFFF4B2E.toInt(), "WKLM")
    fun text(english: String, translated: String) = if (arabic) translated else english
    return listOf(
        station(text("Kanal 16", "القناة 16"), text("Techno", "تكنو"), text("Germany", "ألمانيا"), true, logo = kanal),
        station(
            text("Low Tide Radio", "راديو الجزر الهادئ"), text("Ambient", "موسيقى محيطية"), text("Faroe Islands", "جزر فارو"), true,
            "http://lowtideradio.onion/live", ProxyType.TOR, StationColor.TIDE to PlatePattern.WAVES
        ),
        station("Harbour FM 88.2", text("News and talk", "أخبار وحوارات"), text("Ireland", "أيرلندا"), logo = harbour),
        station(
            text("Nachtmusik aus der Alten Spinnerei", "موسيقى الليل من المصنع القديم في لايبزيغ"),
            text("Electronic", "إلكترونية"), text("Germany", "ألمانيا"), plate = StationColor.ULTRAMARINE to PlatePattern.DISC
        ),
        station(
            "Purple Static", text("Drone", "درون، ضوضاء"), "", true, "http://purplestatic.i2p/live", ProxyType.I2P,
            StationColor.PLUM to PlatePattern.BARS
        ),
        station(
            "WKLM The Basement", text("Funk and soul", "فانك وسول"), text("United States", "الولايات المتحدة"),
            url = "http://radio.invalid/live", logo = wklm
        ),
        station("Fjellradioen", text("Folk", "فولك"), text("Norway", "النرويج"), true, plate = StationColor.TEAL to PlatePattern.AERIAL),
        station("Grønnland Kringkasting", text("Community", "مجتمعية"), text("Norway", "النرويج"), plate = StationColor.OCHRE to PlatePattern.SCALE),
        station("Radio 104.9", "Rock", "Italia", plate = StationColor.COPPER to PlatePattern.AERIAL),
        station("रेडियो क्षितिज", "लोक संगीत", "भारत", plate = StationColor.BERRY to PlatePattern.DISC),
        station("လှိုင်းရေဒီယို", "သတင်း", "မြန်မာ", plate = StationColor.SLATE to PlatePattern.WAVES),
        station("夜の波ラジオ", "アンビエント", "日本", plate = StationColor.TIDE to PlatePattern.SCALE)
    )
}

/** An id that draws the plate of the mockup. */
private fun idFor(plate: Pair<StationColor, PlatePattern>) = generateSequence(0) { it + 1 }.map(Int::toString)
    .first { id -> PlateLook.of(id, "").let { it.color to it.pattern } == plate }

/** A logo of 240 by 160 pixels, painted here so that nothing is fetched. */
private fun logo(context: Context, name: String, ground: Int, box: Int, words: Int, text: String): String {
    val file = File(context.cacheDir, "gallery-$name.png")
    if (!file.exists()) {
        val bitmap = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        Canvas(bitmap).apply {
            drawColor(ground)
            drawRect(8f, 24f, 232f, 136f, paint.apply { color = box })
            paint.color = words
            paint.textSize = if (text.length < 3) 130f else 330f / text.length
            drawText(text, 120f, 80f + paint.textSize * 0.36f, paint)
        }
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    return Uri.fromFile(file).toString()
}
