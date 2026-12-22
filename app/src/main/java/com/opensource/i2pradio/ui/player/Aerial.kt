package com.opensource.i2pradio.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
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
import kotlin.math.tan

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
private class AerialPlace(width: Dp, height: Dp) {
    val large = height >= 134.dp
    val radius = if (large) 31.dp else if (height >= 109.dp) 27.dp else 22.dp
    val foot = height + 6.dp
    val tipY = radius + if (large) 19.dp else if (height >= 109.dp) 9.dp else 4.dp
    val tipX = width - if (large) 86.dp else 70.dp
    val footX = tipX - (foot - tipY) / LEAN
}

/** Text that ends here is clear of the rod, however far down it goes. */
fun aerialFoot(width: Dp, height: Dp): Dp = AerialPlace(width, height).footX

enum class AerialState { UP, CONNECTING, STOPPED, BLOCKED }

data class AerialColors(val rod: Color, val hidden: Color, val blocked: Color, val behind: Color)

/**
 * The aerial between the status bar and the top of the radio, as wide as the screen.
 * Decoration: the words beside it say the same.
 */
@Composable
fun Aerial(route: ProxyType, state: AerialState, width: Dp, height: Dp, colors: AerialColors, modifier: Modifier = Modifier) {
    val drawn = drawnSign(route.sign, small = false)
    val outline = remember(route) {
        when (route) {
            ProxyType.TOR -> PathParser().parsePathString(TOR_OUTLINE).toPath()
            ProxyType.I2P -> PathParser().parsePathString(I2P_OUTLINE).toPath()
            else -> null
        }
    }
    val out by animateFloatAsState(
        if (state == AerialState.STOPPED) 0f else 1f, spring(dampingRatio = 0.7f, stiffness = 300f), label = "aerial"
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.size(width, height + 10.dp)) {
        // The rod leans the other way in right to left. The signs are letters and drawings, so they never turn round.
        fun x(value: Float) = if (rtl) size.width - value else value
        fun at(px: Float, py: Float) = Offset(x(px), py)
        val top = height.toPx()
        if (state == AerialState.BLOCKED) {
            val y = top - 17.dp.toPx()
            val rod = Path().apply {
                moveTo(x(108.dp.toPx()), top + 6.dp.toPx())
                lineTo(x(108.dp.toPx()), y)
                lineTo(x(size.width - 74.dp.toPx()), y)
            }
            drawPath(rod, colors.rod, style = Stroke(12.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val tip = at(size.width - 66.dp.toPx(), y - 3.dp.toPx())
            drawCircle(colors.behind, 19.dp.toPx(), tip)
            routeSign(RouteSign.BLOCKED, null, tip, 16.8.dp.toPx(), colors.blocked, colors.behind)
            return@Canvas
        }
        val place = AerialPlace(size.width.toDp(), height)
        val r = place.radius.toPx()
        val foot = place.foot.toPx()
        val tipY = place.tipY.toPx()
        val tipX = place.tipX.toPx()
        val footX = place.footX.toPx()
        val thick = (if (place.large) 16 else 14).dp.toPx()
        fun along(f: Float) = at(footX + (tipX - footX) * f, foot + (tipY - foot) * f)

        if (state == AerialState.CONNECTING) {
            drawLine(colors.rod, along(0f), along(0.3f), thick, StrokeCap.Round)
            for (f in listOf(0.46f, 0.6f, 0.74f)) drawCircle(colors.rod, thick * 0.4f, along(f))
            for (i in 0 until 11) {
                val a = 2 * PI * i / 11
                val dot = Offset(kotlin.math.cos(a).toFloat(), kotlin.math.sin(a).toFloat()) * (r * 0.8f)
                drawCircle(colors.rod, 3.5.dp.toPx(), along(1f) + dot)
            }
            return@Canvas
        }
        val reach = 0.52f + 0.48f * out
        val radius = r * (0.62f + 0.38f * out)
        val nudge = 6.dp.toPx() * (1 - out)
        val end = along(reach)
        val tip = Offset(end.x + if (rtl) -nudge else nudge, end.y - nudge)
        drawLine(colors.rod, along(0f), end, thick, StrokeCap.Round)
        if (outline != null) {
            // A clear edge, so that the rod does not grow into the sign.
            val k = radius / 12
            translate(tip.x - radius, tip.y - radius) {
                scale(k, Offset.Zero) {
                    drawPath(outline, colors.behind)
                    drawPath(outline, colors.behind, style = Stroke(6.dp.toPx() / k, join = StrokeJoin.Round))
                }
            }
        } else if (route == ProxyType.CUSTOM) {
            drawCircle(colors.behind, radius * 1.08f, tip)
        }
        val hides = route == ProxyType.TOR || route == ProxyType.I2P
        val color = if (hides && state == AerialState.UP) colors.hidden else colors.rod
        routeSign(route.sign, drawn, tip, radius, color, colors.behind)
    }
}

private val LEAN = tan(36.4 * PI / 180).toFloat()

// The outer edge of ic_route_tor and ic_route_i2p, on the same 24 grid.
private const val TOR_OUTLINE = "M12 22C17.8 22 22.6 19.6 22.6 15.4C22.6 11.9 19.4 10.3 16.7 9" +
    "C15.2 8.3 14.4 7.7 14.2 6.7C14.3 4.7 15.9 1.9 19 .5C15.2 -.1 12.9 1.5 11.9 4C11.1 2.6 9.5 1.5 7 1.5" +
    "C8.9 2.9 9.8 4.7 9.8 6.7C9.6 7.7 8.8 8.3 7.3 9C4.6 10.3 1.4 11.9 1.4 15.4C1.4 19.6 6.2 22 12 22Z"
private const val I2P_OUTLINE = "M6 .5H18C21.5 .5 23.5 2.5 23.5 6V18C23.5 21.5 21.5 23.5 18 23.5" +
    "H6C2.5 23.5 .5 21.5 .5 18V6C.5 2.5 2.5 .5 6 .5Z"
