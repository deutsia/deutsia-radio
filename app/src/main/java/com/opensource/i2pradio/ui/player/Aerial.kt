package com.opensource.i2pradio.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

enum class RouteSign { TOR, I2P, PROXY, DIRECT, OWN, CONNECTING, BLOCKED }

val ProxyType.sign
    get() = when (this) {
        ProxyType.TOR -> RouteSign.TOR
        ProxyType.I2P -> RouteSign.I2P
        ProxyType.CUSTOM -> RouteSign.PROXY
        ProxyType.NONE -> RouteSign.DIRECT
    }

/**
 * The sign alone. The word always stands beside it, so it says nothing to TalkBack.
 * Only [RouteSign.BLOCKED] needs [cut], the colour behind it.
 */
@Composable
fun RouteSignIcon(sign: RouteSign, size: Dp, color: Color, cut: Color = Color.Unspecified, modifier: Modifier = Modifier) {
    val drawn = drawnSign(sign, size <= 20.dp)
    Canvas(modifier.size(size)) { routeSign(sign, drawn, center, this.size.width / 2, color, cut) }
}

@Composable
private fun drawnSign(sign: RouteSign, small: Boolean): Painter? = when (sign) {
    RouteSign.TOR -> painterResource(if (small) R.drawable.ic_route_tor_small else R.drawable.ic_route_tor)
    RouteSign.I2P -> painterResource(if (small) R.drawable.ic_route_i2p_small else R.drawable.ic_route_i2p)
    else -> null
}

/** [cut] is what lies behind the sign. */
private fun DrawScope.routeSign(
    sign: RouteSign, drawn: Painter?, at: Offset, r: Float, color: Color, cut: Color
) {
    val line = Stroke(r * 0.3f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (sign) {
        RouteSign.TOR, RouteSign.I2P -> translate(at.x - r, at.y - r) {
            with(drawn!!) { draw(Size(r * 2, r * 2), colorFilter = ColorFilter.tint(color)) }
        }
        RouteSign.DIRECT -> drawCircle(color, r * 0.68f, at)
        RouteSign.PROXY -> {
            drawLine(color, at - Offset(r * 0.86f, 0f), at + Offset(r * 0.86f, 0f), line.width, line.cap)
            drawRoundRect(
                color, at - Offset(r * 0.52f, r * 0.62f), Size(r * 1.04f, r * 1.24f), CornerRadius(r * 0.2f)
            )
        }
        RouteSign.OWN -> {
            val fork = at - Offset(r * 0.2f, 0f)
            drawLine(color, at - Offset(r * 0.8f, 0f), fork, line.width, line.cap)
            for (side in listOf(-1, 1)) {
                val end = at + Offset(r * 0.63f, r * 0.62f * side)
                drawLine(color, fork, end, line.width, line.cap)
                drawCircle(color, r * 0.3f, end)
            }
        }
        RouteSign.CONNECTING -> {
            val round = (2 * PI * r * 0.8f).toFloat()
            drawCircle(
                color, r * 0.8f, at,
                style = Stroke(r * 0.28f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(round / 10, round / 15)))
            )
        }
        RouteSign.BLOCKED -> {
            drawCircle(color, r * 0.92f, at)
            drawRoundRect(cut, at - Offset(r * 0.53f, r * 0.18f), Size(r * 1.06f, r * 0.36f), CornerRadius(r * 0.14f))
        }
    }
}

/** Where the parts of the raised aerial are, from the top start corner. */
private class AerialPlace(width: Dp, height: Dp, landscape: Boolean) {
    val large = !landscape && height >= 134.dp
    val radius = if (large) 31.dp else if (landscape) minOf(27.dp, height / 2 - 2.dp) else if (height >= 109.dp) 27.dp else 22.dp
    val foot = height + 6.dp
    val tipY = radius + if (large) 19.dp else if (landscape) 2.dp else if (height >= 109.dp) 9.dp else 4.dp
    // On its side the radio keeps the aerial clear of the dial and its bars.
    val tipX = width - if (landscape) 140.dp else if (large) 86.dp else 70.dp
    val footX = tipX - (foot - tipY) * if (landscape) 1.4f else 1 / LEAN
}

/** Text that ends here is clear of the rod, however far down it goes. */
fun aerialFoot(width: Dp, height: Dp, landscape: Boolean = false): Dp = AerialPlace(width, height, landscape).footX

enum class AerialState { UP, CONNECTING, STOPPED, BLOCKED }

data class AerialColors(val rod: Color, val hidden: Color, val blocked: Color, val behind: Color)

/**
 * Where the aerial is on its way from one state to the next. It is kept outside the header, which
 * changes its shape with the state. Opening the player only pulls it out.
 */
