package com.opensource.i2pradio.ui.state

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.recording.RunPhase
import com.opensource.i2pradio.recording.RunStatus
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.player.RouteSign

/** Which way a connection takes, or why there is none. */
enum class Way(val sign: RouteSign) {
    TOR(RouteSign.TOR),
    I2P(RouteSign.I2P),
    PROXY(RouteSign.PROXY),
    DIRECT(RouteSign.DIRECT),
    BLOCKED(RouteSign.BLOCKED),

    /** An .i2p address that a rule sends into Tor, which cannot open it. */
    NEEDS_I2P(RouteSign.BLOCKED);

    /** What the aerial shows. A blocked way has no network, and the sign says no entry. */
    val network
        get() = when (this) {
            TOR, BLOCKED -> ProxyType.TOR
            I2P, NEEDS_I2P -> ProxyType.I2P
            PROXY -> ProxyType.CUSTOM
            DIRECT -> ProxyType.NONE
        }

    /** Tor and I2P hide the listener alike. A proxy hides the address from the station but sees it itself. */
    fun isLessProtectedThan(other: Way) = protection < other.protection

    // Nothing is sent on a way that does not work.
    private val protection get() = if (hides || !works) 2 else if (this == PROXY) 1 else 0

    val hides get() = this == TOR || this == I2P
    val works get() = this != BLOCKED && this != NEEDS_I2P
}

val StreamRoute.way: Way
    get() = when (this) {
        is StreamRoute.Direct -> Way.DIRECT
        is StreamRoute.Blocked -> Way.BLOCKED
        is StreamRoute.Proxied -> when (type) {
            ProxyType.TOR -> Way.TOR
            ProxyType.I2P -> Way.I2P
            ProxyType.CUSTOM -> Way.PROXY
            ProxyType.NONE -> error("A proxied route has a proxy type")
        }
    }

/**
 * Whether nobody on this way can read or change what is sent, by the rule of [StreamRouter.isEncrypted]:
 * Tor and I2P only cover their own addresses. Null if nothing is sent, or if the scheme does not tell.
 */
fun Way.encrypts(url: String): Boolean? = when {
    !works -> null
    hides && network == StreamRouter.pinToNetwork(ProxyType.NONE, ProxySettings(), url).first -> true
    url.trim().startsWith("https:", ignoreCase = true) -> true
    url.trim().startsWith("http:", ignoreCase = true) -> false
    else -> null
}

/** What the menu of a station says about its [way]. */
@Immutable
data class RouteTold(
    val way: Way, val sign: RouteSign, val title: Say,
    /** False if nothing would be sent now. */
    val works: Boolean,
    /** Green, and "Through Tor": only while the station plays that way. */
    val hidden: Boolean,
    val encrypted: Boolean?
)

fun RouteUiState.told(station: RadioStation, current: Boolean): RouteTold {
    val way = wayOf(station, current)
    val plays = current && now?.doing == Doing.PLAYING
    val missing = if (plays || !way.works) null else (inputs.decide(station) as? StreamRoute.Blocked)?.reason
    val works = way.works && missing == null
    return RouteTold(
        way, if (works) way.sign else RouteSign.BLOCKED,
        when {
            plays && way == Way.TOR -> Say(R.string.sheet_through_tor)
            plays && way == Way.I2P -> Say(R.string.sheet_through_i2p)
            plays && way == Way.PROXY -> Say(R.string.sheet_through_proxy)
            missing == BlockReason.TOR_NOT_CONNECTED -> Say(R.string.route_tor_required)
            missing == BlockReason.GLOBAL_PROXY_NOT_CONFIGURED -> Say(R.string.route_proxy_required)
            way == Way.NEEDS_I2P -> Say(R.string.player_needs_i2p)
            // Nothing sees the address while nothing is connected.
            way == Way.DIRECT && !plays -> Say(R.string.way_direct)
            else -> way.willUse
        },
        works, plays && way.hides, if (works) way.encrypts(station.streamUrl) else null
    )
}

/**
 * The rule for the whole app, one of five, and the flags it is stored as. Contradicting flags, which
 * old versions could leave behind, count as in [StreamRouter.decide].
 */
enum class AppRule(val flags: ForceFlags) {
    NONE(ForceFlags()),
    TOR(ForceFlags(torAll = true)),
    TOR_AND_I2P(ForceFlags(torExceptI2P = true)),
    PROXY(ForceFlags(customProxy = true)),
    PROXY_TOR_AND_I2P(ForceFlags(customProxyExceptTorI2P = true));

    val needsTor get() = this == TOR || this == TOR_AND_I2P
    val usesProxy get() = this == PROXY || this == PROXY_TOR_AND_I2P

