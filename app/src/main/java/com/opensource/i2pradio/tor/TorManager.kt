package com.opensource.i2pradio.tor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manager for Tor connectivity using InviZible Pro (privacy app with Tor/DNSCrypt/I2P support).
 *
 * This implementation provides seamless communication with InviZible Pro, including:
 * - Real-time status updates via broadcast receiver
 * - Automatic connection state detection
 * - Periodic connection health checks
 * - Graceful error handling with user-friendly messages
 *
 * InviZible Pro provides:
 * - Easy proxy mode configuration (no VPN workaround needed)
 * - Tor, DNSCrypt, and I2P in one app
 * - System-level proxy support
 * - Automatic circuit management
 * - Regular security updates
 */
object TorManager {
    private const val TAG = "TorManager"

    // InviZible package identifiers (checked in priority order)
    private const val INVIZIBLE_PRO_GP_PACKAGE = "pan.alexander.tordnscrypt.gp"
    private const val INVIZIBLE_PRO_FDROID_PACKAGE = "pan.alexander.tordnscrypt"
    private const val INVIZIBLE_LITE_PACKAGE = "pan.alexander.tordnscrypt.lite"
    private val INVIZIBLE_PACKAGES = listOf(
        INVIZIBLE_PRO_GP_PACKAGE,
        INVIZIBLE_PRO_FDROID_PACKAGE,
        INVIZIBLE_LITE_PACKAGE
    )
    private const val INVIZIBLE_PRO_MARKET_URI = "https://play.google.com/store/apps/details?id=$INVIZIBLE_PRO_GP_PACKAGE"
    private const val INVIZIBLE_LITE_MARKET_URI = "https://play.google.com/store/apps/details?id=$INVIZIBLE_LITE_PACKAGE"
    private const val INVIZIBLE_FDROID_URI = "https://f-droid.org/packages/$INVIZIBLE_PRO_FDROID_PACKAGE/"

    // Tor Intent actions (standard Tor control protocol, works with InviZible Pro)
    private const val ACTION_START_TOR = "org.torproject.android.intent.action.START"
    private const val ACTION_REQUEST_HS = "org.torproject.android.REQUEST_HS_PORT"
    private const val ACTION_STATUS = "org.torproject.android.intent.action.STATUS"

    // Tor status broadcast
    private const val EXTRA_STATUS = "org.torproject.android.intent.extra.STATUS"
    private const val EXTRA_SOCKS_PROXY_PORT = "org.torproject.android.intent.extra.SOCKS_PROXY_PORT"
    private const val EXTRA_HTTP_PROXY_PORT = "org.torproject.android.intent.extra.HTTP_PROXY_PORT"

    // Tor status values
    private const val STATUS_ON = "ON"
    private const val STATUS_OFF = "OFF"
    private const val STATUS_STARTING = "STARTING"
    private const val STATUS_STOPPING = "STOPPING"

    // The only host that is ever used. Any app can send the status broadcast, so its
    // host extra is ignored: it could point all "Tor" traffic at somebody's server.
    private const val LOOPBACK = "127.0.0.1"

    // Default Tor SOCKS port (when InviZible Pro is running in proxy mode)
    private const val DEFAULT_TOR_SOCKS_PORT = 9050
    private const val DEFAULT_TOR_HTTP_PORT = 8118

    // Connection health check interval (30 seconds)
    private const val HEALTH_CHECK_INTERVAL = 30_000L

    // Proxy discovery interval (check every 3 seconds when not connected)
    private const val PROXY_DISCOVERY_INTERVAL = 3_000L

    /**
     * How long Tor may take to answer after it was asked to start. Whoever asked may have to touch
     * "Start" in InviZible first, and a station waits that long for it.
     */
    internal const val START_LIMIT = 60_000L

    // Connection state
    enum class TorState {
        STOPPED,
        STARTING,
        CONNECTED,
        ERROR,
        INVIZIBLE_NOT_INSTALLED
    }

