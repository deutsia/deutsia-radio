package com.opensource.i2pradio.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.data.ProxyAuthType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.utils.HiddenGroup
import com.opensource.i2pradio.utils.HiddenSettings
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.PasswordEncryptionUtil
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale

object PreferencesHelper {
    private const val PREFS_NAME = "DeutsiaRadioPrefs"

    // Broadcast actions
    const val BROADCAST_BANDWIDTH_UPDATED = "com.opensource.i2pradio.BANDWIDTH_UPDATED"

    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_PRESETS_INITIALIZED = "presets_initialized"
    internal const val KEY_WAITING_LOGOS = "waiting_logos"
    private const val KEY_MATERIAL_YOU_ENABLED = "material_you_enabled"
    private const val KEY_EMBEDDED_TOR_ENABLED = "embedded_tor_enabled"
    private const val KEY_AUTO_START_TOR = "auto_start_tor"
    private const val KEY_SLEEP_TIMER_MINUTES = "sleep_timer_minutes"
    internal const val KEY_SORT_ORDER = "sort_order"
    internal const val KEY_LIBRARY_LIKED = "library_liked"
    internal const val KEY_LIBRARY_NETWORKS = "library_networks"
    internal const val KEY_LIBRARY_GENRES = "library_genres"
    internal const val KEY_LIBRARY_SEED = "library_seed"
    private const val KEY_EQUALIZER_ENABLED = "equalizer_enabled"
    private const val KEY_EQUALIZER_PRESET = "equalizer_preset"
    private const val KEY_EQUALIZER_BANDS = "equalizer_bands"
    private const val KEY_BASS_BOOST_STRENGTH = "bass_boost_strength"
    private const val KEY_VIRTUALIZER_STRENGTH = "virtualizer_strength"
    internal const val KEY_RECORDING_DIRECTORY_URI = "recording_directory_uri"
    // Only read, from before there could be several
    internal const val KEY_GENRE_FILTER = "genre_filter"
    private const val KEY_DIAL_TURNED = "dial_turned"
    internal const val KEY_PINNED_PLACES = "pinned_places"
    private const val KEY_FORCE_TOR_ALL = "force_tor_all"
    private const val KEY_FORCE_TOR_EXCEPT_I2P = "force_tor_except_i2p"
    private const val KEY_RECORD_ACROSS_STATIONS = "record_across_stations"
    private const val KEY_RECORD_ALL_STATIONS = "record_all_stations"
    private const val KEY_COLOR_SCHEME = "color_scheme"
    private const val KEY_PURE_BLACK = "pure_black"
    private const val KEY_TELL_WHAT_MOVED = "tell_what_moved"
    private const val KEY_SHOWS_INTRO = "shows_intro"
    private const val KEY_STATION_COLORS = "station_colors"
    private const val KEY_APP_LANGUAGE = "app_language"

    // Custom proxy settings (global defaults)
    internal const val KEY_CUSTOM_PROXY_HOST = "custom_proxy_host"
    internal const val KEY_CUSTOM_PROXY_PORT = "custom_proxy_port"
    internal const val KEY_CUSTOM_PROXY_PROTOCOL = "custom_proxy_protocol"
    internal const val KEY_CUSTOM_PROXY_USERNAME = "custom_proxy_username"
    internal const val KEY_CUSTOM_PROXY_PASSWORD = "custom_proxy_password"
    // Counted with every saved proxy. Its password is stored elsewhere, where [changes] does not look.
    internal const val KEY_CUSTOM_PROXY_SAVES = "custom_proxy_saves"
    internal const val KEY_CUSTOM_PROXY_AUTH_TYPE = "custom_proxy_auth_type"
    private const val KEY_CUSTOM_PROXY_DNS_RESOLUTION = "custom_proxy_dns_resolution"
    internal const val KEY_CUSTOM_PROXY_CONNECTION_TIMEOUT = "custom_proxy_connection_timeout"
    private const val KEY_CUSTOM_PROXY_BYPASS_LOCAL = "custom_proxy_bypass_local"
    private const val KEY_FORCE_CUSTOM_PROXY = "force_custom_proxy"
    private const val KEY_FORCE_CUSTOM_PROXY_EXCEPT_TOR_I2P = "force_custom_proxy_except_tor_i2p"
    private const val KEY_CUSTOM_PROXY_APPLIED_TO_CLEARNET = "custom_proxy_applied_to_clearnet"
    internal const val KEY_BANDWIDTH_USAGE_TOTAL = "bandwidth_usage_total"
    internal const val KEY_BANDWIDTH_USAGE_SESSION = "bandwidth_usage_session"
    internal const val KEY_BANDWIDTH_USAGE_LAST_RESET = "bandwidth_usage_last_reset"

    // Authentication settings
    private const val KEY_APP_LOCK_ENABLED = "app_lock_enabled"
    private const val KEY_ENCRYPTION_ASKED = "encryption_asked"
    private const val KEY_HIDE_NAMES = "hide_names_on_lock_screen"
    private const val KEY_KEEP_HISTORY = "keep_history"
    private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
    private const val KEY_REQUIRE_AUTH_ON_LAUNCH = "require_auth_on_launch"

    // UI settings
    private const val KEY_REFUSED = "refused_"
    private const val KEY_TOAST_MESSAGES_DISABLED = "toast_messages_disabled"

    // Network & API settings
    private const val KEY_DISABLE_RADIOBROWSER_API = "disable_radiobrowser_api"
    private const val KEY_DISABLE_RADIO_REGISTRY_API = "disable_radio_registry_api"
    private const val KEY_DISABLE_COVER_ART = "disable_cover_art"
    private const val KEY_STREAM_ARTWORK_ENABLED = "stream_artwork_enabled"

