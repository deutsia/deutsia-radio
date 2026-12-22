package com.opensource.i2pradio.ui.trial

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.player.Aerial
import com.opensource.i2pradio.ui.player.AerialColors
import com.opensource.i2pradio.ui.player.AerialState
import com.opensource.i2pradio.ui.player.Dial
import com.opensource.i2pradio.ui.player.DialColors
import com.opensource.i2pradio.ui.player.DialFace
import com.opensource.i2pradio.ui.player.DialState
import com.opensource.i2pradio.ui.player.DialWords
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.player.aerialFoot
import com.opensource.i2pradio.ui.player.isLessProtectedThan
import com.opensource.i2pradio.ui.player.rememberDialState
import com.opensource.i2pradio.ui.player.sign
import com.opensource.i2pradio.ui.theme.Geologica
import com.opensource.i2pradio.ui.theme.LocalRadioColors
import com.opensource.i2pradio.ui.theme.Mode
import com.opensource.i2pradio.ui.theme.RadioColors
import com.opensource.i2pradio.ui.theme.Scheme
import com.opensource.i2pradio.ui.theme.StationColor
import kotlinx.coroutines.delay

const val QUESTION_MS = 10_000L

/** Sizes by screen, as in the layout function of the mockups (player.py). */
private class Sizes(val width: Dp, height: Dp, val z: Float) {
    val narrow = width < 380.dp
    val tall = height >= 880.dp
    val low = height < 720.dp
    val large = z > 1.1f

    /** From here the strip replaces the aerial, the dial row is pinned and the rest scrolls. */
    val huge = z >= if (low) 1.25f else 1.4f

    /** The height of the aerial. The header is taller if its words need it. */
    val header = if (tall) 140.dp else if (low) 92.dp else 116.dp
    val pad = if (narrow) 16.dp else 20.dp
    val art = if (tall) 124.dp else if (low || large) 64.dp else 96.dp
    val dial = when {
        large || (low && width < 400.dp) -> 168.dp
        width >= 400.dp && height < 800.dp -> 188.dp
        width >= 400.dp -> 196.dp
        else -> 180.dp
    }
    val gap = if (dial > 190.dp) 16.dp else if (low) 7.dp else 11.dp
    val neighbours = if (low) 50.dp else 58.dp
    val title = if (tall) 56 else if (narrow) 46 else 48
}

/** What the text area and the facts line say. */
private class Said(val title: String, val detail: String, val live: String, val facts: String = "", val codec: String = "")

@Composable
fun TrialScreen(
    player: TrialPlayer,
    dark: Boolean,
    hint: Boolean,
    onTurned: () -> Unit,
    onDark: () -> Unit,
    onClose: () -> Unit,
    limited: Boolean = true
) {
    val state = rememberDialState()
    if (limited) QuestionLimit(player, state)
    val c = remember(dark) { TrialColors(dark) }
    val style = TextStyle(
        fontFamily = Geologica,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
    )
    CompositionLocalProvider(
        LocalTextStyle provides style, LocalContentColor provides c.ink,
        LocalRadioColors provides remember(dark) { RadioColors.of(Scheme.CREAM, if (dark) Mode.DARK else Mode.LIGHT) }
    ) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(c.page)
                // While a station waits for a yes, a tap anywhere else is a no.
                .pointerInput(player) { detectTapGestures { player.dropPending() } }
        ) {
            val sizes = Sizes(maxWidth, maxHeight, LocalDensity.current.fontScale)
            val bars = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            Column(
                Modifier.fillMaxSize()
                    .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                    .padding(bottom = maxOf(bars, if (sizes.tall) 26.dp else 20.dp))
            ) {
                Header(player, c, sizes, onClose)
                Radio(player, state, c, sizes, hint, onTurned, onDark, Modifier.weight(1f))
            }
        }
    }
}

