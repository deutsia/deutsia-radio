package com.opensource.i2pradio.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RouteStripBar
import com.opensource.i2pradio.ui.parts.text
import com.opensource.i2pradio.ui.parts.wallClock
import com.opensource.i2pradio.ui.state.PlayerLook
import com.opensource.i2pradio.ui.state.PlayerUi
import com.opensource.i2pradio.ui.state.RecordLook
import com.opensource.i2pradio.ui.state.RecordingUiState
import com.opensource.i2pradio.ui.state.Say
import com.opensource.i2pradio.ui.state.StripAction
import com.opensource.i2pradio.ui.state.StripLook
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.lengthText
import com.opensource.i2pradio.ui.state.minutesLeft
import com.opensource.i2pradio.ui.state.asked
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.state.willUse
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.StationColor
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.leadingFor
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.ui.theme.scriptRuns
import com.opensource.i2pradio.ui.theme.strong
import com.opensource.i2pradio.ui.theme.withScripts
import kotlinx.coroutines.delay

const val QUESTION_MS = 10_000L

/** One place on the dial. */
@Immutable
data class DialStation(val name: String, val way: Way)

/** The heart. A station of a directory has to be saved before it can be liked. */
enum class Liking { NOTHING, ADD, NO, YES }

class MenuItem(val text: Say, val act: () -> Unit)

/** What the player shows. The words come from [ui], which knows no screen. */
@Immutable
class PlayerView(
    val ui: PlayerUi,
    val queue: List<DialStation>,
    /** The place of the current station in [queue]. */
    val index: Int,
    /** A less protected station that waits for a tap on the centre. The old one plays on. */
    val pending: Int? = null,
    val about: String = "",
    val color: StationColor = StationColor.entries.first(),
    val liking: Liking = Liking.NOTHING,
    val recording: RecordingUiState? = null,
    val sleepEndsAt: Long? = null,
    /** When the next alarm with this station rings. Without one there is no bar for it. */
    val wakesAt: Long? = null,
    /** Nobody has turned the dial yet. */
    val hint: Boolean = false,
    val art: @Composable (Dp) -> Unit = {}
) {
    val current get() = queue.getOrNull(index)

    /** Null if the list has no other station. */
    fun neighbour(by: Int, of: Int = index) = queue.getOrNull((of + by).mod(queue.size.coerceAtLeast(1)))?.takeIf { queue.size > 1 }
}

class PlayerActions(
    val close: () -> Unit,
    /** Stop, or play the station under the handle. */
    val centre: () -> Unit,
    val fix: (StripAction) -> Unit,
    /** The finger left the dial on this station. */
    val release: (Int) -> Unit,
    val skip: (Int) -> Unit,
    /** A question got no answer. */
    val drop: () -> Unit,
    val find: () -> Unit,
    val like: () -> Unit = {},
    val route: () -> Unit = {},
    val record: () -> Unit = {},
    val recordOptions: () -> Unit = {},
    val sleep: () -> Unit = {},
    val alarms: () -> Unit = {},
    val sound: () -> Unit = {},
    val copySong: () -> Unit = {},
    val menu: List<MenuItem> = emptyList()
)

/** Sizes by screen, as in the layout functions of the mockups (player.py). [height] is that of the whole screen. */
private class Sizes(
    val width: Dp, private val height: Dp, val z: Float, val landscape: Boolean, val top: Dp,
    /** There is a fourth bar, so all of them are lower. */
    private val four: Boolean,
    /** The words of the header left the radio too little room. */
    private val cramped: Boolean = false
) {
    val narrow = width < 380.dp
    val tall = height >= 880.dp
    val low = if (landscape) height < 400.dp else height < 720.dp
    val large = z > 1.1f

    /** A window beside another app can be lower than any phone. */
    val short = height < 480.dp

    /** The height of the aerial. The header is taller if its words need it. */
    val header = when {
        landscape -> maxOf((if (low) 66.dp else 84.dp) - top, 50.dp)
        tall -> 140.dp
        low -> 92.dp
        else -> 116.dp
    }
    val pad = if (narrow) 16.dp else 20.dp
    val art = when {
        landscape -> if (low) 56.dp else 72.dp
        tall -> 124.dp
        low || large -> 64.dp
        else -> 96.dp
    }
    val neighbours = if (low) 50.dp else if (landscape) 56.dp else 58.dp
    val bottom = if (landscape) (if (low) 16.dp else 22.dp) else if (tall) 26.dp else 20.dp

    /** Above and below what stands on the radio. */
    val inside = if (!landscape) pad else if (low) 12.dp else 16.dp

    /** The lowest radio that shows everything at once: less leaves no room for the title, or for what is wrong. */
    val least = inside * 2 + art + 28.dp + neighbours + 72.dp * z + if (landscape) 0.dp else if (four) 222.dp else 190.dp

    /** From here the strip replaces the aerial. It has the words that do not fit elsewhere. */
    val strip = z >= (if (low || landscape) 1.25f else 1.4f) || !landscape && height - top - header - bottom < least

    /** The dial is pinned and the rest scrolls. */
    val huge = strip || cramped
    val dial = when {
        // Between the round buttons, and so low that something is left to scroll.
        huge && !landscape -> minOf(168.dp, width - 24.dp - pad * 2 - ROUND * 2 - 8.dp, maxOf((height - top) * 0.3f, 144.dp))
        landscape -> minOf(if (low) 212.dp else 250.dp, height - top - header - 56.dp)
        large || (low && width < 400.dp) -> 168.dp
        width >= 400.dp && height < 800.dp -> 188.dp
        width >= 400.dp -> 196.dp
        else -> 180.dp
    }
    val gap = if (landscape) (if (huge) 8.dp else 24.dp) else if (dial > 190.dp) 16.dp else if (low) 7.dp else 11.dp
    val bar = if (four) 48.dp else 54.dp
    val barGap = if (four) 8.dp else gap
    val title = if (landscape) (if (low) 30 else 40) else if (tall) 56 else if (narrow) 46 else 48

    /** Under this there is no room for the artist. */
    val artist = !landscape || height >= 340.dp
    val margin = if (landscape) 16.dp else 12.dp

    fun cramped() = Sizes(width, height, z, landscape, top, four, cramped = true)
}