    // Volatile: stream threads read these when they pick a route.
    @Volatile private var _state: TorState = TorState.STOPPED
    val state: TorState get() = _state

    @Volatile private var _socksPort: Int = -1
    val socksPort: Int get() = _socksPort

    /**
     * The last port that became CONNECTED. Unlike [_socksPort] it survives the OFF and
     * STARTING broadcasts, which any app can send: they must not make the app forget
     * where Tor runs. Only [stop] and [cleanup] clear it. Main thread only.
     */
    private var verifiedPort: Int = -1

    private var _httpPort: Int = -1
    val httpPort: Int get() = _httpPort

    val socksHost: String get() = LOOPBACK

    private var _errorMessage: String? = null
    val errorMessage: String? get() = _errorMessage

    // Connection start time for status display
    private var _connectionStartTime: Long = 0
    /** Wall clock, 0 while not connected. */
    val connectedSince: Long get() = if (_state == TorState.CONNECTED) _connectionStartTime else 0
    val connectionDuration: Long get() = if (_state == TorState.CONNECTED) System.currentTimeMillis() - _connectionStartTime else 0

    /** Wall clock of the last time it was seen connected, 0 if never since the app started. */
    var lastConnectedAt: Long = 0
        private set

    /** Wall clock since when it is STARTING. */
    var startingSince: Long = 0
        private set

    /** In ERROR: Tor was connected and stopped answering, instead of never having started. */
    var wasLost: Boolean = false
        private set

    // Listeners for state changes (thread-safe)
    private val stateListeners = CopyOnWriteArrayList<(TorState) -> Unit>()

    /** InviZible was asked to start and has [START_LIMIT] for it. Main thread only. */
    private var isAsked = false
    private var onStarted: ((Boolean) -> Unit)? = null

    // Broadcast receiver for InviZible Pro status updates
    private var invizibleStatusReceiver: BroadcastReceiver? = null

    // Handler for periodic health checks
    private val healthCheckHandler = Handler(Looper.getMainLooper())
    private var healthCheckRunnable: Runnable? = null

    @Volatile private var isShuttingDown = false

    /**
     * Raised by a STATUS_OFF broadcast, [stop] and [cleanup]. A probe that was started
     * before then is out of date, and its result is dropped.
     */
    private val generation = AtomicInteger()