@Stable
class AerialMotion internal constructor(network: ProxyType, state: AerialState) {
    /** How much of the rod is out. */
    internal val out = Animatable(reach(state))
    internal val fold = Animatable(if (state == AerialState.BLOCKED) 1f else 0f)

    /** Degrees that the rod is pushed aside when its tip changes. */
    internal val swing = Animatable(0f)
    internal val tip = Animatable(1f)
    internal var network by mutableStateOf(network)
    internal var before by mutableStateOf(network)

    internal suspend fun follow(network: ProxyType, state: AerialState) = coroutineScope {
        launch { out.animateTo(reach(state), SPRING) }
        // It falls. Getting up it is another drawing, which grows.
        if (state == AerialState.BLOCKED) launch { fold.animateTo(1f, SPRING) } else fold.snapTo(0f)
        if (network != this@AerialMotion.network) {
            before = this@AerialMotion.network
            this@AerialMotion.network = network
            tip.snapTo(0f)
            launch { tip.animateTo(1f, tween(300)) }
            launch {
                swing.snapTo(-7f)
                swing.animateTo(0f, SPRING)
            }
        } else if (tip.value < 1f) {
            // A second change of state cut the first one short.
            launch { tip.animateTo(1f, tween(300)) }
            launch { swing.animateTo(0f, SPRING) }
        }
    }

    private companion object {
        val SPRING = spring<Float>(dampingRatio = 0.7f, stiffness = 300f)
        fun reach(state: AerialState) = when (state) {
            AerialState.UP, AerialState.BLOCKED -> 1f
            AerialState.STOPPED -> 0f
            AerialState.CONNECTING -> -0.4f
        }
    }
}

@Composable
fun rememberAerialMotion(network: ProxyType, state: AerialState): AerialMotion {
    val motion = remember { AerialMotion(network, state) }
    LaunchedEffect(network, state) { motion.follow(network, state) }
    return motion
}

/**
 * The aerial between the status bar and the top of the radio, as wide as the screen.
 * Decoration: the words beside it say the same.
 */