/** Previous and Next beside the dial. */
private val ROUND = 56.dp

/**
 * The radio, over the whole screen. [outsideTop] and [outsideBottom] are the bars of the system
 * that the window leaves out, because the sizes go by the whole screen.
 */
@Composable
fun PlayerScreen(
    view: PlayerView, actions: PlayerActions, modifier: Modifier = Modifier,
    outsideTop: Dp = 0.dp, outsideBottom: Dp = 0.dp, limited: Boolean = true,
    /** It stands beside the places, so there is nothing to close. */
    pane: Boolean = false
) {
    val state = rememberDialState()
    if (limited) QuestionLimit(view.pending, state, actions.drop)
    val drop by rememberUpdatedState(actions.drop)
    val aerial = rememberAerialMotion(view.ui.way.network, view.ui.look.aerial)
    BoxWithConstraints(
        modifier.fillMaxSize().playerGround(RadioTheme.colors.page)
            // While a station waits for a yes, a tap anywhere else is a no.
            .pointerInput(Unit) { detectTapGestures { drop() } },
        Alignment.TopCenter
    ) {
        val insideTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val insideBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val height = maxHeight + outsideTop + outsideBottom
        val landscape = height < 480.dp && maxWidth >= 560.dp
        val s = Sizes(
            if (landscape) maxWidth else minOf(maxWidth, 600.dp), height, LocalDensity.current.fontScale,
            landscape, insideTop + outsideTop, four = view.wakesAt != null
        )
        Column(
            Modifier.fillMaxHeight().width(s.width)
                .padding(top = insideTop, bottom = maxOf(insideBottom, s.bottom - outsideBottom, 4.dp))
        ) {
            Header(view.ui, aerial, s, actions, pane)
            Radio(view, actions, state, s, Modifier.weight(1f))
        }
    }
}

/** A question ends by itself, or the centre would never again stop what is still playing. */
@Composable
private fun QuestionLimit(pending: Int?, state: DialState, onEnd: () -> Unit) {
    val accessibility = LocalAccessibilityManager.current
    val end by rememberUpdatedState(onEnd)
    LaunchedEffect(pending, state.touched) {
        // Never under a finger: the dial would jump back and the turn would die.
        if (pending == null || state.touched) return@LaunchedEffect
        // Some people need longer, and tell the system so.
        delay(accessibility?.calculateRecommendedTimeoutMillis(QUESTION_MS, containsText = true, containsControls = true) ?: QUESTION_MS)
        if (!state.touched) end()
    }
}

private val PlayerLook.aerial
    get() = when (this) {
        PlayerLook.ON_AIR -> AerialState.UP
        PlayerLook.CONNECTING -> AerialState.CONNECTING
        PlayerLook.BLOCKED -> AerialState.BLOCKED
        PlayerLook.OFF, PlayerLook.NOTHING -> AerialState.STOPPED
    }