/** A question ends by itself, or the centre would never again stop what is still playing. */
@Composable
private fun QuestionLimit(player: TrialPlayer, state: DialState) {
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(player.pending, state.touched) {
        // Never under a finger: the dial would jump back and the turn would die.
        if (player.pending == null || state.touched) return@LaunchedEffect
        // Some people need longer, and tell the system so.
        delay(accessibility?.calculateRecommendedTimeoutMillis(QUESTION_MS, containsText = true, containsControls = true) ?: QUESTION_MS)
        if (!state.touched) player.dropPending()
    }
}

/** What the route is doing now. Only a playing station may claim "through". */
private fun routeWords(player: TrialPlayer): Pair<Int, Int?> {
    val route = player.station.route
    return when (player.phase) {
        TrialPhase.PLAYING -> route.through to route.detail
        TrialPhase.CONNECTING -> R.string.trial_connecting to R.string.trial_connecting_detail
        TrialPhase.STOPPED -> route.willUse to R.string.trial_nothing_connected
        TrialPhase.BLOCKED -> R.string.trial_tor_required to R.string.trial_nothing_sent
        TrialPhase.I2P_DOWN -> R.string.trial_needs_i2p to R.string.trial_nothing_sent
        TrialPhase.NOTHING -> R.string.trial_own_routes to null
    }
}

private val TrialPlayer.hidesNow
    get() = phase == TrialPhase.PLAYING && (station.route == ProxyType.TOR || station.route == ProxyType.I2P)

@Composable
private fun Header(player: TrialPlayer, c: TrialColors, s: Sizes, onClose: () -> Unit) {
    val phase = player.phase
    if (s.huge || phase == TrialPhase.BLOCKED || phase == TrialPhase.NOTHING) {
        Strip(player, c, onClose.takeIf { s.huge })
        if (s.huge) return Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(52.dp)) {
            if (phase == TrialPhase.BLOCKED) RouteAerial(player, c, s, 52.dp)
            Close(c.ink, onClose, Modifier.padding(start = if (s.narrow) 4.dp else 8.dp))
        }
        return
    }
    val route = player.station.route
    val (first, second) = routeWords(player)
    val start = (if (s.narrow) 18.dp else 22.dp) + if (s.low) 34.dp else 0.dp
    val width = if (s.tall) 184.dp else 156.dp
    Box(Modifier.fillMaxWidth().heightIn(min = s.header)) {
        // It stands on the radio, also when the words make the header taller.
        Box(Modifier.matchParentSize()) {
            RouteAerial(player, c, s, s.header, Modifier.align(Alignment.BottomStart).height(s.header))
        }
        Close(c.ink, onClose, Modifier.padding(start = if (s.narrow) 4.dp else 8.dp).offset(y = if (s.low) 0.dp else 2.dp))
        Column(
            Modifier
                .padding(start = start, top = if (s.tall) 52.dp else if (s.low) 10.dp else 42.dp, bottom = if (s.large) 10.dp else 0.dp)
                .width(width).testTag("header")
        ) {
            Text(
                stringResource(first), fontSize = if (s.tall) 26.sp else 23.sp, lineHeight = 1.1.em,
                fontWeight = FontWeight.SemiBold, letterSpacing = (-0.03).em,
                color = if (player.hidesNow) c.hidden else c.ink
            )
            if (second != null) Text(
                stringResource(second), fontSize = if (s.tall) 14.sp else 13.5.sp, lineHeight = 1.28.em,
                color = if (route == ProxyType.NONE && phase == TrialPhase.PLAYING) c.ink else c.ink2,
                // More lines reach further down, where the rod is.
                modifier = Modifier.padding(top = 3.dp)
                    .width(if (s.large) minOf(width, aerialFoot(s.width, s.header) - start) else width)
            )
        }
    }
}

@Composable
private fun RouteAerial(player: TrialPlayer, c: TrialColors, s: Sizes, height: Dp, modifier: Modifier = Modifier) = Aerial(
    player.station.route,
    when (player.phase) {
        TrialPhase.PLAYING -> AerialState.UP
        TrialPhase.CONNECTING -> AerialState.CONNECTING
        TrialPhase.BLOCKED -> AerialState.BLOCKED
        else -> AerialState.STOPPED
    },
    s.width, height, AerialColors(c.ink, c.hidden, c.badText, c.page), modifier
)

