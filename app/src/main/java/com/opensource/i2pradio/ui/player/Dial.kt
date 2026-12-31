package com.opensource.i2pradio.ui.player

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.theme.leadingFor
import com.opensource.i2pradio.ui.theme.scriptRuns
import com.opensource.i2pradio.ui.theme.withScripts
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.launch

/** Wide enough for a thumb on every size. What is left in the middle is the button. */
private val RING = 48.dp
private val DEAD = 16.dp

/** Small enough that the finger can also slide off beside the edge of a 360 dp screen, 28 dp away. */
private val MARGIN = 24.dp
private const val DOTS_ROUND_MS = 1400

private val ON_RING = Color(0xFF1D1D1D)
private val SMALL_TICK = Color(0xFF6B665D)
private val ON_CENTRE = Color(0xFFF5F0E6)

data class DialColors(val ring: Color, val centre: Color, val mark: Color, val focus: Color)

/** What the dial shows and what a tap on its centre does. */
sealed interface DialFace {
    data object Stop : DialFace
    data object Play : DialFace

    /** Still a stop button, with dots running round the ring. */
    data object Connecting : DialFace

    /** The centre holds the way out, in words. The dial does not turn. */
    data class Fix(val text: String) : DialFace

    /** No station yet. */
    data object Empty : DialFace
}

/** The words TalkBack uses. Every action the finger has is here too. */
data class DialWords(
    val description: String,
    val action: String,
    /** Null when there is no other station. */
    val next: String?,
    val previous: String?,
    val otherwise: String = action
)

@Stable
class DialState {
    /** The station under the handle while the finger turns, else null. */
    var preview: Int? by mutableStateOf(null)
        internal set

    /** A finger is on the dial, whether it turns yet or not. */
    var touched by mutableStateOf(false)
        internal set

    /** Degrees between where the turn began and the handle, for the lit ticks. */
    internal var arc by mutableFloatStateOf(0f)

    /** The finger is outside the dial, or turned back: letting go keeps the station. */
    var keeps by mutableStateOf(false)
        internal set

    internal fun clear() {
        preview = null
        arc = 0f
        keeps = false
        touched = false
    }
}

@Composable
fun rememberDialState() = remember { DialState() }

/**
 * The round control of the radio: a tap on the centre stops or plays, turning picks a station.
 *
 * [index] is where the handle rests, [from] the station that still plays if that is another one.
 * The dial does not decide what letting go means; [onRelease] does.
 */