@Composable
private fun Header(ui: PlayerUi, motion: AerialMotion, s: Sizes, actions: PlayerActions, pane: Boolean) {
    val c = RadioTheme.colors
    val opening = LocalPlayerMotion.current
    val close = @Composable { modifier: Modifier -> if (!pane) Close(actions.close, modifier) }
    val strip = @Composable { modifier: Modifier, trailing: (@Composable () -> Unit)? ->
        // The dial does what the strip offers. Without room for the words there, the strip has to have them.
        val route = if (ui.route.action != null || !s.strip) ui.route else ui.route.copy(action = ui.fix)
        Box(modifier.testTag("strip")) {
            RouteStripBar(route, actions.route, actions.fix, folded = s.short && s.strip, trailing = trailing)
        }
    }
    val aerial = @Composable { height: Dp, modifier: Modifier ->
        Aerial(motion, ui.look.aerial, s.width, height, AerialColors(c.ink, c.safeText, c.badText, c.page), modifier.standsOnRadio(), s.landscape) { opening?.aerial ?: 1f }
    }
    val aside = Modifier.padding(start = if (s.landscape) 16.dp else if (s.narrow) 4.dp else 8.dp)
    if (s.landscape && (s.strip || ui.showsStrip)) {
        return Row(Modifier.appears().padding(end = s.margin, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            close(aside)
            strip(Modifier.weight(1f).padding(start = 6.dp), null)
        }
    }
    if (s.strip) {
        strip(Modifier.appears().padding(start = 12.dp, end = 12.dp, bottom = 12.dp), if (pane) null else ({ close(Modifier) }))
        return
    }
    if (ui.showsStrip) {
        strip(Modifier.appears().padding(horizontal = 12.dp), null)
        Box(Modifier.appears().fillMaxWidth().height(52.dp)) {
            if (ui.look == PlayerLook.BLOCKED) aerial(52.dp, Modifier)
            close(aside)
        }
        return
    }
    val start = if (s.landscape) 74.dp else (if (s.narrow) 18.dp else 22.dp) + if (s.low && !pane) 34.dp else 0.dp
    val foot = aerialFoot(s.width, s.header, s.landscape) - start
    val width = if (s.landscape) foot else if (s.tall && !s.narrow) 184.dp else 156.dp
    Box(Modifier.appears().fillMaxWidth().heightIn(min = s.header)) {
        // It stands on the radio, also when the words make the header taller.
        Box(Modifier.matchParentSize()) { aerial(s.header, Modifier.align(Alignment.BottomStart).height(s.header)) }
        close(aside.offset(y = if (s.low || s.landscape) 0.dp else 2.dp))
        Box(
            Modifier
                .padding(
                    start = start, bottom = if (s.large) 10.dp else 0.dp,
                    top = if (s.landscape) 2.dp else if (s.tall) 52.dp else if (s.low) 10.dp else 42.dp
                )
                .width(width).testTag("header")
        ) {
            Column(
                // Its round corners stand beside the words and do not cut them.
                Modifier.layout { measurable, constraints ->
                    val out = 8.dp.roundToPx()
                    val placed = measurable.measure(constraints.offset(horizontal = 2 * out))
                    layout(placed.width - 2 * out, placed.height) { placed.placeRelative(-out, 0) }
                }.clip(RadioShapes.field).clickable(role = Role.Button, onClick = actions.route)
                    .semantics { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 8.dp)
            ) {
                val size = if (s.landscape) (if (s.low) 20 else 23) else if (s.tall) 26 else 23
                RadioText(
                    ui.route.title.text(), style = RadioType.route.copy(fontSize = size.sp, lineHeight = 1.1.em),
                    color = if (ui.route.signHides) c.safeText else c.ink
                )
                ui.route.detail?.let {
                    RadioText(
                        it.text(), style = RadioType.meta.copy(fontSize = if (s.tall) 14.sp else 13.5.sp, lineHeight = 1.28.em),
                        color = if (ui.route.look == StripLook.DIRECT) c.ink else c.ink2,
                        // More lines reach further down, where the rod is.
                        modifier = Modifier.padding(top = if (s.landscape) 0.dp else 3.dp).width(if (s.large || s.width < 360.dp) minOf(width, foot) else width)
                    )
                }
            }
        }
    }
}

@Composable
private fun Close(onClose: () -> Unit, modifier: Modifier) =
    IconAction(RadioIcons.down, radioString(R.string.player_close), onClose, modifier, size = 26.dp)

@Composable
private fun Radio(
    view: PlayerView, actions: PlayerActions, state: DialState, sizes: Sizes, modifier: Modifier
) = BoxWithConstraints(modifier) {
    val s = if (sizes.huge || maxHeight >= sizes.least) sizes else remember(sizes) { sizes.cramped() }
    val c = RadioTheme.colors
    val ui = view.ui
    val onAir = if (ui.look == PlayerLook.ON_AIR) c.onAir(view.color) else null
    // Read only while drawing, or the whole radio would be composed again in every frame of the fade.
    val body = animateColorAsState(onAir?.body ?: c.off, tween(300), label = "body")
    val quiet = onAir?.on2 ?: c.offOn2
    val edge = when (ui.look) {
        PlayerLook.CONNECTING -> c.plate(view.color).ground
        PlayerLook.BLOCKED -> c.badEdge
        else -> null
    }
    // The list can get shorter under the finger. The dial then ends the turn, but only after this.
    val turning = state.preview?.takeIf { it in view.queue.indices }
    val shown = turning ?: view.pending
    // Everything but the text and the handle belongs to the station that plays, and waits.
    val waits = shown != null
    val dim = Modifier.alpha(if (waits) 0.38f else 1f)
    val frame = Modifier.padding(horizontal = s.margin).fillMaxSize().radioBody(if (s.narrow) 40.dp else 44.dp, edge) { body.value }
        .testTag("radio")
    val dial = if (s.landscape) minOf(s.dial, maxHeight - s.inside * 2) else s.dial
    val scroll = rememberScrollState()

    val words = @Composable { box: Modifier ->
        Box(box.appearsWithPlate(title = true), Alignment.CenterStart) {
            if (shown != null) Tuning(view, shown, quiet) else Title(ui, quiet, s, actions.copySong)
        }
    }
    val skips = @Composable {
        if (ui.look == PlayerLook.NOTHING) Find(actions.find)
        else if (view.queue.size > 1) LtrRow {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                for (by in listOf(-1, 1)) Skip(view, by, quiet, !waits, dim.weight(1f).heightIn(min = s.neighbours), false) { actions.skip(by) }
            }
        }
    }
    CompositionLocalProvider(LocalContentColor provides (onAir?.on ?: c.offOn)) {
        if (s.huge) {
            val scrolling = @Composable { box: Modifier -> Scrolling(view, actions, state, quiet, s, shown, turning, scroll, box) }
            if (s.landscape) Row(frame.padding(horizontal = 22.dp, vertical = s.inside), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                scrolling(Modifier.weight(1f).fillMaxHeight())
                Skips(view, actions, quiet, waits, dim, true) { TheDial(view, actions, state, s, dial) }
            } else Column(frame.padding(s.pad)) {
                scrolling(Modifier.weight(1f).fillMaxWidth())
                Skips(view, actions, quiet, waits, dim.padding(top = 12.dp), false) {
                    // In a low window a dial that does not turn leaves its room to the words. The strip has its button.
                    if (!s.short || !s.strip || view.ui.fix == null || view.pending != null)
                        Box(Modifier.padding(top = 12.dp)) { TheDial(view, actions, state, s, dial) }
                }
            }
            return@CompositionLocalProvider
        }
        if (s.landscape) Row(
            frame.padding(horizontal = 22.dp, vertical = s.inside),
            Arrangement.spacedBy(if (s.low) 16.dp else 24.dp)
        ) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Station(view, actions, quiet, s, !waits, dim)
                words(Modifier.weight(1f).fillMaxWidth())
                Facts(view, state, turning, quiet, s)
                skips()
            }
            Bars(view, actions, quiet, s, !waits, dim.width(128.dp).align(Alignment.CenterVertically))
            Box(Modifier.align(Alignment.CenterVertically)) { TheDial(view, actions, state, s, dial) }
        } else Column(frame.padding(s.pad)) {
            Station(view, actions, quiet, s, !waits, dim)
            words(Modifier.weight(1f).fillMaxWidth())
            Facts(view, state, turning, quiet, s)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                val left = s.width - 24.dp - s.pad * 2 - s.dial - if (s.large) 10.dp else if (s.narrow) 12.dp else 16.dp
                Bars(view, actions, quiet, s, !waits, dim.width(minOf(left, 200.dp)))
                TheDial(view, actions, state, s, dial)
            }
            Spacer(Modifier.height(if (s.tall) 16.dp else 12.dp))
            skips()
        }
    }
}