@Composable
private fun Close(tint: Color, onClose: () -> Unit, modifier: Modifier) =
    IconButton(RadioIcons.down, stringResource(R.string.trial_close), tint, modifier, onClick = onClose)

/** With large text it is the whole header, so it also holds the way back and the fix that the dial has no room for. */
@Composable
private fun Strip(player: TrialPlayer, c: TrialColors, onClose: (() -> Unit)?) {
    val phase = player.phase
    val route = player.station.route
    val (first, second) = routeWords(player)
    val blocked = phase == TrialPhase.BLOCKED
    val ink = if (blocked) Color.White else c.ink
    val fix = when {
        blocked -> R.string.trial_start_tor
        phase == TrialPhase.I2P_DOWN && onClose != null -> R.string.trial_try_again
        else -> null
    }
    val button = @Composable { modifier: Modifier ->
        if (fix != null) Text(
            stringResource(fix), color = if (blocked) c.knob else c.page, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = modifier.clip(CircleShape).background(if (blocked) Color.White else c.ink)
                .clickable(role = Role.Button) { player.centre() }.padding(horizontal = 16.dp, vertical = 14.dp)
        )
    }
    Row(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(if (blocked) c.bad else c.panel).heightIn(min = if (blocked) 60.dp else 48.dp).height(IntrinsicSize.Min)
            .testTag("strip"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (blocked) Box(Modifier.fillMaxHeight().width(50.dp).background(Color.White), Alignment.Center) {
            RouteSignIcon(RouteSign.BLOCKED, 30.dp, c.bad, Color.White)
        } else RouteSignIcon(
            when (phase) {
                TrialPhase.NOTHING -> RouteSign.OWN
                TrialPhase.CONNECTING -> RouteSign.CONNECTING
                else -> route.sign
            },
            26.dp, if (player.hidesNow) c.hidden else c.ink, modifier = Modifier.padding(start = 16.dp).size(26.dp)
        )
        Column(Modifier.weight(1f).padding(start = 13.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(first), color = ink, fontSize = 15.sp, lineHeight = 1.25.em, fontWeight = FontWeight.SemiBold)
                    if (second != null) Text(stringResource(second), color = ink, fontSize = 13.5.sp, lineHeight = 1.25.em)
                }
                if (onClose != null) Close(ink, onClose, Modifier.padding(horizontal = 4.dp))
                else if (!blocked) Icon(RadioIcons.right, null, Modifier.padding(horizontal = 16.dp).size(19.dp))
            }
            // Beside large words the button would leave them no room.
            if (onClose != null) button(Modifier.padding(top = 8.dp, end = 13.dp).fillMaxWidth())
        }
        if (onClose == null) button(Modifier.padding(8.dp))
    }
}

