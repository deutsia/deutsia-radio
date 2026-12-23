package com.opensource.i2pradio.ui.browse

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.radioString
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One name on the scale. */
data class Stop(val key: String?, val name: String)

private const val SMALL = 16f
private val NEEDLE = 104.dp
private val NAME = 116.dp
private val GAP = 22.dp

/**
 * The scale of places. It is dragged or a name is touched, and what stands under the needle is
 * chosen when it has rested for half a second.
 */
@Composable
fun Tuner(stops: List<Stop>, chosen: String?, onRest: (String?) -> Unit, onList: () -> Unit, modifier: Modifier = Modifier) {
    val c = RadioTheme.colors
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val view = LocalView.current
    val scale = LocalDensity.current.fontScale
    // The list becomes another one when the directory has sent its own. The name under the needle stays.
    var under by remember { mutableStateOf(chosen) }
    val pos = remember(stops) { Animatable(stops.indexOfFirst { it.key == under }.coerceAtLeast(0).toFloat()) }
    var held by remember { mutableStateOf(false) }
    val rest by rememberUpdatedState(onRest)
    val index by remember(pos) { derivedStateOf { pos.value.roundToInt().coerceIn(stops.indices) } }

    LaunchedEffect(chosen, pos) {
        val to = stops.indexOfFirst { it.key == chosen }.coerceAtLeast(0)
        if (stops[index].key == chosen) return@LaunchedEffect
        if (abs(to - pos.value) > 8) pos.snapTo(to.toFloat()) else pos.animateTo(to.toFloat())
    }
    LaunchedEffect(pos) {
        var before = index
        snapshotFlow { index }.collect {
            under = stops[it].key
            if (it != before && (held || pos.isRunning)) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            before = it
        }
    }
    val resting = !held && !pos.isRunning && stops[index].key != chosen
    LaunchedEffect(resting, index) {
        if (!resting) return@LaunchedEffect
        delay(BrowseViewModel.TYPING_MS)
        rest(stops[index].key)
    }
    // The same as a finger: only what comes to rest is chosen.
    fun go(to: Int) {
        scope.launch { pos.animateTo(to.coerceIn(stops.indices).toFloat()) }
    }

    val name = radioString(R.string.find_place)
    val words = remember(stops, index) { stops[index].name }
    BoxWithConstraints(
        modifier.fillMaxWidth().height(42.dp + (42 * scale).dp).clip(RadioShapes.card).background(c.off)
    ) {
        val density = LocalDensity.current
        val anchor = with(density) { NAME.toPx() }
        val gap = with(density) { GAP.toPx() }
        // Left of the button that opens the list.
        val room = with(density) { (maxWidth - NAME - 80.dp).roundToPx() }.coerceAtLeast(0)
        val measurer = rememberTextMeasurer(16)
        // Only a new name composes this again, not every step of the finger.
        val first by remember(pos) { derivedStateOf { floor(pos.value).toInt() } }
        val shown = remember(first, stops) { (first - 3..first + 6).filter { it in stops.indices } }
        val spots = remember(stops) { HashMap<Int, Float>() }
        var unit by remember { mutableStateOf(300f) }
        val drag = rememberDraggableState { delta ->
            scope.launch { pos.snapTo((pos.value - delta / unit).coerceIn(0f, stops.lastIndex.toFloat())) }
        }
        Box(
            Modifier.fillMaxSize().testTag("tuner")
                .semantics {
                    contentDescription = name
                    stateDescription = words
                    progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..stops.lastIndex.toFloat(), (stops.size - 2).coerceAtLeast(0))
                    setProgress { to -> go(to.roundToInt()); true }
                }
                .onKeyEvent { event ->
                    val by = when (event.key) {
                        Key.DirectionRight -> if (rtl) -1 else 1
                        Key.DirectionLeft -> if (rtl) 1 else -1
                        else -> 0
                    }
                    if (by != 0 && event.type == KeyEventType.KeyDown) go(index + by)
                    by != 0
                }
                .focusable()
                .draggable(
                    drag, Orientation.Horizontal, reverseDirection = rtl,
                    onDragStarted = { held = true },
                    onDragStopped = { velocity ->
                        held = false
                        go((pos.value - velocity / unit * 0.22f).roundToInt())
                    }
                )
                .pointerInput(stops, rtl) {
                    detectTapGestures { at ->
                        val x = if (rtl) size.width - at.x else at.x
                        spots.entries.filter { it.value <= x + gap / 2 }.maxByOrNull { it.value }?.let { go(it.key) }
                    }
                }
                .drawBehind {
                    // Ten marks from one name to the next.
                    val step = 11.dp.toPx()
                    val at = NEEDLE.toPx() - (pos.value * 10 % 5) * step
                    for (i in -12..(size.width / step).toInt() + 6) {
                        val x = (at + i * step).let { if (rtl) size.width - it else it }
                        val long = Math.floorMod(i, 5) == 0
                        drawLine(
                            c.offOn.copy(alpha = if (long) 0.85f else 0.4f), Offset(x, (if (long) 14 else 20).dp.toPx()), Offset(x, 29.dp.toPx()), 1.7f.dp.toPx()
                        )
                    }
                }
        ) {
            Layout({
                shown.forEach { i ->
                    key(i) { Name(stops[i].name, i == index, room, measurer) }
                }
            }) { measurables, constraints ->
                val names = measurables.map { it.measure(Constraints(maxWidth = room)) }
                val part = pos.value - first
                fun near(i: Int) = (1 - abs(i - pos.value)).coerceIn(0f, 1f)
                fun small(n: Int) = names[n].run { width * smallScale(this[SizeLine], density) }
                fun width(n: Int) = lerp(small(n), names[n].width.toFloat(), near(shown[n]))
                val from = shown.indexOf(first)
                unit = if (from >= 0) (names[from].width + small(from)) / 2 + gap else unit
                val starts = FloatArray(names.size)
                if (from >= 0) {
                    starts[from] = anchor - part * (small(from) + gap)
                    for (n in from + 1..names.lastIndex) starts[n] = starts[n - 1] + width(n - 1) + gap
                    for (n in from - 1 downTo 0) starts[n] = starts[n + 1] - gap - width(n)
                }
                spots.clear()
                shown.forEachIndexed { n, i -> spots[i] = starts[n] }
                val base = 31.dp.toPx() + (32 * scale).dp.toPx()
                layout(constraints.maxWidth, constraints.maxHeight) {
                    names.forEachIndexed { n, name ->
                        val line = name[LastBaseline].toFloat()
                        val x = if (rtl) constraints.maxWidth - starts[n].roundToInt() - name.width else starts[n].roundToInt()
                        name.placeWithLayer(x, (base - line).roundToInt()) {
                            val by = lerp(smallScale(name[SizeLine], density), 1f, near(shown[n]))
                            scaleX = by
                            scaleY = by
                            transformOrigin = TransformOrigin(if (rtl) 1f else 0f, line / name.height.coerceAtLeast(1))
                        }
                    }
                }
            }
            Box(
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(84.dp)
                    .drawBehind { drawRect(Brush.horizontalGradient(0f to c.off.copy(alpha = 0f), 0.29f to c.off, startX = if (rtl) size.width else 0f, endX = if (rtl) 0f else size.width)) }
            )
            Box(
                Modifier.fillMaxSize().drawBehind {
                    val x = (NEEDLE - 2.dp).toPx()
                    drawRoundRect(
                        c.mark, Offset(if (rtl) size.width - x - 4.dp.toPx() else x, 10.dp.toPx()), Size(4.dp.toPx(), size.height - 22.dp.toPx()),
                        CornerRadius(2.dp.toPx())
                    )
                }
            )
        }
        IconAction(
            RadioIcons.list, radioString(R.string.find_choose_place), onList,
            Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).background(c.offOn.copy(alpha = 0.15f), RoundedCornerShape(24.dp)), tint = c.offOn, size = 22.dp
        )
    }
}