/** With large text everything but the dial is in one long list. */
@Composable
private fun Scrolling(
    view: PlayerView, actions: PlayerActions, state: DialState, quiet: Color, s: Sizes, shown: Int?, turning: Int?,
    scroll: ScrollState, modifier: Modifier
) {
    if (shown != null) return Column(modifier) {
        Box(Modifier.weight(1f), Alignment.CenterStart) { Tuning(view, shown, quiet) }
        Facts(view, state, turning, quiet, s)
    }
    val ui = view.ui
    // Says that there is more, also where the edge falls between two lines.
    val edge = Modifier.drawWithContent {
        drawContent()
        val out = if (s.landscape) 0f else s.pad.toPx()
        if (scroll.maxValue in 1..<Int.MAX_VALUE)
            drawRect(quiet.copy(alpha = 0.4f), Offset(-out, size.height - 1.5.dp.toPx()), Size(size.width + 2 * out, 1.5.dp.toPx()))
    }
    Column(modifier.then(edge).verticalScroll(scroll)) {
        Station(view, actions, quiet, s, true, Modifier)
        Spacer(Modifier.height(16.dp))
        RadioText(ui.title.text(), Modifier.appears().semantics { heading() }, RadioType.title.copy(fontSize = 26.sp, lineHeight = 1.05.em))
        ui.detail?.let { RadioText(it.text(), Modifier.appears().padding(vertical = 8.dp), RadioType.body.copy(fontSize = 15.5.sp, lineHeight = 1.35.em), quiet) }
        Facts(view, state, turning, quiet, s)
        if (ui.look == PlayerLook.NOTHING) return@Column Find(actions.find)
        Column(verticalArrangement = Arrangement.spacedBy(s.gap)) {
            Like(view.liking, true, wide = true, Modifier.appears().fillMaxWidth(), actions.like)
            Bars(view, actions, quiet, s, true, Modifier.fillMaxWidth())
        }
        // The round buttons beside the dial say it to TalkBack.
        Column(Modifier.appears().padding(vertical = 14.dp).clearAndSetSemantics { }, Arrangement.spacedBy(8.dp)) {
            for ((by, label) in listOf(-1 to R.string.player_previous, 1 to R.string.player_next)) view.neighbour(by)?.let {
                Column {
                    RadioText(radioString(label), style = RadioType.meta, color = quiet)
                    RadioText(foreign(it.name), style = RadioType.rowName)
                }
            }
        }
    }
}

/** The dial between two round buttons. */
@Composable
private fun Skips(
    view: PlayerView, actions: PlayerActions, quiet: Color, waits: Boolean, dim: Modifier, landscape: Boolean,
    dial: @Composable () -> Unit
) = LtrRow {
    val skip = @Composable { by: Int ->
        if (view.queue.size > 1 && view.ui.look != PlayerLook.NOTHING) Skip(view, by, quiet, !waits, dim.size(ROUND), true) { actions.skip(by) }
        else Spacer(Modifier.size(ROUND))
    }
    // In landscape nothing else keeps them apart, and a thumb on the ring must not start on a button.
    Row(if (landscape) Modifier else Modifier.fillMaxWidth(), if (landscape) Arrangement.spacedBy(12.dp) else Arrangement.SpaceBetween, Alignment.CenterVertically) {
        skip(-1)
        dial()
        skip(1)
    }
}

@Composable
private fun Find(onFind: () -> Unit) = Box(
    Modifier.appears().fillMaxWidth().clip(RadioShapes.round).background(RadioTheme.colors.dial)
        .clickable(role = Role.Button, onClick = onFind).heightIn(min = 50.dp).padding(horizontal = 16.dp, vertical = 12.dp),
    Alignment.Center
) { RadioText(radioString(R.string.player_find), style = RadioType.label, color = RadioTheme.colors.onDial) }

/** Previous stays on the left in every language, like the way the dial turns. */
@Composable
private fun LtrRow(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)