@Composable
private fun Radio(
    player: TrialPlayer, state: DialState, c: TrialColors, s: Sizes, hint: Boolean,
    onTurned: () -> Unit, onDark: () -> Unit, modifier: Modifier
) {
    val phase = player.phase
    val cabinet = StationColor.entries[player.station.cabinet]
    val onAir = phase == TrialPhase.PLAYING
    // Read only while drawing, or the whole radio would be composed again in every frame of the fade.
    val body = animateColorAsState(if (onAir) cabinet.deep else c.off, tween(300), label = "body")
    val on2 = if (onAir) c.on.copy(alpha = 0.8f).compositeOver(cabinet.deep) else c.offOn2
    val edge = when (phase) {
        TrialPhase.CONNECTING -> cabinet.bright
        TrialPhase.BLOCKED -> c.badEdge
        else -> null
    }
    val shape = RoundedCornerShape(if (s.narrow) 40.dp else 44.dp)
    // Everything but the text and the handle belongs to the station that plays, and waits.
    val waits = state.preview != null || player.pending != null
    val dim = Modifier.alpha(if (waits) 0.38f else 1f)

    CompositionLocalProvider(LocalContentColor provides c.on) {
        Column(
            modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(shape).drawBehind { drawRect(body.value) }
                .then(if (edge != null) Modifier.border(4.dp, edge, shape) else Modifier)
                .testTag("radio")
                .padding(s.pad)
        ) {
            if (s.huge) {
                val shown = state.preview ?: player.pending
                if (shown != null) {
                    Box(Modifier.weight(1f), Alignment.CenterStart) { Tuning(player, shown, on2) }
                    Facts(player, state, on2, hint, s)
                } else Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Station(player, c, on2, s, true, onDark, Modifier)
                    Spacer(Modifier.height(16.dp))
                    val said = said(player)
                    Text(said.title, color = c.on, fontSize = 26.sp, lineHeight = 1.05.em, fontWeight = FontWeight.SemiBold)
                    if (said.detail.isNotEmpty()) Text(said.detail, color = on2, fontSize = 15.5.sp, modifier = Modifier.padding(vertical = 8.dp))
                    Facts(player, state, on2, hint, s)
                    if (phase == TrialPhase.NOTHING) Find(player, c)
                    else Bars(player, c, on2, s, true, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(12.dp))
                }
                LtrRow {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically
                    ) {
                        Skip(player, -1, on2, !waits, dim.size(56.dp), true)
                        TheDial(player, state, c, s, onTurned)
                        Skip(player, 1, on2, !waits, dim.size(56.dp), true)
                    }
                }
                return@Column
            }
            Station(player, c, on2, s, !waits, onDark, dim)
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.CenterStart) {
                val shown = state.preview ?: player.pending
                if (shown != null) Tuning(player, shown, on2)
                else said(player).let { Title(it.title, it.detail, c.on, on2, s) }
            }
            Facts(player, state, on2, hint, s)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                val left = s.width - 24.dp - s.pad * 2 - s.dial - if (s.large) 10.dp else if (s.narrow) 12.dp else 16.dp
                Bars(player, c, on2, s, !waits, dim.width(left))
                TheDial(player, state, c, s, onTurned)
            }
            Spacer(Modifier.height(if (s.tall) 16.dp else 12.dp))
            if (phase == TrialPhase.NOTHING) {
                Find(player, c)
            } else LtrRow {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    Skip(player, -1, on2, !waits, dim.weight(1f).heightIn(min = s.neighbours), false)
                    Skip(player, 1, on2, !waits, dim.weight(1f).heightIn(min = s.neighbours), false)
                }
            }
        }
    }
}

@Composable
private fun Find(player: TrialPlayer, c: TrialColors) = Text(
    stringResource(R.string.trial_find), color = c.knob, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold,
    textAlign = TextAlign.Center,
    modifier = Modifier.fillMaxWidth().clip(CircleShape).background(c.dial)
        .clickable(role = Role.Button) { player.show(TrialPhase.PLAYING) }.padding(vertical = 18.dp)
)

/** Previous stays on the left in every language, like the way the dial turns. */
@Composable
private fun LtrRow(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)

