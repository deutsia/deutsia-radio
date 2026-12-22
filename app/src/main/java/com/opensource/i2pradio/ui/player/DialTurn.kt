package com.opensource.i2pradio.ui.player

import com.opensource.i2pradio.data.ProxyType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/** Where a station sits on the dial, in degrees clockwise from the top. */
object DialScale {
    /** The most ticks that can still be told apart on the smallest dial. */
    const val MAX_TICKS = 40

    fun ticks(stations: Int) = min(stations, MAX_TICKS)

    /** How far a finger turns for one station. */
    fun step(stations: Int) = 360f / ticks(stations).coerceAtLeast(1)

    /** How far through the list the station is. */
    fun place(index: Int, stations: Int) = 360f * index / stations.coerceAtLeast(1)

    /** The shortest way from [from] to [to], between -180 and 180. */
    fun shortest(from: Float, to: Float): Float = ((to - from + 540f).mod(360f)) - 180f
}

/** Sizes that the gesture depends on, in the same unit as the finger positions. */
data class DialSizes(
    val radius: Float,
    /** The dial centre, which is the stop button. */
    val centre: Float,
    /** Around the middle an angle means nothing: a millimetre of movement is half a turn. */
    val dead: Float,
    /** A thumb runs a little past the edge when it turns. Beyond this it has left the dial. */
    val margin: Float,
    /** Movement up to here can still be a tap. */
    val slop: Float
)

/**
 * One finger on the dial, from down to up. Positions are relative to the middle.
 *
 * Free of Android types, so the feel of the dial can be tested with numbers.
 */
class DialTurn(
    private val stations: Int,
    private val start: Int,
    private val sizes: DialSizes,
    private val downX: Float,
    private val downY: Float
) {
    private val step = DialScale.step(stations)

    /** Turning less than this does nothing, so a tap that slips does not change the station. */
    private val rest = min(step * REST_STEPS, MAX_REST)

    private var lastX = downX
    private var lastY = downY
    private var travelled = 0f

    /** Degrees turned so far, clockwise. Not limited to one round. */
    private var turned = 0f

    /** The finger has gone too far for this to be a tap on the centre. */
    val moved: Boolean get() = travelled > sizes.slop

    /** The dial follows the finger and the preview shows. Stays true until the finger lifts. */
    var turning = false
        private set

    /** The finger has left the dial. Letting go there changes nothing. */
    var off = false
        private set

    /** Stations passed, negative to the left. Zero again after turning back. */
    val steps: Int get() = if (turning && !off) exact().roundToInt() else 0

    /** The chosen station. The list is a ring, as it is for Previous and Next. */
    val index: Int get() = if (stations > 0) (start + steps).mod(stations) else start

    /** Where the handle is, counted from its place at the start. It rests on the ticks and leans to the finger. */
    val handle: Float
        get() {
            if (!turning || off) return 0f
            val exact = exact()
            val tick = exact.roundToInt()
            return (tick + (exact - tick) * LEAN) * step
        }

    val downOnCentre: Boolean get() = hypot(downX, downY) <= sizes.centre

    fun moveTo(x: Float, y: Float) {
        travelled = max(travelled, hypot(x - downX, y - downY))
        val distance = hypot(x, y)
        off = distance > sizes.radius + sizes.margin
        // An angle counts only if the finger did not pass the middle on the way, also between two samples.
        if (nearestToMiddle(lastX, lastY, x, y) >= sizes.dead) {
            val angle = DialScale.shortest(degrees(lastX, lastY), degrees(x, y))
            // On the centre a short movement is a large angle, so it counts for less there.
            turned += angle * min(1f, distance / sizes.centre)
        }
        lastX = x
        lastY = y
        if (moved && stations > 1 && abs(turned) >= rest) turning = true
    }

    private fun exact() = turned.sign * max(0f, abs(turned) - rest) / step

    private fun degrees(x: Float, y: Float) = (atan2(y, x) * 180.0 / PI).toFloat()

    private fun nearestToMiddle(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val length = dx * dx + dy * dy
        val t = if (length == 0f) 0f else (-(x1 * dx + y1 * dy) / length).coerceIn(0f, 1f)
        return hypot(x1 + t * dx, y1 + t * dy)
    }

    private companion object {
        /** With half a step to reach the next tick, the first station comes after two steps. */
        const val REST_STEPS = 1.5f

        /** In a short list a step is a long way, so two of them would feel stuck. */
        const val MAX_REST = 18f
        const val LEAN = 0.35f
    }
}

/** What letting go of the dial does. */
enum class DialRelease {
    /** Back on the station that was already chosen. */
    KEEP,
    PLAY,

    /** The new station shows more to others, so it waits for a tap on the centre. */
    ASK
}

/** [playing] and [chosen] are the routes the stations really use, under the app rule. */
fun releaseOf(sameStation: Boolean, playing: ProxyType, chosen: ProxyType): DialRelease = when {
    sameStation -> DialRelease.KEEP
    chosen.isLessProtectedThan(playing) -> DialRelease.ASK
    else -> DialRelease.PLAY
}

/** Tor and I2P hide the listener alike. A proxy hides the address from the station but sees it itself. */
fun ProxyType.isLessProtectedThan(other: ProxyType) = protection < other.protection

private val ProxyType.protection
    get() = when (this) {
        ProxyType.TOR, ProxyType.I2P -> 2
        ProxyType.CUSTOM -> 1
        ProxyType.NONE -> 0
    }