    /** Whether a station that goes this [way] does what the rule says. */
    fun covers(way: Way) = when (this) {
        NONE -> false
        TOR -> way == Way.TOR
        TOR_AND_I2P -> way.hides
        PROXY -> way == Way.PROXY
        PROXY_TOR_AND_I2P -> way == Way.PROXY || way.hides
    }

    companion object {
        fun of(force: ForceFlags) = when {
            force.torAll -> TOR
            force.torExceptI2P -> TOR_AND_I2P
            force.customProxy -> PROXY
            force.customProxyExceptTorI2P -> PROXY_TOR_AND_I2P
            else -> NONE
        }
    }
}

/**
 * What a scheduled recording may be connected through now. Null while it only waits: without its
 * Tor or its proxy it sends nothing.
 */
val RunStatus.way: Way?
    get() = if (phase == RunPhase.WAITING_FOR_ROUTE) null else when (network) {
        null -> null
        ProxyType.NONE -> Way.DIRECT
        ProxyType.TOR -> Way.TOR
        ProxyType.I2P -> Way.I2P
        ProxyType.CUSTOM -> Way.PROXY
    }

/** Of several [recordings] the one to be named: what breaks the rule first, then what is seen by the most. */
fun AppRule.toBeNamed(recordings: List<Way>): Way? =
    recordings.minWithOrNull(compareBy<Way> { covers(it) }.thenComparator { a, b -> if (a.isLessProtectedThan(b)) -1 else if (b.isLessProtectedThan(a)) 1 else 0 })

/** What the chosen station does about its route. */
enum class Doing { NOTHING, CONNECTING, PLAYING, REFUSED }

/** The chosen station, as far as the route strip needs it. */
@Immutable
data class RouteNow(
    val station: String, val way: Way, val doing: Doing,
    /** Why, while it is refused. */
    val refusal: BlockReason? = null
)

/**
 * How the app reaches the network. The answers come from [StreamRouter], the same code that
 * connects, and from the route the service really uses. Asking never causes a request.
 */