@Composable
private fun TheDial(view: PlayerView, actions: PlayerActions, state: DialState, s: Sizes, size: Dp) {
    val c = RadioTheme.colors
    val ui = view.ui
    val at = view.pending ?: view.index
    val nothing = ui.look == PlayerLook.NOTHING
    val fix = ui.fix.takeIf { view.pending == null }
    val face = when {
        nothing -> DialFace.Empty
        view.pending != null -> DialFace.Play
        fix != null -> DialFace.Fix(radioString(fix.label))
        ui.stops -> if (ui.look == PlayerLook.CONNECTING) DialFace.Connecting else DialFace.Stop
        else -> DialFace.Play
    }
    val play = radioString(R.string.notification_action_play)
    val action = when (face) {
        DialFace.Stop, DialFace.Connecting -> radioString(R.string.cd_stop)
        is DialFace.Fix -> face.text
        else -> play
    }
    val station = view.queue.getOrNull(at)
    val route = when {
        view.pending != null -> station?.way?.asked
        // "Through" only while it plays, as the header says it.
        ui.look == PlayerLook.ON_AIR || ui.look == PlayerLook.CONNECTING -> ui.route.title
        else -> station?.way?.willUse
    }
    // Two layouts have it on the strip as well. Elsewhere the centre can still play.
    val otherwise = actions.centre.takeIf { fix != null && !ui.showsStrip && !s.strip }
    Dial(
        stations = view.queue.size,
        index = at,
        from = view.index.takeIf { view.pending != null },
        face = face,
        words = DialWords(
            if (nothing || station == null) ui.title.text()
            else radioString(
                R.string.player_dial_said, action, foreign(station.name), route?.text().orEmpty(),
                (at + 1).toString(), view.queue.size.toString()
            ),
            action,
            neighbourWords(view, 1).takeUnless { nothing },
            neighbourWords(view, -1).takeUnless { nothing },
            play
        ),
        colors = DialColors(c.dial, c.onDial, c.mark, LocalContentColor.current),
        size = size,
        textStyle = RadioType.label,
        onCentre = { if (fix != null) actions.fix(fix) else actions.centre() },
        onRelease = actions.release,
        onNext = { actions.skip(1) },
        onPrevious = { actions.skip(-1) },
        state = state,
        otherwise = otherwise,
        modifier = Modifier.playerPart(PlayerPart.DIAL).testTag("dial")
    )
}

@Composable
private fun neighbourWords(view: PlayerView, by: Int): String? = view.neighbour(by)?.let {
    radioString(if (by > 0) R.string.player_next_said else R.string.player_previous_said, foreign(it.name), it.way.willUse.text())
}

@Composable
private fun Station(view: PlayerView, actions: PlayerActions, quiet: Color, s: Sizes, enabled: Boolean, modifier: Modifier) {
    val ui = view.ui
    val station = view.current
    if (ui.look == PlayerLook.NOTHING || station == null) {
        if (actions.menu.isNotEmpty()) Row(Modifier.fillMaxWidth().offset(8.dp, (-8).dp), Arrangement.End) { More(actions.menu, enabled) }
        return
    }
    val name = foreign(station.name)
    val about = view.about
    // The title place already says the name when there is no song.
    val second = when {
        !ui.named -> about
        ui.look == PlayerLook.ON_AIR -> radioString(R.string.player_no_song)
        else -> ui.codec.orEmpty()
    }
    val names = @Composable { mod: Modifier ->
        Column(mod.appearsWithPlate()) {
            RadioText(
                if (ui.named) about else name,
                style = RadioType.rowName.copy(
                    fontSize = if (s.tall && !s.landscape) 19.sp else if (s.art < 90.dp) 16.5.sp else 17.sp, lineHeight = 1.2.em
                ),
                maxLines = if (s.huge) 3 else 2
            )
            if (!s.large && second.isNotEmpty()) RadioText(second, Modifier.padding(top = 2.dp), RadioType.meta.copy(fontSize = 14.sp), quiet, maxLines = 1)
        }
    }
    val buttons = @Composable { mod: Modifier ->
        Row(mod.appearsWithPlate()) {
            if (!s.huge) Like(view.liking, enabled, wide = false, Modifier, actions.like)
            More(actions.menu, enabled)
        }
    }
    if (s.art >= 96.dp) {
        Row(modifier.fillMaxWidth().height(s.art), Arrangement.spacedBy(if (s.tall) 16.dp else 13.dp)) {
            Box(Modifier.playerPart(PlayerPart.PLATE)) { view.art(s.art) }
            Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.SpaceBetween) {
                buttons(Modifier.align(Alignment.End).offset(8.dp, (-8).dp))
                names(Modifier.padding(bottom = 2.dp))
            }
        }
    } else {
        Row(modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box(Modifier.playerPart(PlayerPart.PLATE)) { view.art(s.art) }
            names(Modifier.weight(1f))
            buttons(Modifier.offset(x = 10.dp))
        }
    }
}

@Composable
private fun Like(liking: Liking, enabled: Boolean, wide: Boolean, modifier: Modifier, onLike: () -> Unit) {
    if (liking == Liking.NOTHING) return
    val icon = when (liking) {
        Liking.ADD -> RadioIcons.plus
        Liking.YES -> RadioIcons.heart
        else -> RadioIcons.heartEmpty
    }
    val label = radioString(if (liking == Liking.ADD) R.string.cd_add_to_library else R.string.player_liked)
    val said = Modifier.semantics { contentDescription = label }
    val press = if (liking == Liking.ADD) Modifier.clickable(enabled, role = Role.Button, onClick = onLike)
    else Modifier.toggleable(liking == Liking.YES, enabled, Role.Checkbox) { onLike() }
    if (wide) Row(
        modifier.clip(RadioShapes.round).background(RadioTheme.colors.dial).then(press).then(said)
            .heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically
    ) {
        Glyph(icon, 22.dp, RadioTheme.colors.onDial)
        // TalkBack hears "Liked" and whether that is so. The eye needs another word.
        RadioText(if (liking == Liking.NO) radioString(R.string.player_like) else label, style = RadioType.label, color = RadioTheme.colors.onDial)
    } else Box(
        modifier.size(48.dp).clip(RadioShapes.round).then(press).then(said), Alignment.Center
    ) { Glyph(icon, 26.dp) }
}