    // Replaced in unit tests, which have no main looper.
    @VisibleForTesting internal var runOnMain: (() -> Unit) -> Unit = { healthCheckHandler.post(it) }
    @VisibleForTesting internal var runLater: (Long, () -> Unit) -> Unit = { millis, what -> healthCheckHandler.postDelayed(what, millis) }
    @VisibleForTesting internal var runInBackground: (() -> Unit) -> Unit = { Thread(it, "tor-probe").start() }
    @VisibleForTesting internal var isPortOpen: (Int, Int) -> Boolean = { port, timeoutMs ->
        try {
            Socket().use { it.connect(InetSocketAddress(LOOPBACK, port), timeoutMs) }
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Whether something answers at the usual port of Tor on this phone. Only a look: it changes
     * nothing, also not that the user has stopped following Tor here.
     */
    suspend fun answersAtUsualPort(): Boolean = withContext(Dispatchers.IO) { isPortOpen(DEFAULT_TOR_SOCKS_PORT, 1000) }

    /** The address that [answersAtUsualPort] looks at. */
    const val USUAL_ADDRESS = "$LOOPBACK:$DEFAULT_TOR_SOCKS_PORT"

    // Proxy discovery for periodic port checks when not connected
    private var proxyDiscoveryRunnable: Runnable? = null

    fun addStateListener(listener: (TorState) -> Unit, notifyImmediately: Boolean = true) {
        stateListeners.add(listener)
        // Immediately notify of current state (unless suppressed during initialization)
        if (notifyImmediately) {
            listener(_state)
        }
    }

    fun removeStateListener(listener: (TorState) -> Unit) {
        stateListeners.remove(listener)
    }

    private fun notifyStateChange(newState: TorState) {
        val oldState = _state
        _state = newState
        if (oldState == TorState.CONNECTED || newState == TorState.CONNECTED) lastConnectedAt = System.currentTimeMillis()
        if (newState == TorState.STARTING && oldState != TorState.STARTING) startingSince = System.currentTimeMillis()
        if (newState != TorState.ERROR || oldState != TorState.ERROR) wasLost = oldState == TorState.CONNECTED

        // Track connection start time and manage polling lifecycle
        if (newState == TorState.CONNECTED && oldState != TorState.CONNECTED) {
            _connectionStartTime = System.currentTimeMillis()
            stopProxyDiscovery()
            startHealthCheck()
        } else if (newState != TorState.CONNECTED) {
            stopHealthCheck()
            // Also while STARTING: a "starting" status that nothing follows must not get stuck
            startProxyDiscovery()
        }

        // The end of a start. Whoever stopped it does not wait for an answer.
        if (newState != TorState.STARTING) {
            isAsked = false
            onStarted.also { onStarted = null }?.takeIf { newState != TorState.STOPPED }?.invoke(newState == TorState.CONNECTED)
        }

        stateListeners.forEach { it(newState) }

        // Enhanced logging for debugging Tor connectivity
        Log.d(TAG, "===== TOR STATE CHANGE =====")
        Log.d(TAG, "Tor state changed: $oldState -> $newState")
        Log.d(TAG, "SOCKS proxy: $LOOPBACK:$_socksPort")
        Log.d(TAG, "HTTP proxy port: $_httpPort")
        Log.d(TAG, "Is connected: ${isConnected()}")
        Log.d(TAG, "============================")
    }

    private fun startHealthCheck() {
        stopHealthCheck()
        healthCheckRunnable = object : Runnable {
            override fun run() {
                if (_state == TorState.CONNECTED) {
                    checkConnectionHealth()
                    healthCheckHandler.postDelayed(this, HEALTH_CHECK_INTERVAL)
                }
            }
        }
        healthCheckHandler.postDelayed(healthCheckRunnable!!, HEALTH_CHECK_INTERVAL)
    }

    private fun stopHealthCheck() {
        healthCheckRunnable?.let { healthCheckHandler.removeCallbacks(it) }
        healthCheckRunnable = null
    }

    private fun checkConnectionHealth() {
        val port = _socksPort
        probe(listOf(port), 2000) { open ->
            if (open == null && _state == TorState.CONNECTED && _socksPort == port) {
                Log.w(TAG, "Connection health check failed")
                _errorMessage = "Tor connection lost. Please check InviZible."
                notifyStateChange(TorState.ERROR)
            }
        }
    }

    /** Where Tor is known or expected to be, in the order to look. */
    private fun expectedPorts(): List<Int> =
        listOf(verifiedPort, DEFAULT_TOR_SOCKS_PORT).filter { it > 0 }.distinct()

    /**
     * Try to connect to local ports in order, then report the first that answered, or
     * null, on the main thread. Only such a port may become CONNECTED, see [connectedOn].
     */
    private fun probe(ports: List<Int>, timeoutMs: Int, onResult: (open: Int?) -> Unit) {
        val startedIn = generation.get()
        runInBackground {
            val open = ports.firstOrNull { isPortOpen(it, timeoutMs) }
            runOnMain {
                if (generation.get() == startedIn && !isShuttingDown) onResult(open)
            }
        }
    }

    /** Port and state change together, on the main thread, and only after a [probe]. */
    private fun connectedOn(port: Int, httpPort: Int = DEFAULT_TOR_HTTP_PORT) {
        if (isConnected() && _socksPort == port) return
        _socksPort = port
        verifiedPort = port
        _httpPort = httpPort
        _errorMessage = null
        notifyStateChange(TorState.CONNECTED)
    }

    /**
     * Start periodic proxy discovery - checks the expected ports every few seconds
     * to detect when a Tor proxy becomes available (from any source).
     */
    private fun startProxyDiscovery() {
        if (isShuttingDown) return
        stopProxyDiscovery()
        proxyDiscoveryRunnable = object : Runnable {
            override fun run() {
                if (_state != TorState.CONNECTED && !isShuttingDown) {
                    checkProxyAvailability()
                    healthCheckHandler.postDelayed(this, PROXY_DISCOVERY_INTERVAL)
                }
            }
        }
        healthCheckHandler.postDelayed(proxyDiscoveryRunnable!!, PROXY_DISCOVERY_INTERVAL)
    }

    private fun stopProxyDiscovery() {
        proxyDiscoveryRunnable?.let { healthCheckHandler.removeCallbacks(it) }
        proxyDiscoveryRunnable = null
    }

    /**
     * Single proxy availability check used by the discovery polling.
     */
    private fun checkProxyAvailability() {
        probe(expectedPorts(), 1000) { open ->
            if (open != null && _state != TorState.CONNECTED) connectedOn(open)
        }
    }

    /**
     * Check if any InviZible variant (Pro or Lite) is installed on the device.
     */
    fun isInviZibleInstalled(context: Context): Boolean {
        return INVIZIBLE_PACKAGES.any { pkg ->
            try {
                context.packageManager.getPackageInfo(pkg, 0)
                true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }
        }
    }

    /**
     * Get the first installed InviZible package name, or null if none installed.
     */
    fun getInstalledInviZiblePackage(context: Context): String? {
        return INVIZIBLE_PACKAGES.firstOrNull { pkg ->
            try {
                context.packageManager.getPackageInfo(pkg, 0)
                true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }
        }
    }

    /**
     * Get a display name for an InviZible package.
     */
    fun getInviZibleDisplayName(packageName: String): String {
        return when (packageName) {
            INVIZIBLE_PRO_GP_PACKAGE, INVIZIBLE_PRO_FDROID_PACKAGE -> "InviZible Pro"
            INVIZIBLE_LITE_PACKAGE -> "InviZible Lite"
            else -> "InviZible"
        }
    }

    /**
     * Open the app store to install InviZible Pro or Lite.
     */
    fun openInviZibleInstallPage(context: Context, lite: Boolean = false) {
        val marketUri = if (lite) INVIZIBLE_LITE_MARKET_URI else INVIZIBLE_PRO_MARKET_URI
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(marketUri))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: Exception) {
            // Fall back to F-Droid web page (Pro only)
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(INVIZIBLE_FDROID_URI))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (e2: Exception) {
                Log.e(TAG, "Failed to open InviZible install page", e2)
            }
        }
    }

    /**
     * Open the installed InviZible app directly.
     * Returns true if the app was opened successfully.
     */
    fun openInviZibleApp(context: Context): Boolean {
        val installedPackage = getInstalledInviZiblePackage(context) ?: return false
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(installedPackage)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open InviZible app", e)
            false
        }
    }

    /**
     * Connect to Tor: use a proxy that already listens on the usual port, from whatever
     * app, and only otherwise ask InviZible to start.
     *
     * @param openInviZible Also bring up InviZible's own screen, for the versions that
     *        ignore the start request. Only pass true when the user just tapped
     *        something: opening another app by itself, at launch, is not acceptable.
     * @param onComplete Called on the main thread. Not called when [stop], [cleanup], a
     *        STATUS_OFF broadcast or another start came first.
     */
    fun start(context: Context, openInviZible: Boolean = false, onComplete: ((Boolean) -> Unit)? = null) {
        if (_state == TorState.STARTING || _state == TorState.CONNECTED) {
            Log.d(TAG, "Tor is already ${_state.name}")
            onComplete?.invoke(_state == TorState.CONNECTED)
            return
        }

        // Reset shutdown flag when starting
        isShuttingDown = false
        _errorMessage = null

        val appContext = context.applicationContext
        // Also when a proxy already runs: cleanup() removed the receiver at the last disconnect
        registerInviZibleStatusReceiver(appContext)
        probe(expectedPorts(), 2000) { open ->
            if (open != null && !isConnected()) connectedOn(open)
            when {
                isConnected() -> onComplete?.invoke(true)
                // Another start() got here first and is waiting for InviZible
                _state == TorState.STARTING -> Unit
                else -> startInviZible(appContext, openInviZible, onComplete)
            }
        }
    }

    private fun startInviZible(context: Context, openInviZible: Boolean, onComplete: ((Boolean) -> Unit)?) {
        val installedPackage = getInstalledInviZiblePackage(context)
        if (installedPackage == null) {
            Log.w(TAG, "No Tor proxy is running and no InviZible app is installed")
            _socksPort = -1
            _httpPort = -1
            _errorMessage = "InviZible is not installed. Please install InviZible Pro or Lite to use Tor."
            notifyStateChange(TorState.INVIZIBLE_NOT_INSTALLED)
            onComplete?.invoke(false)
            return
        }

        notifyStateChange(TorState.STARTING)

        try {
            val intent = Intent(ACTION_START_TOR)
            intent.setPackage(installedPackage)
            intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            context.sendBroadcast(intent)
            Log.d(TAG, "Sent start request to ${getInviZibleDisplayName(installedPackage)}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start InviZible Pro", e)
            _errorMessage = e.message ?: "Failed to start InviZible Pro"
            notifyStateChange(TorState.ERROR)
            onComplete?.invoke(false)
            return
        }
        if (openInviZible) openInviZibleApp(context)

        // Not every version answers with a status, so the port is looked at every few seconds, see
        // [startProxyDiscovery]. The user may still have to touch "Start" there, and Tor needs a while.
        onStarted = onComplete
        isAsked = true
        val startedIn = generation.get()
        runLater(START_LIMIT) {
            if (generation.get() == startedIn && isAsked) {
                isAsked = false
                if (_state == TorState.STARTING) checkTorConnection(DEFAULT_TOR_SOCKS_PORT, DEFAULT_TOR_HTTP_PORT)
            }
        }
    }

    /**
     * Become CONNECTED if a proxy answers on a local port, and leave STARTING if not.
     *
     * A port from a broadcast is only used when nothing answers where Tor is known or
     * expected to be. Otherwise any app could open a port of its own, report it here
     * and receive the traffic meant for a Tor that is running.
     *
     * While the user has just asked for Tor it stays STARTING: see [START_LIMIT].
     */
    private fun checkTorConnection(port: Int, httpPort: Int) {
        val knownPort = verifiedPort
        probe((expectedPorts() + port).distinct(), 2000) { open ->
            if (verifiedPort != knownPort) {
                // Another probe found Tor in the meantime, so that port goes first now
                checkTorConnection(port, httpPort)
                return@probe
            }
            if (open != null) {
                connectedOn(open, if (open == port) httpPort else DEFAULT_TOR_HTTP_PORT)
            } else if (_state == TorState.STARTING && !isAsked) {
                Log.w(TAG, "No Tor proxy on port $port")
                _errorMessage = "Please open InviZible and start Tor in proxy mode"
                notifyStateChange(TorState.ERROR)
            }
        }
    }

    /**
     * Register a broadcast receiver for InviZible Pro status updates.
     *
     * Always with the application context: this outlives the activity or service that
     * asked for it, and [cleanup] has to unregister with the same context.
     */
    private fun registerInviZibleStatusReceiver(context: Context) {
        if (invizibleStatusReceiver != null) return

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == ACTION_STATUS) onStatusBroadcast(intent)
            }
        }
        val filter = IntentFilter(ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Use RECEIVER_EXPORTED to receive broadcasts from InviZible Pro (external app)
            context.applicationContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.applicationContext.registerReceiver(receiver, filter)
        }
        invizibleStatusReceiver = receiver
    }

    /**
     * A status broadcast. Every app on the device can send one, so "ON" is only a hint
     * to look at a local port.
     */
    @VisibleForTesting
    internal fun onStatusBroadcast(intent: Intent) {
        when (val status = intent.getStringExtra(EXTRA_STATUS)) {
            STATUS_ON -> {
                val port = intent.getIntExtra(EXTRA_SOCKS_PROXY_PORT, DEFAULT_TOR_SOCKS_PORT)
                val httpPort = intent.getIntExtra(EXTRA_HTTP_PROXY_PORT, DEFAULT_TOR_HTTP_PORT)
                if (port !in 1..65535) {
                    Log.w(TAG, "Ignoring a Tor status with an invalid port")
                    return
                }
                Log.d(TAG, "Tor reported ON, checking local port $port")
                checkTorConnection(port, httpPort)
            }
            STATUS_OFF -> {
                generation.incrementAndGet()
                _socksPort = -1
                _httpPort = -1
                Log.d(TAG, "InviZible Pro stopped")
                notifyStateChange(TorState.STOPPED)
            }
            STATUS_STARTING -> {
                Log.d(TAG, "InviZible Pro is starting...")
                notifyStateChange(TorState.STARTING)
            }
            else -> Log.d(TAG, "Tor status: $status")
        }
    }

    /**
     * Stop listening for InviZible Pro status updates.
     * Note: This doesn't stop InviZible Pro itself - the user controls InviZible Pro separately.
     */
    fun stop() {
        Log.d(TAG, "Stopping Tor manager...")
        generation.incrementAndGet()
        _socksPort = -1
        verifiedPort = -1
        _httpPort = -1
        _errorMessage = null
        notifyStateChange(TorState.STOPPED)
        Log.d(TAG, "Tor manager stopped")
    }

    /**
     * Unregister the InviZible Pro status receiver.
     * Call this when the app is being destroyed.
     */
    fun cleanup(context: Context) {
        // Drops the result of every probe that is still running
        isShuttingDown = true
        generation.incrementAndGet()
        verifiedPort = -1

        stopHealthCheck()
        stopProxyDiscovery()

        invizibleStatusReceiver?.let {
            try {
                context.applicationContext.unregisterReceiver(it)
            } catch (e: Exception) {
                Log.w(TAG, "Error unregistering InviZible Pro receiver", e)
            }
            invizibleStatusReceiver = null
        }
    }

    /**
     * Initialize and check for InviZible Pro status.
     * Call this when the app starts to detect if InviZible Pro is already running.
     *
     * CRITICAL: This ALWAYS performs a socket check to ensure instantaneous leak detection.
     * UI components handle rapid state transitions via debouncing.
     */
    fun initialize(context: Context) {
        // Register receiver first (even if InviZible check fails, the socket check will run)
        registerInviZibleStatusReceiver(context)

        // Reset shutdown flag
        isShuttingDown = false

        // Socket check is the source of truth for proxy detection.
        // Check the proxy port FIRST, then determine state based on the result.
        // This ensures instant detection of any running Tor proxy (InviZible, Orbot, etc.)
        // without requiring an app restart.
        checkProxyAndSetInitialState(context)
    }

    /**
     * Check if a Tor SOCKS proxy is running, then set the appropriate initial state.
     * This defers the InviZible install check until AFTER the socket check completes,
     * preventing the race condition where INVIZIBLE_NOT_INSTALLED was set before
     * the async socket check could detect a running proxy.
     */
    private fun checkProxyAndSetInitialState(context: Context) {
        val appContext = context.applicationContext
        probe(expectedPorts(), 1000) { open ->
            if (open != null) {
                // Proxy is running - mark as connected regardless of which app provides it
                if (_state != TorState.CONNECTED) connectedOn(open)
            } else if (_state != TorState.CONNECTED && _state != TorState.STARTING) {
                // No proxy running - check if InviZible is installed to determine state
                if (isInviZibleInstalled(appContext)) {
                    notifyStateChange(TorState.STOPPED)
                } else {
                    _socksPort = -1
                    _httpPort = -1
                    notifyStateChange(TorState.INVIZIBLE_NOT_INSTALLED)
                }
            }
        }

        // Also request status via broadcast (backup for broadcast-based detection)
        try {
            getInstalledInviZiblePackage(context)?.let { pkg ->
                val intent = Intent(ACTION_STATUS)
                intent.setPackage(pkg)
                context.sendBroadcast(intent)
                Log.d(TAG, "Requested status from ${getInviZibleDisplayName(pkg)}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to request InviZible status", e)
        }
    }

    /**
     * Request current status from InviZible Pro.
     * InviZible Pro will respond with a STATUS broadcast.
     */
    fun requestTorStatus(context: Context) {
        // Send status request to whichever InviZible variant is installed
        try {
            getInstalledInviZiblePackage(context)?.let { pkg ->
                val intent = Intent(ACTION_STATUS)
                intent.setPackage(pkg)
                context.sendBroadcast(intent)
                Log.d(TAG, "Requested status from ${getInviZibleDisplayName(pkg)}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to request InviZible status", e)
        }

        // Also check the socket as a fallback - this is the most reliable way to detect Tor status
        val ports = if (isConnected()) listOf(_socksPort) else expectedPorts()
        probe(ports, 1000) { open ->
            if (open != null) {
                if (_state != TorState.CONNECTED) connectedOn(open)
            } else if (_state == TorState.STARTING || (_state == TorState.CONNECTED && _socksPort in ports)) {
                Log.d(TAG, "Tor socket check failed - marking as stopped")
                _socksPort = -1
                _httpPort = -1
                notifyStateChange(TorState.STOPPED)
            }
        }
    }

    /**
     * Get a user-friendly status message for the current state.
     * NOTE: This returns raw English strings for logging/debugging.
     * The screens get their words from RouteUiState.
     */
    fun getStatusMessage(): String {
        return when (_state) {
            TorState.STOPPED -> "Tor is not active"
            TorState.STARTING -> "Connecting to Tor network..."
            TorState.CONNECTED -> "Connected via Tor"
            TorState.ERROR -> _errorMessage ?: "Connection error"
            TorState.INVIZIBLE_NOT_INSTALLED -> "InviZible app required"
        }
    }

    /**
     * Get a detailed status string including connection info.
     * NOTE: This returns raw English strings for logging/debugging.
     * The screens get their words from RouteUiState.
     */
    fun getDetailedStatus(): String {
        return when (_state) {
            TorState.CONNECTED -> "SOCKS5 proxy at $LOOPBACK:$_socksPort"
            TorState.STARTING -> "Establishing connection..."
            TorState.ERROR -> _errorMessage ?: "Unknown error occurred"
            TorState.STOPPED -> "Tap to connect"
            TorState.INVIZIBLE_NOT_INSTALLED -> "Install InviZible from Play Store or F-Droid"
        }
    }

    /**
     * Check if Tor is currently running and connected via InviZible Pro.
     */
    fun isConnected(): Boolean {
        return _state == TorState.CONNECTED && _socksPort > 0
    }

    /**
     * Get the SOCKS proxy host. Always this device.
     */
    fun getProxyHost(): String = LOOPBACK

    /**
     * Get the SOCKS proxy port, or -1 if not connected.
     */
    fun getProxyPort(): Int = if (isConnected()) _socksPort else -1

    /**
     * Restart Tor (request InviZible Pro to restart).
     */
    fun restart(context: Context, onComplete: ((Boolean) -> Unit)? = null) {
        stop()
        start(context, onComplete = onComplete)
    }
}