@Composable
private fun TheDial(player: TrialPlayer, state: DialState, c: TrialColors, s: Sizes, onTurned: () -> Unit) {
    val at = player.pending ?: player.index
    val station = player.stations[at]
    val face = when {
        player.pending != null -> DialFace.Play
        else -> when (player.phase) {
            TrialPhase.PLAYING -> DialFace.Stop
            TrialPhase.CONNECTING -> DialFace.Connecting
            TrialPhase.STOPPED -> DialFace.Play
            TrialPhase.BLOCKED -> DialFace.Fix(stringResource(R.string.trial_start_tor))
            TrialPhase.I2P_DOWN -> DialFace.Fix(stringResource(R.string.trial_try_again))
            TrialPhase.NOTHING -> DialFace.Empty
        }
    }
    val action = when (face) {
        DialFace.Stop, DialFace.Connecting -> stringResource(R.string.trial_stop)
        is DialFace.Fix -> face.text
        else -> stringResource(R.string.trial_play)
    }
    val route = when {
        player.pending == null && player.phase == TrialPhase.PLAYING -> station.route.through
        player.phase == TrialPhase.CONNECTING -> R.string.trial_connecting
        else -> station.route.willUse
    }
    val nothing = player.phase == TrialPhase.NOTHING
    Dial(
        stations = player.stations.size,
        index = at,
        from = player.index.takeIf { player.pending != null },
        face = face,
        words = DialWords(
            if (nothing) stringResource(R.string.trial_pick)
            else stringResource(R.string.trial_dial, action, station.name, stringResource(route), at + 1, player.stations.size),
            action,
            neighbourWords(player, 1).takeUnless { nothing },
            neighbourWords(player, -1).takeUnless { nothing }
        ),
        colors = DialColors(c.dial, c.knob, c.mark, c.on),
        size = s.dial,
        textStyle = LocalTextStyle.current,
        onCentre = player::centre,
        onRelease = { onTurned(); player.release(it) },
        onNext = { player.skip(1) },
        onPrevious = { player.skip(-1) },
        state = state,
        modifier = Modifier.testTag("dial")
    )
}

@Composable
private fun neighbourWords(player: TrialPlayer, by: Int): String {
    val to = player.neighbour(by)
    return stringResource(
        R.string.trial_neighbour,
        stringResource(if (by > 0) R.string.trial_next else R.string.trial_previous),
        to.name, stringResource(to.route.willUse)
    )
}