@Immutable
data class RouteUiState(
    val inputs: RouteInputs = RouteInputs(),
    val tor: TorState = TorState.STOPPED,
    /** Null while no station is chosen. */
    val now: RouteNow? = null,
    /** How a recording is connected, see [toBeNamed]. It can keep the route from before a rule was chosen. */
    val recording: Way? = null
) {
    val rule = AppRule.of(inputs.force)

    /** Changes when a search would go another way, or could go at all again. */
    internal val directoryRoute = inputs.decide(ProxyType.NONE, ProxySettings(), "https://directory.invalid/")

    /** Tor runs and no rule asks for it. Then it is the second way to the Tor and I2P directory. */
    internal val torBeside = rule == AppRule.NONE && inputs.tor.connected

    /** How searches and the lists of the directories travel. */
    val directory = directoryRoute.way

    /**
     * What a list says about [station]: the way it takes when it is played. It keeps that way
     * while Tor or the proxy is missing, and only the [current] station says that it is blocked.
     * While that one plays, it is the way it really goes.
     */
    fun wayOf(station: RadioStation, current: Boolean = false): Way {
        if (current && now?.doing == Doing.PLAYING) return now.way
        val isI2P = StreamRouter.pinToNetwork(ProxyType.NONE, ProxySettings(), station.streamUrl).first == ProxyType.I2P
        // Also while Tor is down: starting Tor would not help this station.
        if (rule == AppRule.TOR && isI2P) return Way.NEEDS_I2P
        if (current && now?.doing == Doing.REFUSED) return Way.BLOCKED
        val route = inputs.decide(station)
        return when ((route as? StreamRoute.Blocked)?.reason) {
            BlockReason.TOR_NOT_CONNECTED -> Way.TOR
            BlockReason.GLOBAL_PROXY_NOT_CONFIGURED -> Way.PROXY
            else -> route.way
        }
    }

    /** The one line of the app that says where the traffic goes. [browsing] also covers the searches. */
    fun strip(browsing: Boolean = false): RouteStrip {
        val doing = now?.doing ?: Doing.NOTHING
        val way = now?.way
        val playing = now?.takeIf { it.doing == Doing.PLAYING }
        val searches = if (browsing && directory == Way.DIRECT) Say(R.string.route_searches_direct) else null
        val exposed = if (recording == Way.DIRECT) Say(R.string.route_recording_direct) else searches
        // What goes on although new streams are blocked, the most visible first.
        val running = when {
            playing == null || recording == Way.DIRECT && playing.way != Way.DIRECT ->
                recording?.let { exposed ?: Say(R.string.route_recording_on) }
            else -> nowPlaying(playing)
        }

        // What stops the whole app comes first, then the one station.
        when ((directoryRoute as? StreamRoute.Blocked)?.reason) {
            BlockReason.TOR_NOT_CONNECTED -> return torMissing(
                if (running == null) R.string.route_tor_required else R.string.route_tor_required_others, running
            )
            null -> Unit
            else -> return blocked(
                if (running == null) R.string.route_proxy_required else R.string.route_proxy_required_others,
                running ?: Say(R.string.route_nothing_sent), StripAction.SET_UP_PROXY
            )
        }
        // One that needs I2P sends nothing, and everything else still goes by the rule.
        if (doing == Doing.REFUSED && now?.refusal != BlockReason.I2P_NEEDED) return when (now?.refusal) {
            // Nothing answered at Tor's port, whatever TorManager still believes.
            BlockReason.TOR_NOT_CONNECTED ->
                if (directory == Way.TOR) torMissing(
                    if (running == null) R.string.route_tor_required else R.string.route_tor_required_others, running
                )
                else torMissing(R.string.route_tor_failed, exposed ?: running)
            // Not "Nothing was sent": without a rule the station's logo may have been loaded.
            else -> blocked(R.string.route_station_invalid, exposed, StripAction.EDIT_STATION)
        }
        if (doing == Doing.CONNECTING && way?.works == true) return RouteStrip(
            StripLook.CONNECTING, RouteSign.CONNECTING,
            Say(
                when (way) {
                    Way.TOR -> R.string.route_connecting_tor
                    Way.I2P -> R.string.route_connecting_i2p
                    Way.PROXY -> R.string.route_connecting_proxy
                    else -> if (rule == AppRule.NONE) R.string.row_connecting else R.string.route_connecting_direct
                }
            ),
            exposed ?: Say(R.string.route_connecting_detail)
        )

        // A rule that was chosen while something runs another way does not protect it yet.
        val ruled = rule != AppRule.NONE && listOfNotNull(playing?.way, recording).all(rule::covers)
        if (ruled) return ruleStrip()

        // Under a rule new streams do not choose their own route. Then only what differs is named.
        val apart = recording?.takeUnless { rule == AppRule.NONE || rule.covers(it) }?.let { Say(R.string.route_recording_on) }
        if (playing != null) {
            val others = exposed ?: apart ?: if (rule == AppRule.NONE) Say(R.string.route_others_own) else null
            return when (playing.way) {
                Way.TOR, Way.I2P -> RouteStrip(StripLook.QUIET, playing.way.sign, nowPlaying(playing), others, signHides = true)
                Way.PROXY -> RouteStrip(
                    StripLook.QUIET, RouteSign.PROXY, nowPlaying(playing),
                    exposed ?: apart ?: Say(R.string.route_proxy_detail)
                )
                // The usual thing. The sheet says who sees the address.
                else -> if (rule == AppRule.NONE) RouteStrip(StripLook.QUIET, RouteSign.DIRECT, Say(R.string.route_direct), Say(R.string.route_others_own))
                // From before the rule was chosen, so it is not what the person asked for.
                else RouteStrip(
                    StripLook.DIRECT, RouteSign.DIRECT, nowPlaying(playing),
                    searches ?: Say(R.string.route_direct_detail, playing.station)
                )
            }
        }
        // Beside a Tor or I2P station it still has to be said.
        if (recording == Way.DIRECT) return if (rule == AppRule.NONE && (way ?: Way.DIRECT) == Way.DIRECT) RouteStrip(
            StripLook.QUIET, RouteSign.DIRECT, Say(R.string.route_recording_on), Say(R.string.route_nothing_playing)
        ) else RouteStrip(
            StripLook.DIRECT, RouteSign.DIRECT, Say(R.string.route_recording_direct), Say(R.string.route_nothing_playing)
        )
        // "Everything through Tor" would be false, and so would "Each station uses its own route".
        if (rule != AppRule.NONE && recording != null) return RouteStrip(
            StripLook.QUIET, recording.sign, Say(R.string.route_recording_on), Say(R.string.route_nothing_playing)
        )
        // Without a rule Tor stations then try the usual port of any Tor app.
        if (tor == TorState.ERROR && inputs.torIntegrationEnabled) return RouteStrip(
            StripLook.QUIET, RouteSign.OWN, Say(R.string.route_tor_failed), exposed ?: Say(R.string.route_tor_failed_detail)
        )
        return RouteStrip(
            StripLook.QUIET, RouteSign.OWN, Say(R.string.route_own), exposed ?: running ?: Say(R.string.route_nothing_playing)
        )
    }

    /**
     * Whether [strip] has to be seen without being asked for: a rule was chosen, something is blocked, the
     * address is visible against the rule, or a recording shows it beside a station that hides it. Otherwise the player and the settings say how the app connects.
     */
    val needsStrip: Boolean
        get() = rule != AppRule.NONE || recording == Way.DIRECT && now != null && now.way != Way.DIRECT || strip().let {
            it.look == StripLook.BLOCKED || it.look == StripLook.DIRECT || it.title.id == R.string.route_tor_starting
        }

    /**
     * The strip when the radio stands beside it and says itself how the station travels. Then it
     * only has what goes for the whole app, unless something is wrong or a rule is not kept yet.
     */
    fun stripBesidePlayer(browsing: Boolean = false): RouteStrip {
        val whole = strip(browsing)
        val station = now?.takeIf { it.doing == Doing.PLAYING || it.doing == Doing.CONNECTING } ?: return whole
        if (directoryRoute is StreamRoute.Blocked || rule != AppRule.NONE && !rule.covers(station.way)) return whole
        val app = copy(now = null).strip(browsing)
        // Something does play.
        return if (app.detail?.id == R.string.route_nothing_playing) app.copy(detail = null) else app
    }

    private fun ruleStrip(): RouteStrip = when (rule) {
        AppRule.TOR -> RouteStrip(StripLook.PROTECTED, RouteSign.TOR, Say(R.string.route_all_tor))
        AppRule.TOR_AND_I2P -> RouteStrip(StripLook.PROTECTED, RouteSign.TOR, Say(R.string.route_all_tor_i2p))
        else -> RouteStrip(
            StripLook.QUIET, RouteSign.PROXY,
            Say(if (rule == AppRule.PROXY) R.string.route_all_proxy else R.string.route_all_proxy_except),
            inputs.globalCustomProxy?.let { Say(R.string.route_proxy_unchecked, it.host.trim(), it.port.toString()) }
        )
    }

    private fun blocked(title: Int, detail: Say?, action: StripAction) =
        RouteStrip(StripLook.BLOCKED, RouteSign.BLOCKED, Say(title), detail, action)

    /** [detail] is what goes on without Tor. "Nothing was sent" is only true if nothing does. */
    private fun torMissing(title: Int, detail: Say? = null) = when (tor) {
        TorState.STARTING -> RouteStrip(
            StripLook.CONNECTING, RouteSign.CONNECTING, Say(R.string.route_tor_starting),
            detail ?: Say(if (directory.works) R.string.route_nothing_sent else R.string.route_tor_starting_detail)
        )
        TorState.INVIZIBLE_NOT_INSTALLED ->
            blocked(title, detail ?: Say(R.string.route_invizible_missing), StripAction.INSTALL_INVIZIBLE)
        else -> blocked(title, detail ?: Say(R.string.route_nothing_sent), StripAction.START_TOR)
    }

    private fun nowPlaying(now: RouteNow) = Say(
        when (now.way) {
            Way.TOR -> R.string.route_now_tor
            Way.I2P -> R.string.route_now_i2p
            Way.PROXY -> R.string.route_now_proxy
            else -> R.string.route_now_direct
        }
    )
}