/** Carries the size of the letters out of a name, so that all names are equally small beside the needle. */
private val SizeLine = HorizontalAlignmentLine(::maxOf)

private fun smallScale(size: Int, density: Density) = with(density) { SMALL.sp.toPx() } / size.coerceAtLeast(1)

@Composable
private fun Name(text: String, current: Boolean, room: Int, measurer: TextMeasurer) {
    val c = RadioTheme.colors
    val density = LocalDensity.current
    val style = remember(text, room, density) { fitted(text, room, measurer) }
    val size = with(density) { style.fontSize.roundToPx() }
    Layout({
        // Read as the state of the whole tuner.
        RadioText(text, Modifier.clearAndSetSemantics {}, style, if (current) c.offOn else c.offOn2, maxLines = if (style.fontSize < 20.sp) 2 else 1)
    }) { (name), constraints ->
        val placed = name.measure(constraints)
        layout(placed.width, placed.height, mapOf(SizeLine to size, LastBaseline to placed[LastBaseline])) { placed.place(0, 0) }
    }
}

/** As large as there is room for. A very long name gets two lines. */
private fun fitted(text: String, room: Int, measurer: TextMeasurer): TextStyle {
    val full = RadioType.tuning.copy(fontSize = 32.sp)
    return (32 downTo 20 step 2).map { full.copy(fontSize = it.sp, lineHeight = (it * 1.25f).sp) }
        .firstOrNull { measurer.measure(text, it, maxLines = 1).size.width <= room * 0.97f }
        ?: full.copy(fontSize = 18.sp, lineHeight = 20.sp)
}