@Composable
private fun Station(player: TrialPlayer, c: TrialColors, on2: Color, s: Sizes, enabled: Boolean, onDark: () -> Unit, modifier: Modifier) {
    if (player.phase == TrialPhase.NOTHING) {
        Row(Modifier.fillMaxWidth().offset(8.dp, (-8).dp), Arrangement.End) { More(player, enabled, onDark) }
        return
    }
    val station = player.station
    // The title place already says the name when there is no song.
    val named = said(player).title == station.name
    val first = if (named) station.about else station.name
    val second = if (named) station.codec else station.about
    val names = @Composable { mod: Modifier ->
        Column(mod) {
            Text(
                first, fontSize = if (s.tall) 19.sp else if (s.art < 90.dp) 16.5.sp else 17.sp, lineHeight = 1.2.em,
                fontWeight = FontWeight.Medium, letterSpacing = (-0.018).em, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (!s.large) Text(second, fontSize = 14.sp, lineHeight = 1.3.em, color = on2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
    }
    val buttons = @Composable { mod: Modifier ->
        Row(mod) {
            val liked = stringResource(R.string.trial_liked)
            Box(
                Modifier.size(48.dp).clip(CircleShape)
                    .toggleable(player.liked, enabled, Role.Checkbox) { player.like(it) }
                    .semantics { contentDescription = liked },
                Alignment.Center
            ) { Icon(if (player.liked) RadioIcons.heart else RadioIcons.heartEmpty, null, Modifier.size(26.dp)) }
            More(player, enabled, onDark)
        }
    }
    if (s.art >= 96.dp) {
        Row(modifier.fillMaxWidth().height(s.art), Arrangement.spacedBy(if (s.tall) 16.dp else 13.dp)) {
            TrialPlate(station, s.art)
            Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.SpaceBetween) {
                buttons(Modifier.align(Alignment.End).offset(8.dp, (-8).dp))
                names(Modifier.padding(bottom = 2.dp))
            }
        }
    } else {
        Row(modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            TrialPlate(station, s.art)
            names(Modifier.weight(1f))
            buttons(Modifier.offset(x = 10.dp))
        }
    }
}

@Composable
private fun More(player: TrialPlayer, enabled: Boolean, onDark: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(RadioIcons.more, stringResource(R.string.trial_more), LocalContentColor.current, Modifier.testTag("menu"), 40.dp, enabled) { open = true }
        DropdownMenu(open, { open = false }, containerColor = Color.White) {
            CompositionLocalProvider(LocalContentColor provides Color.Black) {
                val item = @Composable { text: String, action: () -> Unit ->
                    DropdownMenuItem({ Text(text, color = Color.Black, fontSize = 15.sp) }, { open = false; action() })
                }
                for (n in listOf(5, 38, 200)) item(stringResource(R.string.trial_menu_list, n)) { player.show(TrialPhase.PLAYING, n) }
                item(stringResource(R.string.trial_menu_state, stringResource(R.string.trial_tor_down))) { player.show(TrialPhase.BLOCKED) }
                item(stringResource(R.string.trial_menu_state, stringResource(R.string.trial_i2p_down))) { player.show(TrialPhase.I2P_DOWN) }
                item(stringResource(R.string.trial_menu_state, stringResource(R.string.trial_pick))) { player.show(TrialPhase.NOTHING) }
                item(stringResource(R.string.trial_menu_colours), onDark)
                item(stringResource(R.string.trial_menu_counts, player.stops, player.plays, player.questions, player.kept)) {}
            }
        }
    }
}

@Composable
private fun said(player: TrialPlayer): Said {
    val station = player.station
    return when (player.phase) {
        TrialPhase.PLAYING -> Said(
            station.title.ifEmpty { station.name }, station.artist,
            stringResource(R.string.trial_live), stringResource(R.string.trial_listening, "1:16:04"), station.codec
        )
        TrialPhase.CONNECTING -> Said(station.name, stringResource(R.string.trial_waiting), stringResource(R.string.trial_connecting))
        TrialPhase.STOPPED -> Said(station.name, stringResource(R.string.trial_you_stopped), stringResource(R.string.trial_stopped))
        TrialPhase.BLOCKED -> Said(stringResource(R.string.trial_tor_down), stringResource(R.string.trial_tor_down_detail), stringResource(R.string.trial_blocked))
        TrialPhase.I2P_DOWN -> Said(stringResource(R.string.trial_i2p_down), stringResource(R.string.trial_i2p_down_detail), stringResource(R.string.trial_stopped))
        TrialPhase.NOTHING -> Said(stringResource(R.string.trial_pick), stringResource(R.string.trial_pick_detail), "")
    }
}

@Composable
private fun Facts(player: TrialPlayer, state: DialState, on2: Color, hint: Boolean, s: Sizes) {
    val shown = state.preview
    val pending = player.pending
    val live: String
    var facts = ""
    val end: String
    if (shown != null) {
        live = stringResource(
            when {
                state.keeps -> R.string.trial_let_go_keep
                player.stations[shown].route.isLessProtectedThan(player.station.route) -> R.string.trial_let_go_ask
                else -> R.string.trial_let_go
            }
        )
        end = stringResource(R.string.trial_position, shown + 1, player.stations.size)
    } else if (pending != null) {
        live = stringResource(R.string.trial_tap_centre)
        end = stringResource(R.string.trial_position, pending + 1, player.stations.size)
    } else {
        val said = said(player)
        live = said.live
        facts = if (hint && player.phase == TrialPhase.PLAYING) stringResource(R.string.trial_hint) else said.facts
        end = said.codec
    }
    val size = if (s.tall) 14.sp else 13.5.sp
    val numbers = LocalTextStyle.current.copy(fontFeatureSettings = "tnum", lineHeight = 1.35.em)
    val start = @Composable { Text(live, fontSize = size, fontWeight = FontWeight.SemiBold, style = numbers, modifier = Modifier.testTag("live")) }
    val last = @Composable { Text(end, fontSize = size, color = on2, style = numbers, modifier = Modifier.testTag("position")) }
    if (s.huge) {
        Column(Modifier.padding(bottom = 10.dp)) {
            start()
            if (facts.isNotEmpty()) Text(facts, fontSize = size, color = on2, style = numbers)
            last()
        }
    } else Row(
        Modifier.fillMaxWidth().heightIn(min = 18.dp).padding(bottom = if (s.tall) 13.dp else 10.dp),
        Arrangement.spacedBy(7.dp)
    ) {
        start()
        Text(facts, fontSize = size, color = on2, style = numbers, modifier = Modifier.weight(1f))
        last()
    }
}

/** The preview, in the text area only. The route is never cut; the neighbours go first when the area is low. */
@Composable
private fun Tuning(player: TrialPlayer, shown: Int, on2: Color) = BoxWithConstraints(Modifier.testTag("tuning")) {
    val station = player.stations[shown]
    val on = LocalContentColor.current
    val line = with(LocalDensity.current) { 17.sp.toDp() } * 1.4f
    val left = maxHeight - line - 20.dp
    val neighbours = left - line * 2 >= 56.dp
    Column {
        val neighbour = @Composable { by: Int ->
            if (neighbours) Text(player.neighbour(by, shown).name, fontSize = 17.sp, lineHeight = 1.3.em, color = on2, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        neighbour(-1)
        Box(Modifier.padding(vertical = 6.dp)) {
            Fitted(station.name, 40, minOf(86.dp, if (neighbours) left - line * 2 else left), on, "preview", 2)
        }
        Row(Modifier.padding(bottom = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            RouteSignIcon(station.route.sign, 17.dp, on)
            Text(stringResource(station.route.willUse), fontSize = 15.sp, lineHeight = 1.3.em, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("route"))
        }
        neighbour(1)
    }
}

@Composable
private fun Title(title: String, detail: String, on: Color, on2: Color, s: Sizes) = BoxWithConstraints(Modifier.padding(vertical = 4.dp)) {
    val detailStyle = LocalTextStyle.current.copy(fontSize = if (s.tall) 17.sp else 15.5.sp, lineHeight = 1.35.em)
    val measurer = rememberTextMeasurer()
    val gap = if (s.low) 5.dp else 8.dp
    val height = maxHeight
    val taken = if (detail.isEmpty()) 0.dp else with(LocalDensity.current) {
        measurer.measure(detail, detailStyle, constraints = Constraints(maxWidth = constraints.maxWidth)).size.height.toDp() + gap
    }
    Column {
        Fitted(title, s.title, height - taken, on, "title", 3)
        if (detail.isNotEmpty()) Text(detail, color = on2, style = detailStyle, modifier = Modifier.padding(top = gap))
    }
}

/** The largest size that fits without breaking a word. */
@Composable
private fun Fitted(text: String, max: Int, height: Dp, color: Color, tag: String, lines: Int) = BoxWithConstraints {
    val measurer = rememberTextMeasurer()
    val base = LocalTextStyle.current
    val density = LocalDensity.current
    // Letter spacing pulls joined scripts apart, and they need more room above and below.
    val joined = text.any { it in '\u0600'..'\u06FF' }
    fun at(sp: Int) = base.copy(
        color = color, fontSize = sp.sp, fontWeight = FontWeight.SemiBold,
        lineHeight = if (joined) 1.25.em else 1.03.em, letterSpacing = if (joined) 0.em else (-0.042).em,
        lineBreak = LineBreak.Heading
    )
    val sp = remember(text, max, height, constraints.maxWidth, density) {
        val room = with(density) { height.roundToPx() }
        (max downTo 24).firstOrNull { sp ->
            val laid = measurer.measure(text, at(sp), maxLines = lines, constraints = Constraints(maxWidth = constraints.maxWidth))
            !laid.hasVisualOverflow && laid.size.height <= room &&
                text.split(' ').all { measurer.measure(it, at(sp), maxLines = 1).size.width <= constraints.maxWidth }
        } ?: 24
    }
    Text(text, style = at(sp), maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag(tag))
}

@Composable
private fun Bars(player: TrialPlayer, c: TrialColors, on2: Color, s: Sizes, enabled: Boolean, modifier: Modifier) =
    Column(modifier, Arrangement.spacedBy(s.gap)) {
        val recordable = player.phase == TrialPhase.PLAYING
        Bar(R.string.trial_record, if (recordable) RadioIcons.record else RadioIcons.recordOff, if (recordable) c.record else on2, c, on2, s, enabled, recordable)
        Bar(R.string.trial_sleep, RadioIcons.sleep, c.knob, c, on2, s, enabled, true)
        Bar(R.string.trial_sound, RadioIcons.sound, c.knob, c, on2, s, enabled, true)
    }

@Composable
private fun Bar(text: Int, icon: ImageVector, tint: Color, c: TrialColors, on2: Color, s: Sizes, enabled: Boolean, possible: Boolean) =
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(CircleShape)
            .then(if (possible) Modifier.background(c.dial) else Modifier.border(1.5.dp, on2.copy(alpha = 0.55f), CircleShape))
            .clickable(enabled = enabled && possible, role = Role.Button) {}
            .padding(horizontal = if (s.large) 12.dp else if (s.narrow) 13.dp else 16.dp, vertical = 6.dp),
        Arrangement.spacedBy(if (s.narrow) 8.dp else 10.dp), Alignment.CenterVertically
    ) {
        if (!s.large) Icon(icon, null, Modifier.size(if (s.narrow) 20.dp else 22.dp), tint)
        Text(stringResource(text), fontSize = 15.5.sp, lineHeight = 1.15.em, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.01).em, color = if (possible) c.knob else on2)
    }

@Composable
private fun Skip(player: TrialPlayer, by: Int, on2: Color, enabled: Boolean, modifier: Modifier, round: Boolean) {
    val said = neighbourWords(player, by)
    val on = LocalContentColor.current
    val icon = if (by < 0) RadioIcons.previous else RadioIcons.next
    Row(
        modifier.clip(if (round) CircleShape else RoundedCornerShape(20.dp)).background(on.copy(alpha = 0.11f))
            .clickable(enabled = enabled, role = Role.Button) { player.skip(by) }
            .semantics { contentDescription = said }
            .testTag(if (by < 0) "previous" else "next")
            .padding(horizontal = if (round) 0.dp else 8.dp),
        if (round) Arrangement.Center else Arrangement.spacedBy(5.dp), Alignment.CenterVertically
    ) {
        if (by < 0 || round) Icon(icon, null, Modifier.size(22.dp))
        if (round) return@Row
        Column(Modifier.weight(1f).padding(vertical = 6.dp).clearAndSetSemantics {}, horizontalAlignment = if (by < 0) Alignment.Start else Alignment.End) {
            Text(stringResource(if (by < 0) R.string.trial_previous else R.string.trial_next), fontSize = 12.5.sp, lineHeight = 1.3.em, color = on2)
            Text(player.neighbour(by).name, fontSize = 13.sp, lineHeight = 1.3.em, fontWeight = FontWeight.Medium, letterSpacing = (-0.01).em, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (by > 0) Icon(icon, null, Modifier.size(22.dp))
    }
}

@Composable
private fun IconButton(
    icon: ImageVector, label: String, tint: Color, modifier: Modifier = Modifier,
    width: Dp = 48.dp, enabled: Boolean = true, onClick: () -> Unit
) = Box(
    modifier.size(width, 48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label },
    Alignment.Center
) { Icon(icon, null, Modifier.size(26.dp), tint) }

private val ProxyType.through
    get() = when (this) {
        ProxyType.TOR -> R.string.trial_through_tor
        ProxyType.I2P -> R.string.trial_through_i2p
        ProxyType.CUSTOM -> R.string.trial_through_proxy
        ProxyType.NONE -> R.string.trial_direct
    }

private val ProxyType.detail
    get() = when (this) {
        ProxyType.TOR, ProxyType.I2P -> R.string.trial_hidden_detail
        ProxyType.CUSTOM -> R.string.trial_proxy_detail
        ProxyType.NONE -> R.string.trial_direct_detail
    }

private val ProxyType.willUse
    get() = when (this) {
        ProxyType.TOR -> R.string.trial_will_tor
        ProxyType.I2P -> R.string.trial_will_i2p
        ProxyType.CUSTOM -> R.string.trial_will_proxy
        ProxyType.NONE -> R.string.trial_will_direct
    }