    // Auto-reconnect settings
    private const val KEY_AUTO_RECONNECT_ENABLED = "auto_reconnect_enabled"
    private const val KEY_RECONNECT_DURATION_MINUTES = "reconnect_duration_minutes"
    private const val KEY_RECONNECT_INTERVAL_SECONDS = "reconnect_interval_seconds"

    // Defaults for auto-reconnect (minutes of total retry window, seconds between attempts)
    const val DEFAULT_RECONNECT_DURATION_MINUTES = 5
    const val DEFAULT_RECONNECT_INTERVAL_SECONDS = 10

    // Integrations
    private const val KEY_ANDROID_AUTO_ENABLED = "android_auto_enabled"
    private const val KEY_AA_FIRST_CONNECT_HANDLED = "aa_first_connect_handled"
    private const val KEY_AA_ALLOW_PROXY_STATIONS = "aa_allow_proxy_stations"

    // Currently playing station persistence
    internal const val KEY_CURRENT_STATION_JSON = "current_station_json"
    /** Instead of the above while the library is encrypted. It says nothing without the library. */
    internal const val KEY_CURRENT_STATION_ID = "current_station_id"

    /** The current station while the library is encrypted. */
    private val hiddenStation = MutableStateFlow<RadioStation?>(null)

    fun saveThemeMode(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_THEME_MODE, mode)
            .apply()
    }

    fun getThemeMode(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_THEME_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    fun setMaterialYouEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MATERIAL_YOU_ENABLED, enabled)
            .apply()
    }

    fun isMaterialYouEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MATERIAL_YOU_ENABLED, false)
    }

    fun setPresetsInitialized(context: Context, initialized: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PRESETS_INITIALIZED, initialized)
            .apply()
    }

    fun arePresetsInitialized(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PRESETS_INITIALIZED, false)
    }

    /** Addresses of logos that are not loaded yet, see [com.opensource.i2pradio.util.FirstLogos]. */
    fun getWaitingLogos(context: Context): Set<String> = waitingLogosOrNull(context).orEmpty()

    /** Null while nobody can tell: then every logo waits. */
    internal fun waitingLogosOrNull(context: Context): Set<String>? =
        HiddenSettings.read(context, HiddenGroup.LOGOS).run { if (isKnown) strings(KEY_WAITING_LOGOS).orEmpty() else null }

    fun setWaitingLogos(context: Context, uris: Set<String>) {
        HiddenSettings.edit(context, HiddenGroup.LOGOS) { if (uris.isEmpty()) remove(KEY_WAITING_LOGOS) else put(KEY_WAITING_LOGOS, uris) }
    }

    // Embedded Tor preferences
    fun setEmbeddedTorEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_EMBEDDED_TOR_ENABLED, enabled)
            .apply()
    }

    fun isEmbeddedTorEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_EMBEDDED_TOR_ENABLED, false)
    }

    fun setAutoStartTor(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_START_TOR, enabled)
            .apply()
    }

    fun isAutoStartTorEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_START_TOR, true) // Auto-start by default when Tor is enabled
    }

    // Where the sleep timer starts when it is opened. A 0 is from versions that stored "off" here.
    fun setSleepTimerMinutes(context: Context, minutes: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_SLEEP_TIMER_MINUTES, minutes)
            .apply()
    }

    fun getSleepTimerMinutes(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_SLEEP_TIMER_MINUTES, 0).takeIf { it > 0 } ?: 45
    }

    // Auto-reconnect preferences
    fun setAutoReconnectEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_RECONNECT_ENABLED, enabled)
            .apply()
    }

    fun isAutoReconnectEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_RECONNECT_ENABLED, true)
    }

    fun setReconnectDurationMinutes(context: Context, minutes: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_RECONNECT_DURATION_MINUTES, minutes)
            .apply()
    }

    fun getReconnectDurationMinutes(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_RECONNECT_DURATION_MINUTES, DEFAULT_RECONNECT_DURATION_MINUTES)
    }

    fun setReconnectIntervalSeconds(context: Context, seconds: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_RECONNECT_INTERVAL_SECONDS, seconds)
            .apply()
    }

    fun getReconnectIntervalSeconds(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_RECONNECT_INTERVAL_SECONDS, DEFAULT_RECONNECT_INTERVAL_SECONDS)
    }

    /** What the library shows. Not with the search, see [LibraryChoice]. */
    fun getLibraryView(context: Context): LibraryView {
        val stored = HiddenSettings.read(context, HiddenGroup.VIEW)
        val sort = stored.string(KEY_SORT_ORDER)
        return LibraryView(
            // "Liked" used to be one of the orders, by name.
            liked = stored.boolean(KEY_LIBRARY_LIKED, sort == "LIKED"),
            networks = stored.strings(KEY_LIBRARY_NETWORKS).orEmpty()
                .mapNotNullTo(mutableSetOf()) { name -> Network.entries.firstOrNull { it.name == name } },
            // There used to be one genre at most.
            genres = stored.strings(KEY_LIBRARY_GENRES) ?: setOfNotNull(stored.string(KEY_GENRE_FILTER)),
            sort = if (sort == "LIKED") SortOrder.NAME else SortOrder.entries.firstOrNull { it.name == sort } ?: SortOrder.DEFAULT,
            seed = stored.long(KEY_LIBRARY_SEED)
        )
    }

    fun setLibraryView(context: Context, view: LibraryView) {
        HiddenSettings.edit(context, HiddenGroup.VIEW) {
            put(KEY_LIBRARY_LIKED, view.liked)
            put(KEY_LIBRARY_NETWORKS, view.networks.mapTo(mutableSetOf()) { it.name })
            put(KEY_LIBRARY_GENRES, view.genres.toSet())
            remove(KEY_GENRE_FILTER)
            put(KEY_SORT_ORDER, view.sort.name)
            put(KEY_LIBRARY_SEED, view.seed)
        }
    }

    /** Countries that stand on top of the list of places, as ISO codes. */
    fun getPinnedPlaces(context: Context): Set<String> =
        HiddenSettings.read(context, HiddenGroup.PLACES).strings(KEY_PINNED_PLACES) ?: setOf("DE", "US")

    fun setPinnedPlaces(context: Context, codes: Set<String>) {
        HiddenSettings.edit(context, HiddenGroup.PLACES) { put(KEY_PINNED_PLACES, codes.toSet()) }
    }

    // The player says once that its dial can be turned
    fun wasDialTurned(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_DIAL_TURNED, false)

    fun setDialTurned(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_DIAL_TURNED, true).apply()
    }

    // Equalizer preferences
    fun setEqualizerEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_EQUALIZER_ENABLED, enabled)
            .apply()
    }

    fun isEqualizerEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_EQUALIZER_ENABLED, false)
    }

    fun setEqualizerPreset(context: Context, preset: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_EQUALIZER_PRESET, preset)
            .apply()
    }

    fun getEqualizerPreset(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_EQUALIZER_PRESET, 0)
    }

    // Store band levels as comma-separated string
    fun setEqualizerBands(context: Context, bands: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_EQUALIZER_BANDS, bands)
            .apply()
    }

    fun getEqualizerBands(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_EQUALIZER_BANDS, null)
    }

    // Bass Boost preferences
    fun setBassBoostStrength(context: Context, strength: Short) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_BASS_BOOST_STRENGTH, strength.toInt())
            .apply()
    }

    fun getBassBoostStrength(context: Context): Short {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_BASS_BOOST_STRENGTH, 0).toShort()
    }

    // Virtualizer (Surround Sound) preferences
    fun setVirtualizerStrength(context: Context, strength: Short) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_VIRTUALIZER_STRENGTH, strength.toInt())
            .apply()
    }

    fun getVirtualizerStrength(context: Context): Short {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_VIRTUALIZER_STRENGTH, 0).toShort()
    }

    // Recording directory preferences
    fun setRecordingDirectoryUri(context: Context, uri: String?) {
        HiddenSettings.edit(context, HiddenGroup.FOLDER) { if (uri == null) remove(KEY_RECORDING_DIRECTORY_URI) else put(KEY_RECORDING_DIRECTORY_URI, uri) }
    }

    fun getRecordingDirectoryUri(context: Context): String? {
        return HiddenSettings.read(context, HiddenGroup.FOLDER).string(KEY_RECORDING_DIRECTORY_URI)
    }

    // Force Tor settings - bulletproof mode for maximum privacy
    // These are mutually exclusive: only one can be enabled at a time

    // Rule and proxy are more than one value each. Nobody may read half of a change: the flags of no
    // rule would let a connection go out directly, and a new proxy would get the login of the old one.
    private val connectionLock = Any()

    /** The rule for the whole app as it is stored. Up to 1.8.1 four switches set these flags. */
    fun getForceFlags(context: Context): ForceFlags = synchronized(connectionLock) {
        ForceFlags(
            torAll = isForceTorAll(context),
            torExceptI2P = isForceTorExceptI2P(context),
            customProxy = isForceCustomProxy(context),
            customProxyExceptTorI2P = isForceCustomProxyExceptTorI2P(context)
        )
    }

    /** Only stores them. A user's choice goes through [com.opensource.i2pradio.ui.connection.Connections]. */
    fun setForceFlags(context: Context, force: ForceFlags) = synchronized(connectionLock) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FORCE_TOR_ALL, force.torAll)
            .putBoolean(KEY_FORCE_TOR_EXCEPT_I2P, force.torExceptI2P)
            .putBoolean(KEY_FORCE_CUSTOM_PROXY, force.customProxy)
            .putBoolean(KEY_FORCE_CUSTOM_PROXY_EXCEPT_TOR_I2P, force.customProxyExceptTorI2P)
            // At once: if the phone dies now, the next start must not go by the old rule.
            .commit()
        Unit
    }

    /**
     * Everything through Tor, without exceptions. If Tor is not connected, requests fail.
     */
    fun isForceTorAll(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FORCE_TOR_ALL, false)
    }

    /**
     * Everything through Tor, except that I2P stations use I2P. If Tor is not connected, all
     * other requests fail.
     */
    fun isForceTorExceptI2P(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FORCE_TOR_EXCEPT_I2P, false)
    }

    /**
     * Whether either Force Tor mode is on. Never combine this with
     * [isEmbeddedTorEnabled]: with the integration off there is no Tor to use,
     * so everything Force Tor covers has to stay blocked, not go out directly.
     */
    fun isForceTorActive(context: Context): Boolean = getForceFlags(context).run { torAll || torExceptI2P }

    // Record across stations setting
    // When disabled (default), switching stations while recording will stop and save the current recording
    // When enabled, recording continues across station switches (records the original stream)

    /**
     * Set whether recording should continue when switching to a different station.
     * When disabled (default), switching stations stops and saves the current recording.
     * When enabled, recording continues on the original stream even when playback switches.
     */
    fun setRecordAcrossStations(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RECORD_ACROSS_STATIONS, enabled)
            .apply()
    }

    /**
     * Check if recording should continue when switching stations.
     * Default: false (recording stops when switching stations)
     */
    fun isRecordAcrossStationsEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_RECORD_ACROSS_STATIONS, false)
    }

    // Record All Stations setting
    // When enabled, recording switches to the new station's stream when you switch stations
    // All audio from different stations is recorded into the same file

    /**
     * Set whether recording should switch to new station streams.
     * When enabled, switching stations makes the recording fetch the new stream,
     * continuing the same recording file with content from multiple stations.
     */
    fun setRecordAllStations(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RECORD_ALL_STATIONS, enabled)
            .apply()
        // If enabling this, also enable record across stations (required)
        if (enabled) {
            setRecordAcrossStations(context, true)
        }
    }

    /**
     * Check if recording should switch to new station streams.
     * Default: false (recording stays on original stream)
     */
    fun isRecordAllStationsEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_RECORD_ALL_STATIONS, false)
    }

    // How the app looks

    /** One of the keys of [com.opensource.i2pradio.ui.theme.Scheme]. */
    fun setColorScheme(context: Context, scheme: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_COLOR_SCHEME, scheme)
            .apply()
    }

    /** Whether the user has refused this permission of Android when asked. */
    fun wasRefused(context: Context, permission: String): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_REFUSED + permission, false)

    fun setRefused(context: Context, permission: String, refused: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_REFUSED + permission, refused).apply()
    }

    /** Default: "classic", which is Cream. Who had another default has it stored, see [keepLook]. */
    fun getColorScheme(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_COLOR_SCHEME, null) ?: "classic"
    }

    /** Black instead of dark. Does nothing while the app is light. */
    fun setPureBlack(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_PURE_BLACK, on).apply()
    }

    fun isPureBlack(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_PURE_BLACK, false)

    /** Whether the radio takes the colour of the station. Only Cream has that. */
    fun setStationColors(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_STATION_COLORS, on).apply()
    }

    fun hasStationColors(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_STATION_COLORS, true)

    /**
     * Before version 2 the app began with the colours of the wallpaper, and with purple without them.
     * New installs begin with Cream. Who used the app before keeps what they saw, also if they never
     * chose it. Call it at the start of the app, before anything else is stored.
     */
    fun keepLook(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val missing = lookToStore(prefs.all)
        if (missing.isEmpty()) return
        prefs.edit().apply {
            missing.forEach { (key, value) -> if (value is Boolean) putBoolean(key, value) else putString(key, value as String) }
        }.apply()
    }

    internal fun lookToStore(stored: Map<String, *>): Map<String, Any> {
        // Every start stores something.
        val isNew = stored.isEmpty()
        val missing = mapOf(
            KEY_MATERIAL_YOU_ENABLED to !isNew, KEY_COLOR_SCHEME to if (isNew) "classic" else "purple", KEY_TELL_WHAT_MOVED to !isNew, KEY_SHOWS_INTRO to isNew
        ).filterKeys { it !in stored }
        // Who had chosen Greyscale did not want colours. Only an old version left that without the mark.
        val wasGrey = stored[KEY_COLOR_SCHEME] == "classic" && KEY_TELL_WHAT_MOVED !in stored && KEY_STATION_COLORS !in stored
        return if (wasGrey) missing + (KEY_STATION_COLORS to false) else missing
    }

    /** The introduction, at the first start or when asked for. */
    fun showsIntro(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_SHOWS_INTRO, false)

    fun setShowsIntro(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_SHOWS_INTRO, on).apply()
    }

    fun hasToTellWhatMoved(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_TELL_WHAT_MOVED, false)

    fun toldWhatMoved(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_TELL_WHAT_MOVED, false).apply()
    }

    // Language preferences
    // Available languages: system (follow device), ar, de, es, fa, fr, hi, id, it, ja, ko, my, pt, ru, tr, uk, vi, zh

    /**
     * Set the app language.
     * Available values: "system", "ar", "de", "es", "fa", "fr", "hi", "id", "it", "ja", "ko", "my", "pt", "ru", "tr", "uk", "vi", "zh"
     * Default: "system" (follow device language)
     */
    fun setAppLanguage(context: Context, languageCode: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APP_LANGUAGE, languageCode)
            .apply()
    }

    /**
     * Get the selected app language.
     * Returns: language code or "system" for device default
     * Default: "system"
     */
    fun getAppLanguage(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APP_LANGUAGE, "system") ?: "system"
    }

    // Custom Proxy Settings - Global defaults that can be applied to stations
    // These settings allow users to configure a custom HTTP/SOCKS proxy with authentication
    // for enhanced privacy and network routing control

    /** The proxy that two of the rules use. It stays stored, whatever rule is chosen. Without a host while it is not known. */
    fun getCustomProxy(context: Context, withLogin: Boolean = true): ProxySettings = synchronized(connectionLock) {
        // Nor may the library be opened or closed in between
        HiddenSettings.steady {
            ProxySettings(
                host = getCustomProxyHost(context),
                port = getCustomProxyPort(context),
                protocol = getCustomProxyProtocol(context),
                username = if (withLogin) getCustomProxyUsername(context) else "",
                password = if (withLogin) getCustomProxyPassword(context) else "",
                authType = getCustomProxyAuthType(context),
                connectionTimeoutSeconds = getCustomProxyConnectionTimeout(context)
            )
        }
    }

    /**
     * Only stores it, see [setForceFlags]. The password goes to the encrypted preferences, or with the rest into an encrypted library.
     *
     * @param keepsPassword leaves the saved one alone, because it could not be read
     * @return false if the password can't be stored
     */
    fun setCustomProxy(context: Context, proxy: ProxySettings, keepsPassword: Boolean = false): Boolean = synchronized(connectionLock) {
        val isEncrypted = LibraryLock.isEncrypted(context)
        val isStored = HiddenSettings.edit(context, HiddenGroup.PROXY, isNow = true) {
            put(KEY_CUSTOM_PROXY_HOST, proxy.host)
            put(KEY_CUSTOM_PROXY_PORT, proxy.port)
            put(KEY_CUSTOM_PROXY_PROTOCOL, proxy.protocol)
            put(KEY_CUSTOM_PROXY_USERNAME, proxy.username)
            put(KEY_CUSTOM_PROXY_AUTH_TYPE, ProxyAuthType.fromString(proxy.authType).name)
            put(KEY_CUSTOM_PROXY_CONNECTION_TIMEOUT, proxy.connectionTimeoutSeconds)
            if (!isEncrypted) return@edit
            if (!keepsPassword) {
                put(KEY_CUSTOM_PROXY_PASSWORD, proxy.password)
                remove(HiddenSettings.PASSWORD_OUTSIDE)
            } else if (KEY_CUSTOM_PROXY_PASSWORD !in this) put(HiddenSettings.PASSWORD_OUTSIDE, true)
        }
        if (isEncrypted) return isStored
        val isSaved = keepsPassword || setCustomProxyPassword(context, proxy.password)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_CUSTOM_PROXY_SAVES, prefs.getInt(KEY_CUSTOM_PROXY_SAVES, 0) + 1).apply()
        isSaved
    }

    private fun proxyOf(context: Context) = HiddenSettings.read(context, HiddenGroup.PROXY)

    fun getCustomProxyHost(context: Context): String {
        return proxyOf(context).string(KEY_CUSTOM_PROXY_HOST) ?: ""
    }

    fun getCustomProxyPort(context: Context): Int {
        return proxyOf(context).int(KEY_CUSTOM_PROXY_PORT, 8080)
    }

    fun getCustomProxyProtocol(context: Context): String {
        return proxyOf(context).string(KEY_CUSTOM_PROXY_PROTOCOL) ?: "HTTPS"
    }

    fun getCustomProxyUsername(context: Context): String {
        return proxyOf(context).string(KEY_CUSTOM_PROXY_USERNAME) ?: ""
    }

    /**
     * Set custom proxy password (optional, for authenticated proxies)
     * Password is stored encrypted using EncryptedSharedPreferences
     * @return false if it can't be stored
     */
    fun setCustomProxyPassword(context: Context, password: String): Boolean {
        if (LibraryLock.isEncrypted(context)) return setCustomProxy(context, getCustomProxy(context).copy(password = password))
        // Save password encrypted. First, because the old one may be the only one.
        val isSaved = PasswordEncryptionUtil.saveCustomProxyPassword(context, password)
        if (!isSaved && password.isNotEmpty()) return false

        // Migrate old plain-text password if it exists
        val oldPassword = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_PROXY_PASSWORD, null)

        if (oldPassword != null && oldPassword.isNotEmpty()) {
            // Remove old plain-text password
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_CUSTOM_PROXY_PASSWORD)
                .apply()
        }
        return isSaved
    }

    fun getCustomProxyPassword(context: Context): String = getCustomProxyPasswordOrNull(context) ?: ""

    /** Null if it can't be read now. Whoever would store the result must leave the saved one alone then. */
    fun getCustomProxyPasswordOrNull(context: Context): String? {
        if (LibraryLock.isEncrypted(context)) return HiddenSettings.proxyPassword(context)
        // Check for old plain-text password first
        val oldPassword = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_PROXY_PASSWORD, null)

        if (oldPassword != null && oldPassword.isNotEmpty()) {
            // Migrate to encrypted storage
            setCustomProxyPassword(context, oldPassword)
            return oldPassword
        }

        // Return encrypted password
        return PasswordEncryptionUtil.getCustomProxyPasswordOrNull(context)
    }

    fun getCustomProxyAuthType(context: Context): String {
        return ProxyAuthType.fromString(proxyOf(context).string(KEY_CUSTOM_PROXY_AUTH_TYPE)).name
    }

    /**
     * Set whether to resolve DNS through the proxy (recommended for privacy)
     */
    fun setCustomProxyDnsResolution(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CUSTOM_PROXY_DNS_RESOLUTION, enabled)
            .apply()
    }

    fun isCustomProxyDnsResolutionEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CUSTOM_PROXY_DNS_RESOLUTION, true)
    }

    fun getCustomProxyConnectionTimeout(context: Context): Int {
        return proxyOf(context).int(KEY_CUSTOM_PROXY_CONNECTION_TIMEOUT, 30)
    }

    /**
     * Set whether to bypass proxy for local/private addresses
     */
    fun setCustomProxyBypassLocal(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CUSTOM_PROXY_BYPASS_LOCAL, enabled)
            .apply()
    }

    fun isCustomProxyBypassLocalEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CUSTOM_PROXY_BYPASS_LOCAL, false)
    }

    /** Everything through [getCustomProxy]. Without a proxy requests fail. */
    fun isForceCustomProxy(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FORCE_CUSTOM_PROXY, false)
    }

    /** Tor and I2P stations use their own network, everything else goes through [getCustomProxy]. */
    fun isForceCustomProxyExceptTorI2P(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FORCE_CUSTOM_PROXY_EXCEPT_TOR_I2P, false)
    }

    /**
     * Track whether custom proxy has been applied to all clearnet stations.
     * This allows the UI to toggle between "Apply" and "Unapply" states.
     */
    fun setCustomProxyAppliedToClearnet(context: Context, applied: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CUSTOM_PROXY_APPLIED_TO_CLEARNET, applied)
            .apply()
    }

    fun isCustomProxyAppliedToClearnet(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CUSTOM_PROXY_APPLIED_TO_CLEARNET, false)
    }

    // Bandwidth Usage Tracking
    /**
     * Add bandwidth usage in bytes.
     * Updates both total lifetime usage and current session usage.
     * Broadcasts an update for real-time UI refresh.
     */
    fun addBandwidthUsage(context: Context, bytes: Long) {
        val currentSession = getSessionBandwidthUsage(context)
        HiddenSettings.count(context, bytes)

        // Broadcast bandwidth update for real-time UI refresh
        // Only broadcast every ~100KB to avoid excessive updates
        if ((currentSession + bytes) / 102400 > currentSession / 102400) {
            val intent = android.content.Intent(BROADCAST_BANDWIDTH_UPDATED)
            androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(context)
                .sendBroadcast(intent)
        }
    }

    /**
     * Get total bandwidth usage in bytes (lifetime).
     */
    fun getTotalBandwidthUsage(context: Context): Long {
        return HiddenSettings.read(context, HiddenGroup.BYTES).long(KEY_BANDWIDTH_USAGE_TOTAL) + HiddenSettings.uncounted
    }

    /**
     * Get session bandwidth usage in bytes (since last reset).
     */
    fun getSessionBandwidthUsage(context: Context): Long {
        return HiddenSettings.read(context, HiddenGroup.BYTES).long(KEY_BANDWIDTH_USAGE_SESSION) + HiddenSettings.uncounted
    }

    /**
     * Reset session bandwidth usage counter.
     */
    fun resetSessionBandwidthUsage(context: Context) {
        HiddenSettings.store(context)
        HiddenSettings.edit(context, HiddenGroup.BYTES) {
            put(KEY_BANDWIDTH_USAGE_SESSION, 0L)
            put(KEY_BANDWIDTH_USAGE_LAST_RESET, System.currentTimeMillis())
        }
    }

    /**
     * Get the timestamp of the last bandwidth usage reset.
     */
    fun getLastBandwidthResetTime(context: Context): Long {
        return HiddenSettings.read(context, HiddenGroup.BYTES).long(KEY_BANDWIDTH_USAGE_LAST_RESET)
    }

    /**
     * Format bytes as human-readable string (KB, MB, GB), with the digits 0 to 9 in every language.
     */
    fun formatBandwidth(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
            bytes < 1024 * 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(Locale.ROOT, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }

    // ===== Authentication Preferences =====

    /** The user wants the library encrypted, and has not been told yet how that ended. On the disk when this returns. */
    fun setEncryptionAsked(context: Context, asked: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (asked != prefs.contains(KEY_ENCRYPTION_ASKED)) prefs.edit().apply { if (asked) putBoolean(KEY_ENCRYPTION_ASKED, true) else remove(KEY_ENCRYPTION_ASKED) }.commit()
    }

    fun isEncryptionAsked(context: Context): Boolean = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).contains(KEY_ENCRYPTION_ASKED)

    /**
     * Enable or disable app lock
     */
    fun setAppLockEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_APP_LOCK_ENABLED, enabled)
            .apply()
    }

    /**
     * Check if app lock is enabled
     */
    fun isAppLockEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_APP_LOCK_ENABLED, false)
    }

    /** Whether the user wants no names of stations and songs on the locked phone. See LockScreenNames for the encrypted library. */
    fun hidesNamesOnLockScreen(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_HIDE_NAMES, false)

    fun setHidesNamesOnLockScreen(context: Context, hides: Boolean) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_HIDE_NAMES, hides).apply()

    /** Whether the app remembers what was played and looked at. See [com.opensource.i2pradio.data.PlayHistory], which also deletes it. */
    fun keepsHistory(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_KEEP_HISTORY, true)

    fun setKeepsHistory(context: Context, keeps: Boolean) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_KEEP_HISTORY, keeps).apply()

    /**
     * Enable or disable biometric authentication
     */
    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BIOMETRIC_ENABLED, enabled)
            .apply()
    }

    /**
     * Check if biometric authentication is enabled
     */
    fun isBiometricEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BIOMETRIC_ENABLED, false)
    }

    /**
     * Set whether to require authentication on app launch
     */
    fun setRequireAuthOnLaunch(context: Context, required: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_REQUIRE_AUTH_ON_LAUNCH, required)
            .apply()
    }

    /**
     * Check if authentication is required on app launch
     */
    fun isRequireAuthOnLaunch(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_REQUIRE_AUTH_ON_LAUNCH, true)
    }

    // ===== UI Settings =====

    /**
     * Set whether toast messages are disabled
     */
    fun setToastMessagesDisabled(context: Context, disabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TOAST_MESSAGES_DISABLED, disabled)
            .apply()
    }

    /**
     * Check if toast messages are disabled
     */
    fun isToastMessagesDisabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_TOAST_MESSAGES_DISABLED, false)
    }

    // ===== Network & API Settings =====

    /**
     * Set whether RadioBrowser API is disabled.
     * When disabled, the app won't fetch stations from RadioBrowser (radio-browser.info).
     */
    fun setRadioBrowserApiDisabled(context: Context, disabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DISABLE_RADIOBROWSER_API, disabled)
            .apply()
    }

    /**
     * Check if RadioBrowser API is disabled.
     * Default: false (API enabled)
     */
    fun isRadioBrowserApiDisabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DISABLE_RADIOBROWSER_API, false)
    }

    /**
     * Set whether Radio Registry API is disabled.
     * When disabled, the app won't fetch Tor/I2P stations from the Radio Registry API.
     */
    fun setRadioRegistryApiDisabled(context: Context, disabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DISABLE_RADIO_REGISTRY_API, disabled)
            .apply()
    }

    /**
     * Check if Radio Registry API is disabled.
     * Default: false (API enabled)
     */
    fun isRadioRegistryApiDisabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DISABLE_RADIO_REGISTRY_API, false)
    }

    /**
     * Set whether cover art loading is disabled.
     * When disabled, station artwork won't be loaded from external servers.
     */
    fun setCoverArtDisabled(context: Context, disabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DISABLE_COVER_ART, disabled)
            .apply()
    }

    /**
     * Check if cover art loading is disabled.
     * Default: false (cover art enabled)
     */
    fun isCoverArtDisabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DISABLE_COVER_ART, false)
    }

    /**
     * Set whether the picture of a song may be loaded from an address that the station
     * names in its stream. Has no effect while cover art is disabled.
     */
    fun setStreamArtworkEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_STREAM_ARTWORK_ENABLED, enabled)
            .apply()
    }

    /** Default: false. The station chooses the address, so it could track its listeners with it. */
    fun isStreamArtworkEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_STREAM_ARTWORK_ENABLED, false)
    }

    /**
     * Calls [onChange] on the main thread when a setting changes that allows or forbids
     * loading such pictures, or their route. Returns what ends that.
     */
    fun observeTrackArtworkRules(context: Context, onChange: () -> Unit): () -> Unit {
        val keys = setOf(
            KEY_STREAM_ARTWORK_ENABLED, KEY_DISABLE_COVER_ART, KEY_FORCE_TOR_ALL, KEY_FORCE_TOR_EXCEPT_I2P,
            KEY_FORCE_CUSTOM_PROXY, KEY_FORCE_CUSTOM_PROXY_EXCEPT_TOR_I2P
        )
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in keys) onChange()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        // The system holds the listener weakly. The caller keeps it alive with this.
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    /**
     * Check if both APIs are disabled (offline mode).
     * In this mode, only local library stations are available.
     */
    fun isOfflineMode(context: Context): Boolean {
        return isRadioBrowserApiDisabled(context) && isRadioRegistryApiDisabled(context)
    }

    // ===== Integrations =====

    /**
     * Set whether Android Auto support is enabled.
     *
     * When disabled (the default), the MediaLibraryService component stays
     * disabled at the PackageManager level, so Android Auto cannot bind to
     * the app and the app never appears in the car's media source list.
     *
     * When enabled, the user explicitly opts in to exposing station metadata
     * and the browse tree to Google's Android Auto app.
     *
     * This preference only records the user's intent; the actual component
     * enable/disable is performed via AndroidAutoComponentManager.
     */
    fun setAndroidAutoEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ANDROID_AUTO_ENABLED, enabled)
            .apply()
    }

    /**
     * Check if Android Auto support is enabled.
     * Default: false (private by default — the app is not visible to AA).
     *
     * Note: this returns the user's stored *preference*, which is distinct
     * from whether AA is actually active right now. When any force-proxy
     * setting is on, Android Auto is blocked regardless of this preference
     * — see [isAndroidAutoBlockedByForceProxy].
     */
    fun isAndroidAutoEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ANDROID_AUTO_ENABLED, false)
    }

    /**
     * Is Android Auto currently blocked because a force-proxy setting is on?
     *
     * The Android Auto media library service runs its own ExoPlayer with the
     * default HTTP stack and does not route through Tor, I2P, or the custom
     * proxy. If the user has turned on any "force everything through X"
     * setting, allowing AA playback would silently bypass that routing and
     * leak clearnet traffic. So AA is treated as hard-blocked whenever any
     * force-proxy is active: the component stays disabled and the toggle
     * in Settings is greyed out.
     */
    fun isAndroidAutoBlockedByForceProxy(context: Context): Boolean = getForceFlags(context).any

    /**
     * Has the user already been shown the "AA is now connected for the first
     * time" notification (Moment 2 of the AA opt-in flow)? This is set to true
     * the first time we observe Android Auto bind to our media library
     * service so that we don't post the notification again on every reconnect.
     */
    fun hasAndroidAutoFirstConnectBeenHandled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AA_FIRST_CONNECT_HANDLED, false)
    }

    fun setAndroidAutoFirstConnectHandled(context: Context, handled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AA_FIRST_CONNECT_HANDLED, handled)
            .apply()
    }

    /**
     * Should Tor / I2P / custom-proxy stations be exposed in the Android Auto
     * browse tree (and be playable from AA)?
     *
     * Default: false (privacy-by-default — proxy-routed stations stay hidden
     * from AA). The user can opt in via Settings after reading the warning
     * about metadata leakage to Google's AA process: even when audio is
     * routed through the station's proxy, AA still hands the station name,
     * track metadata, and artwork to Google so it can render the now-playing
     * card on the head unit. So the audio is anonymous; the *fact you're
     * listening* is not.
     *
     * When enabled, [DeutsiaMediaLibraryService] will (a) include proxy
     * stations in the browse tree and (b) wire its ExoPlayer through the
     * matching per-station proxy so the audio still routes correctly.
     *
     * Force-proxy still hard-blocks AA entirely regardless of this flag —
     * see [isAndroidAutoBlockedByForceProxy].
     */
    fun isAndroidAutoProxyStationsAllowed(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AA_ALLOW_PROXY_STATIONS, false)
    }

    fun setAndroidAutoProxyStationsAllowed(context: Context, allowed: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AA_ALLOW_PROXY_STATIONS, allowed)
            .apply()
    }

    // ===== Currently Playing Station Persistence =====

    /**
     * Save the currently playing station to persistent storage.
     * This ensures the UI can restore the station info when MainActivity is recreated.
     * An encrypted library keeps it: the id, see [getCurrentStationId], or all of a station that is not in the library.
     */
    fun saveCurrentStation(context: Context, station: RadioStation?) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        if (station == null) {
            // Clear the saved station
            hiddenStation.value = null
            prefs.edit().remove(KEY_CURRENT_STATION_JSON).apply()
            HiddenSettings.edit(context, HiddenGroup.STATION) { clear() }
            return
        }
        if (LibraryLock.isEncrypted(context)) {
            hiddenStation.value = station
            prefs.edit().remove(KEY_CURRENT_STATION_JSON).apply()
            HiddenSettings.edit(context, HiddenGroup.STATION) {
                clear()
                if (station.id > 0) put(KEY_CURRENT_STATION_ID, station.id) else put(KEY_CURRENT_STATION_JSON, textOf(station))
            }
            return
        }

        try {
            prefs.edit()
                .putString(KEY_CURRENT_STATION_JSON, textOf(station))
                .remove(KEY_CURRENT_STATION_ID)
                .apply()
            hiddenStation.value = null
        } catch (e: Exception) {
            android.util.Log.e("PreferencesHelper", "Error saving current station: ${e.javaClass.simpleName}")
        }
    }

    private fun textOf(station: RadioStation): String = JSONObject().apply {
        put("id", station.id)
        put("name", station.name)
        put("streamUrl", station.streamUrl)
        put("proxyHost", station.proxyHost)
        put("proxyPort", station.proxyPort)
        put("useProxy", station.useProxy)
        put("proxyType", station.proxyType)
        put("genre", station.genre)
        put("coverArtUri", station.coverArtUri ?: "")
        put("isPreset", station.isPreset)
        put("addedTimestamp", station.addedTimestamp)
        put("isLiked", station.isLiked)
        put("lastPlayedAt", station.lastPlayedAt)
        put("source", station.source)
        put("radioBrowserUuid", station.radioBrowserUuid ?: "")
        put("lastVerified", station.lastVerified)
        put("cachedAt", station.cachedAt)
        put("bitrate", station.bitrate)
        put("codec", station.codec)
        put("hlsHint", station.hlsHint)
        put("codecHint", station.codecHint)
        put("country", station.country)
        put("countryCode", station.countryCode)
        put("homepage", station.homepage)
        put("customProxyProtocol", station.customProxyProtocol)
        put("proxyUsername", station.proxyUsername)
        put("proxyPassword", station.proxyPassword)
        put("proxyAuthType", station.proxyAuthType)
        put("proxyDnsResolution", station.proxyDnsResolution)
        put("proxyConnectionTimeout", station.proxyConnectionTimeout)
        put("proxyBypassLocalAddresses", station.proxyBypassLocalAddresses)
    }.toString()

    private fun SharedPreferences.Editor.hide(id: Long) =
        remove(KEY_CURRENT_STATION_JSON).run { if (id > 0) putLong(KEY_CURRENT_STATION_ID, id) else remove(KEY_CURRENT_STATION_ID) }

    /** The library is encrypted. The address of the last station must not stay beside it as plain text. */
    fun hideCurrentStation(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_CURRENT_STATION_JSON)) return
        val station = hiddenStation.value ?: stationOf(prefs.getString(KEY_CURRENT_STATION_JSON, null))
        hiddenStation.value = station
        // The library doesn't know this one, so it gets all of it
        if (station != null && station.id <= 0) HiddenSettings.edit(context, HiddenGroup.STATION) {
            clear()
            put(KEY_CURRENT_STATION_JSON, textOf(station))
        }
        // At once: the app may be restarted the next moment. The library takes it when it is open, and must not be asked for here.
        prefs.edit().hide(station?.id ?: 0).commit()
    }

    /** It is still stored, see [saveCurrentStation]. */
    fun forgetHiddenStation() {
        hiddenStation.value = null
    }

    /** Of the last station, if [getCurrentStation] does not know it since the app was started. To be looked up in the library. Or 0. */
    fun getCurrentStationId(context: Context): Long =
        HiddenSettings.read(context, HiddenGroup.STATION).long(KEY_CURRENT_STATION_ID)

    /**
     * Restore the currently playing station from persistent storage.
     * Returns null if no station was saved or if deserialization fails.
     */
    fun getCurrentStation(context: Context): RadioStation? {
        hiddenStation.value?.let { return it }
        return stationOf(HiddenSettings.read(context, HiddenGroup.STATION).string(KEY_CURRENT_STATION_JSON))
    }

    private fun stationOf(jsonString: String?): RadioStation? {
        if (jsonString == null) return null
        return try {
            val json = JSONObject(jsonString)
            RadioStation(
                id = json.getLong("id"),
                name = json.getString("name"),
                streamUrl = json.getString("streamUrl"),
                proxyHost = json.getString("proxyHost"),
                proxyPort = json.getInt("proxyPort"),
                useProxy = json.getBoolean("useProxy"),
                proxyType = json.getString("proxyType"),
                genre = json.getString("genre"),
                coverArtUri = json.getString("coverArtUri").let { if (it.isEmpty()) null else it },
                isPreset = json.getBoolean("isPreset"),
                addedTimestamp = json.getLong("addedTimestamp"),
                isLiked = json.getBoolean("isLiked"),
                lastPlayedAt = json.getLong("lastPlayedAt"),
                source = json.getString("source"),
                radioBrowserUuid = json.getString("radioBrowserUuid").let { if (it.isEmpty()) null else it },
                lastVerified = json.getLong("lastVerified"),
                cachedAt = json.getLong("cachedAt"),
                bitrate = json.getInt("bitrate"),
                codec = json.getString("codec"),
                // hlsHint/codecHint may be missing for stations saved before the
                // v9 migration - default to safe values if absent.
                hlsHint = json.optBoolean("hlsHint", false),
                codecHint = json.optString("codecHint", ""),
                country = json.getString("country"),
                countryCode = json.getString("countryCode"),
                homepage = json.getString("homepage"),
                customProxyProtocol = json.getString("customProxyProtocol"),
                proxyUsername = json.getString("proxyUsername"),
                proxyPassword = json.getString("proxyPassword"),
                proxyAuthType = json.getString("proxyAuthType"),
                proxyDnsResolution = json.getBoolean("proxyDnsResolution"),
                proxyConnectionTimeout = json.getInt("proxyConnectionTimeout"),
                proxyBypassLocalAddresses = json.getBoolean("proxyBypassLocalAddresses")
            )
        } catch (e: Exception) {
            android.util.Log.e("PreferencesHelper", "Error restoring current station: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * Clear the currently playing station from persistent storage.
     */
    fun clearCurrentStation(context: Context) {
        saveCurrentStation(context, null)
    }

    /**
     * Emits at once and again after every stored change, except for the data counters,
     * which change all the time while something plays.
     */
    fun changes(context: Context): Flow<Unit> = callbackFlow {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // The preferences keep only a weak reference. The flow holds this one while it is collected.
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key?.startsWith("bandwidth_") != true) trySend(Unit)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        // Emits at once
        launch { hiddenStation.collect { trySend(Unit) } }
        launch { HiddenSettings.changes.collect { trySend(Unit) } }
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()
}