@Composable
private fun More(items: List<MenuItem>, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    val c = RadioTheme.colors
    Box {
        IconAction(
            RadioIcons.more, radioString(R.string.player_more), { open = true }, Modifier.width(40.dp).testTag("menu"),
            enabled = enabled
        )
        DropdownMenu(open, { open = false }, containerColor = c.panel) {
            items.forEach { item -> DropdownMenuItem({ RadioText(item.text.text(), color = c.ink) }, { open = false; item.act() }) }
        }
    }
}

@Composable
private fun Facts(view: PlayerView, state: DialState, turning: Int?, quiet: Color, s: Sizes) {
    val ui = view.ui
    val pending = view.pending
    val live: String
    var facts = ""
    var end: String
    var lock: Boolean? = null
    if (turning != null) {
        live = radioString(
            when {
                state.keeps -> R.string.player_let_go_keep
                view.queue[turning].way.isLessProtectedThan(ui.way) -> R.string.player_let_go_ask
                else -> R.string.player_let_go
            }
        )
        end = position(view, turning)
    } else if (pending != null) {
        live = radioString(R.string.player_tap_centre)
        end = position(view, pending)
    } else {
        live = ui.live?.text().orEmpty()
        facts = when {
            ui.facts != null -> ui.facts.text()
            view.hint && ui.look == PlayerLook.ON_AIR && view.queue.size > 1 -> radioString(R.string.player_hint)
            ui.since != null -> radioString(R.string.player_listening, lengthText((wallClock(1000) - ui.since).coerceAtLeast(0)))
            else -> ""
        }
        end = if (ui.look == PlayerLook.ON_AIR) ui.codec.orEmpty() else ""
        lock = ui.encrypted
    }
    if (live.isEmpty() && facts.isEmpty() && end.isEmpty()) return
    val style = RadioType.meta.numbers.copy(fontSize = if (s.tall) 14.sp else 13.5.sp, lineHeight = 1.35.em)
    val start = @Composable { RadioText(live, Modifier.testTag("live"), style.strong) }
    val last = @Composable {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            lock?.let {
                val said = radioString(if (it) R.string.player_encrypted else R.string.row_unencrypted)
                Box(Modifier.semantics { contentDescription = said }) { Glyph(if (it) RadioIcons.lock else RadioIcons.lockOpen, 15.dp, quiet) }
            }
            RadioText(end, Modifier.testTag("position"), style, quiet)
        }
    }
    if (s.huge && s.large) {
        Column(Modifier.appears().padding(bottom = 10.dp)) {
            start()
            if (facts.isNotEmpty()) RadioText(facts, style = style, color = quiet)
            last()
        }
    } else Row(
        Modifier.appears().fillMaxWidth().heightIn(min = 18.dp).padding(bottom = if (s.landscape) 8.dp else if (s.tall) 13.dp else 10.dp),
        Arrangement.spacedBy(7.dp)
    ) {
        start()
        RadioText(facts, Modifier.weight(1f), style, quiet)
        last()
    }
}

@Composable
private fun position(view: PlayerView, at: Int) =
    radioString(R.string.player_position, (at + 1).toString(), view.queue.size.toString())