@Composable
fun Aerial(
    motion: AerialMotion, state: AerialState, width: Dp, height: Dp, colors: AerialColors,
    modifier: Modifier = Modifier, landscape: Boolean = false,
    /** How much of it the opening of the player lets out. */
    opened: () -> Float = { 1f }
) {
    val network = motion.network
    val drawn = drawnSign(network.sign, small = false)
    val outline = remember(network) { silhouette(network) }
    val before = remember(motion.before) { silhouette(motion.before) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.size(width, height + 10.dp)) {
        // The rod leans the other way in right to left. The signs are letters and drawings, so they never turn round.
        fun x(value: Float) = if (rtl) size.width - value else value
        fun at(px: Float, py: Float) = Offset(x(px), py)
        val top = height.toPx()
        if (state == AerialState.BLOCKED) {
            // It falls on its hinge, from as high as there is room, and lies above the radio.
            val y = top - 17.dp.toPx()
            val hinge = 108.dp.toPx()
            val long = size.width - 66.dp.toPx() - hinge
            val a = (1 - minOf(motion.fold.value, opened())) * 14f * PI / 180
            fun arm(part: Float) = at(hinge + long * part * cos(a).toFloat(), y - long * part * sin(a).toFloat())
            val rod = Path().apply {
                val foot = at(hinge, top + 6.dp.toPx())
                val end = arm(1f - 8.dp.toPx() / long)
                moveTo(foot.x, foot.y)
                lineTo(x(hinge), y)
                lineTo(end.x, end.y)
            }
            drawPath(rod, colors.rod, style = Stroke(12.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val tip = arm(1f) - Offset(0f, 3.dp.toPx())
            drawCircle(colors.behind, 19.dp.toPx(), tip)
            routeSign(RouteSign.BLOCKED, null, tip, 16.8.dp.toPx(), colors.blocked, colors.behind)
            return@Canvas
        }
        val place = AerialPlace(size.width.toDp(), height, landscape)
        val r = place.radius.toPx()
        val foot = Offset(place.footX.toPx(), place.foot.toPx())
        val rod = Offset(place.tipX.toPx(), place.tipY.toPx()) - foot
        val swing = motion.swing.value * PI / 180
        val turned = Offset(
            (rod.x * cos(swing) - rod.y * sin(swing)).toFloat(), (rod.x * sin(swing) + rod.y * cos(swing)).toFloat()
        )
        val thick = (if (place.large) 16 else 14).dp.toPx()
        fun along(f: Float) = (foot + turned * f).let { at(it.x, it.y) }
        val out = minOf(motion.out.value, 1.4f * opened() - 0.4f)
        val reach = 0.52f + 0.48f * out

        if (state == AerialState.CONNECTING) {
            drawLine(colors.rod, along(0f), along(reach), thick, StrokeCap.Round)
            for (f in listOf(0.46f, 0.6f, 0.74f)) if (f > reach + 0.1f) drawCircle(colors.rod, thick * 0.4f, along(f))
            for (i in 0 until 11) {
                val a = 2 * PI * i / 11
                val dot = Offset(cos(a).toFloat(), sin(a).toFloat()) * (r * 0.8f)
                drawCircle(colors.rod, 3.5.dp.toPx(), along(1f) + dot)
            }
            return@Canvas
        }
        val short = out.coerceAtLeast(0f)
        val radius = r * (0.62f + 0.38f * short)
        val nudge = 6.dp.toPx() * (1 - short)
        val end = along(reach)
        val tip = Offset(end.x + if (rtl) -nudge else nudge, end.y - nudge)
        drawLine(colors.rod, along(0f), end, thick, StrokeCap.Round)
        val changed = motion.tip.value
        val shape = between(before, outline, changed)
        val hides = network == ProxyType.TOR || network == ProxyType.I2P
        val color = if (hides && state == AerialState.UP) colors.hidden else colors.rod
        val k = radius / 12
        translate(tip.x - radius, tip.y - radius) {
            scale(k, Offset.Zero) {
                // A clear edge, so that the rod does not grow into the sign. The dot is the end of the rod itself.
                if (hides || changed < 1f) {
                    drawPath(shape, colors.behind)
                    drawPath(shape, colors.behind, style = Stroke(6.dp.toPx() / k, join = StrokeJoin.Round))
                }
            }
        }
        if (network == ProxyType.CUSTOM && changed == 1f) drawCircle(colors.behind, radius * 1.08f, tip)
        if (changed == 1f) routeSign(network.sign, drawn, tip, radius, color, colors.behind)
        else translate(tip.x - radius, tip.y - radius) { scale(k, Offset.Zero) { drawPath(shape, color) } }
    }
}

private const val POINTS = 48

/** The outer edge of a sign as points on a 24 grid, clockwise from the one highest above the middle. */
private fun silhouette(network: ProxyType): List<Offset> {
    val path = when (network) {
        ProxyType.TOR -> PathParser().parsePathString(TOR_OUTLINE).toPath()
        ProxyType.I2P -> PathParser().parsePathString(I2P_OUTLINE).toPath()
        ProxyType.CUSTOM -> Path().apply { addRoundRect(RoundRect(Rect(5.8f, 4.6f, 18.2f, 19.4f), CornerRadius(2.4f))) }
        ProxyType.NONE -> Path().apply { addOval(Rect(3.84f, 3.84f, 20.16f, 20.16f)) }
    }
    val measure = PathMeasure().apply { setPath(path, true) }
    val points = List(POINTS) { measure.getPosition(measure.length * it / POINTS) }
    val turned = (0 until POINTS).sumOf {
        val a = points[it]
        val b = points[(it + 1) % POINTS]
        (a.x * b.y - b.x * a.y).toDouble()
    }
    val clockwise = if (turned > 0) points else points.reversed()
    val first = clockwise.indices.minBy { abs(clockwise[it].x - 12) + clockwise[it].y * 2 }
    return List(POINTS) { clockwise[(first + it) % POINTS] }
}

private fun between(from: List<Offset>, to: List<Offset>, part: Float) = Path().apply {
    for (i in 0 until POINTS) {
        val p = lerp(from[i], to[i], part)
        if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
    }
    close()
}

private val LEAN = tan(36.4 * PI / 180).toFloat()

// The outer edge of ic_route_tor and ic_route_i2p, on the same 24 grid.
private const val TOR_OUTLINE = "M12 22C17.8 22 22.6 19.6 22.6 15.4C22.6 11.9 19.4 10.3 16.7 9" +
    "C15.2 8.3 14.4 7.7 14.2 6.7C14.3 4.7 15.9 1.9 19 .5C15.2 -.1 12.9 1.5 11.9 4C11.1 2.6 9.5 1.5 7 1.5" +
    "C8.9 2.9 9.8 4.7 9.8 6.7C9.6 7.7 8.8 8.3 7.3 9C4.6 10.3 1.4 11.9 1.4 15.4C1.4 19.6 6.2 22 12 22Z"
private const val I2P_OUTLINE = "M6 .5H18C21.5 .5 23.5 2.5 23.5 6V18C23.5 21.5 21.5 23.5 18 23.5" +
    "H6C2.5 23.5 .5 21.5 .5 18V6C.5 2.5 2.5 .5 6 .5Z"