@Composable
fun Dial(
    stations: Int,
    index: Int,
    face: DialFace,
    words: DialWords,
    colors: DialColors,
    size: Dp,
    textStyle: TextStyle,
    onCentre: () -> Unit,
    onRelease: (Int) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
    state: DialState = rememberDialState(),
    from: Int? = null,
    /** What the centre does, as a play button, if the words of a [DialFace.Fix] do not fit into it. */
    otherwise: (() -> Unit)? = null
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val handle = remember { Animatable(DialScale.place(index, stations)) }
    val turnable = stations > 1 && face !is DialFace.Fix && face != DialFace.Empty
    var focused by remember { mutableStateOf(false) }

    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val fix = (face as? DialFace.Fix)?.let {
        remember(it.text, size, textStyle, density) {
            with(density) { fitFix(measurer, it.text, textStyle, (size - RING * 2 - 8.dp).toPx()) }
        }
    }
    // Words that do not fit are left to the button on the route strip.
    val centreWorks = face != DialFace.Empty && (face !is DialFace.Fix || fix != null || otherwise != null)
    val tapped = { if (face is DialFace.Fix && fix == null) otherwise?.invoke() ?: Unit else onCentre() }
    val action = if (face is DialFace.Fix && fix == null && otherwise != null) words.otherwise else words.action

    val currentFace by rememberUpdatedState(face)
    val works by rememberUpdatedState(centreWorks)
    val centre by rememberUpdatedState(tapped)
    val release by rememberUpdatedState(onRelease)

    // Counted, because a quick flick can begin and end between two frames, unseen by composition.
    var turns by remember { mutableIntStateOf(0) }
    LaunchedEffect(index, stations, turns) {
        val target = handle.value + DialScale.shortest(handle.value, DialScale.place(index, stations))
        handle.animateTo(target, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow))
    }

    // Infinite only while it is needed: nothing moves on an idle radio.
    val dots: State<Float>? = if (face == DialFace.Connecting) {
        rememberInfiniteTransition(label = "connecting").animateFloat(
            0f, 360f, infiniteRepeatable(tween(DOTS_ROUND_MS, easing = LinearEasing)), label = "dots"
        )
    } else null
    val glyph = remember { Morph(STOP, PLAY) }
    val glyphPath = remember { android.graphics.Path() }
    val toPlay by animateFloatAsState(
        if (face == DialFace.Play || face == DialFace.Empty || face is DialFace.Fix) 1f else 0f,
        spring(dampingRatio = 0.9f, stiffness = 1400f), label = "glyph"
    )

    Canvas(
        modifier
            .size(size)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { event ->
                val action = when (event.key) {
                    Key.Spacebar, Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> tapped.takeIf { centreWorks }
                    // The dial has no reading direction, so neither have its keys.
                    Key.DirectionRight -> onNext.takeIf { words.next != null }
                    Key.DirectionLeft -> onPrevious.takeIf { words.previous != null }
                    else -> null
                }
                // A held key would run through the list and play every station on the way.
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) action?.invoke()
                action != null
            }
            .focusable()
            .semantics {
                role = Role.Button
                contentDescription = words.description
                liveRegion = LiveRegionMode.Polite
                if (centreWorks) onClick(action) { tapped(); true } else disabled()
                customActions = listOfNotNull(
                    words.next?.let { CustomAccessibilityAction(it) { onNext(); true } },
                    words.previous?.let { CustomAccessibilityAction(it) { onPrevious(); true } }
                )
            }
            // At 360 dp the ring reaches into the strip where a sideways drag means Back.
            .then(if (turnable) Modifier.systemGestureExclusion() else Modifier)
            .pointerInput(stations, index, turnable) {
                val sizes = DialSizes(
                    radius = this.size.width / 2f,
                    centre = this.size.width / 2f - RING.toPx(),
                    dead = DEAD.toPx(),
                    margin = MARGIN.toPx(),
                    slop = viewConfiguration.touchSlop
                )
                val middle = Offset(sizes.radius, sizes.radius)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val at = down.position - middle
                    val turn = DialTurn(if (turnable) stations else 0, index, sizes, at.x, at.y)
                    val rest = DialScale.place(index, stations)
                    val meant = currentFace.tap
                    state.touched = true
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // The system took the finger away, or something above the dial did.
                            if (change.isConsumed) break
                            val position = change.position - middle
                            turn.moveTo(position.x, position.y)
                            if (!change.pressed) {
                                change.consume()
                                if (turn.turning) {
                                    release(turn.index)
                                } else if (turn.downOnCentre && !turn.moved && works && currentFace.tap == meant) {
                                    centre()
                                }
                                break
                            }
                            change.consume()
                            if (turn.turning) {
                                if (turn.index != (state.preview ?: index)) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                state.preview = turn.index
                                state.keeps = turn.off || turn.index == (from ?: index)
                                state.arc = turn.steps * DialScale.step(stations)
                                val target = rest + turn.handle
                                scope.launch { handle.animateTo(target, spring(stiffness = Spring.StiffnessHigh)) }
                            }
                        }
                    } finally {
                        state.clear()
                        if (turn.turning) turns++
                    }
                }
            }
    ) {
        val r = this.size.width / 2
        val turning = state.preview != null
        val showHandle = face !is DialFace.Fix && face != DialFace.Empty
        val dim = !showHandle || face == DialFace.Connecting
        if (focused) drawCircle(colors.focus, r + 5.dp.toPx(), style = Stroke(3.dp.toPx()))
        drawCircle(colors.ring)
        ticks(stations, handle.value.takeIf { showHandle }, dim, DialScale.place(index, stations), state.arc)

        val origin = from ?: index
        val originAt = DialScale.place(origin, stations)
        if (showHandle && (turning || from != null) &&
            abs(DialScale.shortest(originAt, handle.value)) * PI / 180 * r > 24.dp.toPx()
        ) {
            drawCircle(ON_RING, 4.5.dp.toPx(), polar(r - 34.dp.toPx(), originAt), style = Stroke(2.5.dp.toPx()))
        }
        drawCircle(colors.centre, r - RING.toPx())
        dots?.let { dots(handle.value + it.value) }
        if (showHandle) rotate(handle.value) {
            pill(ON_RING, 18.dp.toPx(), 4.dp.toPx(), 40.dp.toPx())
            pill(colors.mark, 5.dp.toPx(), 10.dp.toPx(), 28.dp.toPx())
        }
        if (fix != null) {
            drawText(fix, ON_CENTRE, Offset(r - fix.size.width / 2f, r - fix.size.height / 2f))
        } else {
            glyph.toPath(toPlay, glyphPath)
            val k = ((this@Canvas.size.width.toDp() - 96.dp) / 92.dp).coerceAtMost(1f).dp.toPx()
            translate(r, r) {
                scale(k, Offset.Zero) {
                    drawPath(glyphPath.asComposePath(), ON_CENTRE, alpha = if (centreWorks) 1f else 0.45f)
                }
            }
        }
    }
}