/** The preview, in the text area only. The route is never cut; the neighbours go first when the area is low. */
@Composable
private fun Tuning(view: PlayerView, shown: Int, quiet: Color) = BoxWithConstraints(Modifier.testTag("tuning")) {
    val station = view.queue[shown]
    val line = with(LocalDensity.current) { 17.sp.toDp() } * 1.4f
    val left = maxHeight - line - 20.dp
    val neighbours = left - line * 2 >= 56.dp
    Column {
        val neighbour = @Composable { by: Int ->
            val other = view.neighbour(by, shown)
            if (neighbours && other != null) RadioText(foreign(other.name), style = RadioType.rowName.copy(fontSize = 17.sp, lineHeight = 1.3.em), color = quiet, maxLines = 1)
        }
        neighbour(-1)
        // What is left after the route.
        Box(Modifier.weight(1f, fill = false).padding(vertical = 6.dp)) {
            Fitted(foreign(station.name), 40, minOf(86.dp, if (neighbours) left - line * 2 else left), "preview", 2)
        }
        Row(Modifier.padding(bottom = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            RouteSignIcon(station.way.sign, 17.dp, LocalContentColor.current)
            RadioText((if (view.pending != null) station.way.asked else station.way.willUse).text(), Modifier.testTag("route"), RadioType.rowName.copy(fontSize = 15.sp, lineHeight = 1.3.em))
        }
        neighbour(1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Title(ui: PlayerUi, quiet: Color, s: Sizes, onCopy: () -> Unit) = BoxWithConstraints(Modifier.padding(vertical = 4.dp)) {
    val title = ui.title.text()
    val detail = ui.detail?.text().orEmpty().takeIf { s.artist || !ui.named && ui.song == null }.orEmpty()
    // A long title can be read as a whole. The next song starts small again.
    var whole by remember(title) { mutableStateOf(false) }
    var cut by remember(title) { mutableStateOf(false) }
    val detailStyle = RadioType.body.copy(fontSize = if (s.tall) 17.sp else if (s.landscape) 14.5.sp else 15.5.sp, lineHeight = 1.35.em)
    val measurer = rememberTextMeasurer()
    val gap = if (s.low || s.landscape) 4.dp else 8.dp
    // An artist gives way to the song, but a state is said in full.
    val lines = if (ui.song != null) 2 else Int.MAX_VALUE
    val taken = if (detail.isEmpty()) 0.dp else with(LocalDensity.current) {
        val laid = remember(detail, constraints.maxWidth, detailStyle, this) {
            measurer.measured(detail, detailStyle, constraints.maxWidth, lines).size.height
        }
        laid.toDp() + gap
    }
    val height = maxHeight
    val press = when {
        ui.song == null && !cut && !whole -> Modifier
        else -> Modifier.combinedClickable(
            onClickLabel = if (cut) radioString(R.string.player_whole_title) else null,
            onLongClickLabel = if (ui.song != null) radioString(R.string.player_copy_song) else null,
            onLongClick = if (ui.song != null) onCopy else null
        ) { if (cut || whole) whole = !whole }
    }
    Column(if (whole) Modifier.verticalScroll(rememberScrollState()) else Modifier) {
        Box(Modifier.clip(RadioShapes.field).then(press).semantics(mergeDescendants = true) { heading() }) {
            if (whole) RadioText(title, Modifier.testTag("title"), RadioType.display.copy(fontSize = 24.sp, lineHeight = 1.1.em))
            else Fitted(title, s.title, height - taken, "title", if (s.landscape) 2 else 3) { cut = it }
        }
        if (detail.isNotEmpty()) RadioText(detail, Modifier.padding(top = gap), detailStyle, quiet, maxLines = lines)
    }
}

private fun TextMeasurer.measured(text: String, style: TextStyle, width: Int, lines: Int) =
    scriptRuns(text).let { runs ->
        val fitted = style.leadingFor(runs)
        measure(AnnotatedString(text).withScripts(fitted, runs), fitted, maxLines = lines, constraints = Constraints(maxWidth = width.coerceAtLeast(0)))
    }

/** The largest size that fits without breaking a word. [onCut] hears whether even the smallest does not. */
@Composable
private fun Fitted(text: String, max: Int, height: Dp, tag: String, lines: Int, onCut: (Boolean) -> Unit = {}) = BoxWithConstraints {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun at(sp: Int) = RadioType.display.copy(fontSize = sp.sp, lineHeight = 1.03.em)
    val (sp, cut) = remember(text, max, height, constraints.maxWidth, density) {
        val room = with(density) { height.roundToPx() }
        fun fits(sp: Int): Boolean {
            val laid = measurer.measured(text, at(sp), constraints.maxWidth, lines)
            return !laid.hasVisualOverflow && laid.size.height <= room &&
                text.split(' ').all { measurer.measured(it, at(sp), Constraints.Infinity, 1).size.width <= constraints.maxWidth }
        }
        ((max downTo LEAST).firstOrNull(::fits) ?: LEAST).let { it to (it == LEAST && !fits(it)) }
    }
    LaunchedEffect(cut) { onCut(cut) }
    val least = if (cut) with(density) { (height.toPx() / at(sp).fontSize.toPx() / 1.1f).toInt() }.coerceIn(1, lines) else lines
    RadioText(text, Modifier.testTag(tag), at(sp), maxLines = least)
}

private const val LEAST = 24

@Composable
private fun Bars(view: PlayerView, actions: PlayerActions, quiet: Color, s: Sizes, enabled: Boolean, modifier: Modifier) = BoxWithConstraints(modifier.appears()) {
    val c = RadioTheme.colors
    val ui = view.ui
    val recording = view.recording
    val length = if (ui.record != RecordLook.RUNNING) "" else
        lengthText(recording?.lengthAt(wallClock(if (recording.phase == RecordingPhase.RECORDING) 500 else null)) ?: 0)
    val record = when (ui.record) {
        RecordLook.RUNNING -> length
        RecordLook.WAITING -> radioString(R.string.player_waiting)
        else -> radioString(R.string.player_record)
    }
    val left = view.sleepEndsAt?.let { radioString(R.string.mini_minutes, minutesLeft(it, wallClock(5000)).toString()) }
    val sleep = left ?: radioString(R.string.player_sleep)
    val sound = radioString(if (ui.silent) R.string.player_muted else R.string.player_sound)
    val wakes = view.wakesAt?.let { foreign(clock(LocalContext.current, it)) }
    val width = maxWidth
    val fit = barFit(listOfNotNull(record, sleep, wakes, sound), width, s)
    Column(verticalArrangement = Arrangement.spacedBy(s.barGap)) {
        when (ui.record) {
            RecordLook.RUNNING -> Bar(
                record, RadioIcons.stop, fit, enabled, c.rec, c.onRec, said = radioString(R.string.mini_recording_said, length),
                does = radioString(R.string.player_record_stop), options = actions.recordOptions, onClick = actions.record
            )
            RecordLook.WAITING -> Bar(
                record, RadioIcons.waiting, fit, enabled, c.onDial, c.dial, LocalContentColor.current,
                said = radioString(R.string.player_recording_waits), does = radioString(R.string.player_record_stop),
                options = actions.recordOptions, onClick = actions.record
            )
            RecordLook.READY -> Bar(
                record, RadioIcons.record, fit, enabled, c.dial, c.onDial, tint = c.rec,
                options = actions.recordOptions, onClick = actions.record
            )
            RecordLook.NOT_NOW -> Bar(
                record, RadioIcons.recordOff, fit, false, Color.Transparent, quiet, quiet.copy(alpha = 0.55f), onClick = {}
            )
        }
        Bar(
            sleep, RadioIcons.sleep, fit, enabled, c.dial, c.onDial,
            said = left?.let { radioString(R.string.player_sleep) + ", " + it }, onClick = actions.sleep
        )
        if (wakes != null) Bar(
            wakes, RadioIcons.alarm, fit, enabled, c.dial, c.onDial,
            said = radioString(R.string.alarm_title) + ", " + wakes, onClick = actions.alarms,
            // Without it, nothing says what this time is.
            sign = fit.icon ?: signBeside(wakes, width, fit, s)
        )
        if (ui.silent) Bar(
            sound, RadioIcons.mute, fit, enabled, c.onDial, c.dial, LocalContentColor.current, onClick = actions.sound
        ) else Bar(sound, RadioIcons.sound, fit, enabled, c.dial, c.onDial, onClick = actions.sound)
    }
}

/** The size of an icon that fits beside [text] although others have none. */
@Composable
private fun signBeside(text: String, width: Dp, fit: BarFit, s: Sizes): Dp? {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(text, width, density, fit) {
        fun lines(room: Dp) = with(density) { measurer.measured(text, fit.label, room.roundToPx(), Int.MAX_VALUE) }.lineCount
        val words = text.split(' ').maxOf { with(density) { measurer.measured(it, fit.label, Constraints.Infinity, 1).size.width.toDp() } }
        val room = width - fit.side * 2
        listOf(if (s.narrow) 20.dp else 22.dp, 16.dp).firstOrNull { words <= room - fit.gap - it && lines(room - fit.gap - it) <= lines(room) }
    }
}

/** The height of a bar, the room beside its words, the size of its words, and whether its icon still fits. */
private class BarFit(val height: Dp, val side: Dp, val gap: Dp, val icon: Dp?, val label: TextStyle)

/** All bars look alike, whatever they say now: the icons go before a word is broken, then the words get smaller. */
@Composable
private fun barFit(said: List<String>, width: Dp, s: Sizes): BarFit {
    val side = if (s.large && !s.huge) 12.dp else if (s.narrow) 13.dp else 16.dp
    val gap = if (s.narrow) 8.dp else 10.dp
    val icon = if (s.narrow) 20.dp else 22.dp
    // Not other sizes for every second of a recording.
    val words = said.flatMap { it.split(' ') }.map { word -> word.map { if (it.isDigit()) '0' else it }.joinToString("") }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(words, width, density, s.large, s.huge, s.narrow, s.bar) {
        fun fits(label: TextStyle, room: Dp) = words.all {
            with(density) { measurer.measured(it, label, Constraints.Infinity, 1).size.width <= room.toPx() }
        }
        val label = RadioType.label.numbers
        if ((!s.large || s.huge) && fits(label, width - side * 2 - gap - icon)) BarFit(s.bar, side, gap, icon, label)
        else BarFit(s.bar, side, gap, null, (0..4).map { label.copy(fontSize = (label.fontSize.value - it).sp) }.let { all ->
            all.firstOrNull { fits(it, width - side * 2) } ?: all.last()
        })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bar(
    text: String, icon: ImageVector, fit: BarFit, enabled: Boolean, fill: Color, words: Color, edge: Color? = null,
    tint: Color = words, said: String? = null, does: String? = null, options: (() -> Unit)? = null, onClick: () -> Unit, sign: Dp? = fit.icon
) = Row(
    Modifier.fillMaxWidth().heightIn(min = fit.height).clip(RadioShapes.round).background(fill)
        .then(if (edge != null) Modifier.border(1.5.dp, edge, RadioShapes.round) else Modifier)
        .combinedClickable(
            enabled = enabled, role = Role.Button, onClickLabel = does, onLongClick = options,
            onLongClickLabel = options?.let { radioString(R.string.player_record_options) }, onClick = onClick
        )
        .then(if (said != null) Modifier.semantics { contentDescription = said } else Modifier)
        .padding(horizontal = fit.side, vertical = 6.dp),
    Arrangement.spacedBy(fit.gap), Alignment.CenterVertically
) {
    sign?.let { Glyph(icon, it, tint, Modifier.testTag("sign")) }
    RadioText(text, style = fit.label, color = words)
}

@Composable
private fun Skip(view: PlayerView, by: Int, quiet: Color, enabled: Boolean, modifier: Modifier, round: Boolean, onSkip: () -> Unit) {
    val said = neighbourWords(view, by).orEmpty()
    val icon = if (by < 0) RadioIcons.previous else RadioIcons.next
    Row(
        modifier.appears().clip(if (round) RadioShapes.round else RadioShapes.playingRow).background(LocalContentColor.current.copy(alpha = 0.11f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onSkip)
            .semantics { contentDescription = said }
            .testTag(if (by < 0) "previous" else "next")
            .padding(horizontal = if (round) 0.dp else 8.dp),
        if (round) Arrangement.Center else Arrangement.spacedBy(5.dp), Alignment.CenterVertically
    ) {
        if (by < 0 || round) Glyph(icon, 22.dp)
        if (round) return@Row
        Column(Modifier.weight(1f).padding(vertical = 6.dp).clearAndSetSemantics {}, horizontalAlignment = if (by < 0) Alignment.Start else Alignment.End) {
            RadioText(radioString(if (by < 0) R.string.player_previous else R.string.player_next), style = RadioType.small.copy(fontWeight = FontWeight.Normal), color = quiet, maxLines = 1)
            RadioText(foreign(view.neighbour(by)?.name.orEmpty()), style = RadioType.meta.copy(fontWeight = FontWeight.Medium), maxLines = 1)
        }
        if (by > 0) Glyph(icon, 22.dp)
    }
}