/** A time of day in a [Say], on the wall clock. The screen writes it as the phone does. */
@Immutable
data class At(val millis: Long)

/**
 * A sentence for the screen, chosen without a Context so that it can be tested. An argument is a
 * name or a number as text, a time, or another sentence.
 */
@Immutable
data class Say(@param:StringRes val id: Int, val args: List<Any> = emptyList()) {
    constructor(@StringRes id: Int, vararg args: Any) : this(id, args.toList())
}

enum class StripLook {
    /** Filled green. Only when the rule of the app protects everything. */
    PROTECTED,
    QUIET,
    /** Outlined: the station sees the IP address. */
    DIRECT,
    /** Dashed. */
    CONNECTING,
    BLOCKED
}

enum class StripAction(@param:StringRes val label: Int) {
    START_TOR(R.string.route_start_tor),
    INSTALL_INVIZIBLE(R.string.route_install),
    SET_UP_PROXY(R.string.route_set_up),
    EDIT_STATION(R.string.route_edit),
    // Only on the player: what a station needs that could not be played.
    TRY_AGAIN(R.string.sheet_try_again),
    NEXT_STATION(R.string.player_next_station)
}

@Immutable
data class RouteStrip(
    val look: StripLook,
    val sign: RouteSign,
    val title: Say,
    val detail: Say? = null,
    val action: StripAction? = null,
    /** The sign is green, because the playing station is hidden. */
    val signHides: Boolean = false
) {
    /** Whether the second line may fold away while a list scrolls. */
    val folds get() = look == StripLook.QUIET &&
        detail?.id !in setOf(
            R.string.route_searches_direct, R.string.route_recording_direct, R.string.route_recording_on, R.string.player_proxy
        )
}