/** The dial of a locked radio. All of it is one button, which does the same as the bar beside it. */
@Composable
fun LockDial(label: String, busy: Boolean, colors: DialColors, size: Dp, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val dots = if (busy) rememberInfiniteTransition(label = "unlocking").animateFloat(
        0f, 360f, infiniteRepeatable(tween(DOTS_ROUND_MS, easing = LinearEasing)), label = "dots"
    ) else null
    Box(
        modifier.size(size).clip(CircleShape).clickable(enabled = !busy, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        Alignment.Center
    ) {
        Canvas(Modifier.size(size)) {
            drawCircle(colors.ring)
            ticks(0, handle = null, dim = busy, start = 0f, arc = 0f)
            drawCircle(colors.centre, this.size.width / 2 - RING.toPx())
            dots?.let { dots(it.value) }
        }
        Glyph(RadioIcons.lock, 46.dp, ON_CENTRE)
    }
}

/** They run round the ring while something is awaited. */
private fun DrawScope.dots(from: Float) {
    for (i in 1..7) drawCircle(
        ON_RING, (6.5f - (i - 1) * 0.55f).dp.toPx(), polar(size.width / 2 - 24.dp.toPx(), from - i * 38f)
    )
}

private enum class Tap { STOP, PLAY, FIX }

private val DialFace.tap
    get() = when (this) {
        DialFace.Stop, DialFace.Connecting -> Tap.STOP
        DialFace.Play, DialFace.Empty -> Tap.PLAY
        is DialFace.Fix -> Tap.FIX
    }

private fun DrawScope.ticks(stations: Int, handle: Float?, dim: Boolean, start: Float, arc: Float) {
    val count = DialScale.ticks(stations).let { if (it == 0) DialScale.MAX_TICKS else it }
    val r = size.width / 2
    for (i in 0 until count) {
        val angle = 360f * i / count
        // The handle covers its own tick, and a neighbour cut in half looks like a fault.
        if (handle != null && abs(DialScale.shortest(handle, angle)) * PI / 180 * r < 17.dp.toPx()) continue
        val big = i % 5 == 0
        val lit = passed(angle, start, arc)
        val width = if (lit) 4.5.dp else if (big) 3.dp else 2.dp
        drawLine(
            if (big || lit) ON_RING else SMALL_TICK,
            polar(r - 8.dp.toPx(), angle),
            polar(r - (if (big) 26.dp else 18.dp).toPx(), angle),
            width.toPx(), StrokeCap.Round, alpha = if (dim) 0.4f else 1f
        )
    }
}

/** Whether the turn has gone over [angle], leaving out the place where it began. */
internal fun passed(angle: Float, start: Float, arc: Float): Boolean {
    val away = if (arc >= 0) (angle - start).mod(360f) else (start - angle).mod(360f)
    return away > 0.5f && away < abs(arc) + 0.5f && away < 359.5f
}

private fun DrawScope.polar(radius: Float, degrees: Float): Offset {
    val a = (degrees - 90) * PI / 180
    return Offset(size.width / 2 + radius * cos(a).toFloat(), size.height / 2 + radius * sin(a).toFloat())
}

private fun DrawScope.pill(color: Color, width: Float, top: Float, height: Float) =
    drawRoundRect(color, Offset((size.width - width) / 2, top), Size(width, height), CornerRadius(width / 2))

/** The largest size at which [text] fits into the circle on two lines, or null if even 14 sp is too large. */
private fun fitFix(measurer: TextMeasurer, text: String, style: TextStyle, diameter: Float): TextLayoutResult? {
    val width = (diameter * 0.92f).toInt()
    // In a very low window the dial has no inside.
    if (width <= 0) return null
    val runs = scriptRuns(text)
    fun laid(what: String, style: TextStyle) = AnnotatedString(what).withScripts(style, scriptRuns(what))
    for (sp in 19 downTo 14) {
        val sized = style.copy(
            fontSize = sp.sp, lineHeight = (sp * 1.15f).sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        ).leadingFor(runs)
        val wholeWords = text.split(' ').all { measurer.measure(laid(it, sized), sized, maxLines = 1).size.width <= width }
        val layout = measurer.measure(laid(text, sized), sized, maxLines = 2, constraints = Constraints(maxWidth = width))
        // The corners of the block have to stay inside too. A line is taller than its letters.
        val widest = (0 until layout.lineCount).maxOf { layout.getLineRight(it) - layout.getLineLeft(it) }
        if (wholeWords && !layout.hasVisualOverflow && hypot(widest, layout.size.height * 0.8f) <= diameter) return layout
    }
    return null
}

private val STOP = RoundedPolygon(
    floatArrayOf(-17f, -17f, 17f, -17f, 17f, 17f, -17f, 17f), CornerRounding(6.5f)
)
private val PLAY = RoundedPolygon(
    floatArrayOf(-12f, -23f, 25f, 0f, -12f, 23f), CornerRounding(3.5f), centerX = 0f, centerY = 0f
)
