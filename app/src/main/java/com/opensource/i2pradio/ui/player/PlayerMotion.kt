package com.opensource.i2pradio.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

/** What the mini player and the player have in common. */
enum class PlayerPart { BODY, PLATE, DIAL }

/**
 * The mini player growing into the player. The two are drawn in different views, so each says where
 * its parts stand in the window, and the player draws its own from there. Nothing is laid out again
 * on the way, so a finger on the back gesture can hold it anywhere.
 */
@Stable
class PlayerMotion {
    /** 0 is the mini player and 1 the player. The spring goes a little beyond both. */
    val open = Animatable(0f, 0.0005f)

    /** Without a mini player to grow from, the player comes up from below. */
    private var grows by mutableStateOf(false)

    /** Where the mini player was seen last. It can leave while the player is on its way to it. */
    internal val mini = mutableStateMapOf<PlayerPart, Rect>()

    /** The parts of the mini player that are there now. */
    internal val there = mutableSetOf<PlayerPart>()
    internal val player = mutableStateMapOf<PlayerPart, Rect>()

    /**
     * Before the player leaves one of its ends. What is decided there holds until it has arrived,
     * also when it turns round, or it would jump from one way to the other. [miniShown] is whether
     * the mini player can be seen, if it is there at all.
     */
    fun begin(miniShown: Boolean) {
        if (open.value > 0f && open.value < 1f) return
        mini.keys.retainAll(there)
        grows = miniShown && PlayerPart.BODY in there
    }

    /** How far a stretch of the way is done. */
    internal fun part(from: Float, to: Float) = ((open.value - from) / (to - from)).coerceIn(0f, 1f)

    internal val ground get() = if (grows) part(0f, 0.5f) else 1f

    /** Words and buttons that the mini player has not. */
    internal val words get() = if (grows) part(0.6f, 1f) else 1f

    /** The names stand beside the plate and come with it, so they can come earlier. */
    internal val names get() = if (grows) part(0.3f, 0.9f) else 1f

    /** The title is below them, where most of the way other things stand. */
    internal val title get() = if (grows) part(0.85f, 1f) else 1f

    /** At the start it lies on the mini player, whose words show through until it is solid. */
    internal val body get() = if (grows) part(0f, 0.2f) else 1f

    /** The aerial comes last. */
    internal val aerial get() = if (grows) part(0.6f, 1f) else 1f

    internal fun below(height: Float) = if (grows) 0f else (1 - open.value).coerceAtLeast(0f) * height

    /** Where [part] stands now, seen from its place in the player. */
    internal fun rect(part: PlayerPart): Rect? {
        val to = player[part] ?: return null
        val from = mini[part]
        val now = if (!grows || from == null) to else lerp(from, to, open.value)
        return now.translate(-to.topLeft)
    }

    companion object {
        val SPRING = spring(dampingRatio = 0.8f, stiffness = 380f, visibilityThreshold = 0.0005f)
    }
}

/** Null where the player does not open and close, such as in the pane of a tablet. */
val LocalPlayerMotion = staticCompositionLocalOf<PlayerMotion?> { null }

private fun LayoutCoordinates.inWindow() = Rect(positionInWindow(), size.toSize())

/** This is [part] in the mini player. */
@Composable
fun Modifier.miniPart(part: PlayerPart): Modifier {
    val motion = LocalPlayerMotion.current ?: return this
    DisposableEffect(motion, part) { onDispose { motion.there -= part } }
    return onGloballyPositioned {
        motion.there += part
        motion.mini[part] = it.inWindow()
    }
}

/** This is [part] in the player, and comes from its place in the mini player. */
@Composable
internal fun Modifier.playerPart(part: PlayerPart): Modifier {
    val motion = LocalPlayerMotion.current ?: return this
    // The empty padding keeps the layer out of the place that is measured.
    return onGloballyPositioned { motion.player[part] = it.inWindow() }.padding(0.dp).graphicsLayer {
        val now = motion.rect(part) ?: return@graphicsLayer
        if (size.width <= 0 || size.height <= 0) return@graphicsLayer
        transformOrigin = TransformOrigin(0f, 0f)
        translationX = now.left
        translationY = now.top
        scaleX = now.width / size.width
        scaleY = now.height / size.height
    }
}

/** Only the player has this, so it appears on the way. */
@Composable
internal fun Modifier.appears(): Modifier {
    val motion = LocalPlayerMotion.current ?: return this
    return graphicsLayer {
        alpha = motion.words
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}

/** The same for the names, or the [title], which move with the plate and so never lie on it. */
@Composable
internal fun Modifier.appearsWithPlate(title: Boolean = false): Modifier {
    val motion = LocalPlayerMotion.current ?: return this
    return graphicsLayer {
        alpha = if (title) motion.title else motion.names
        compositingStrategy = CompositingStrategy.ModulateAlpha
        val plate = motion.rect(PlayerPart.PLATE) ?: return@graphicsLayer
        translationX = plate.left
        translationY = plate.top
    }
}

/** The aerial stands on the radio also while that is on its way. */
@Composable
internal fun Modifier.standsOnRadio(): Modifier {
    val motion = LocalPlayerMotion.current ?: return this
    return graphicsLayer { translationY = motion.rect(PlayerPart.BODY)?.top ?: 0f }
}

/** The whole player, with the ground that covers the places. */
@Composable
internal fun Modifier.playerGround(color: Color): Modifier {
    val motion = LocalPlayerMotion.current ?: return drawBehind { drawRect(color) }
    return graphicsLayer { translationY = motion.below(size.height) }.drawBehind { drawRect(color, alpha = motion.ground) }
}

/** The body of the radio. [fill] is only read while drawing. */
@Composable
internal fun Modifier.radioBody(corner: Dp, edge: Color?, fill: () -> Color): Modifier {
    val motion = LocalPlayerMotion.current
    if (motion == null) return clip(BodyShape(null, corner)).drawBehind { drawRect(fill()) }.edge(null, corner, edge)
    return onGloballyPositioned { motion.player[PlayerPart.BODY] = it.inWindow() }.padding(0.dp).graphicsLayer {
        alpha = motion.body
        // Drawn at once, a layer would be cut where the radio will end.
        compositingStrategy = CompositingStrategy.ModulateAlpha
        clip = true
        // Another shape for every step, or the old outline would be kept.
        shape = BodyShape(motion.rect(PlayerPart.BODY)?.let { it to motion.open.value }, corner)
    }.drawBehind {
        val now = motion.rect(PlayerPart.BODY) ?: Rect(Offset.Zero, size)
        drawRect(fill(), now.topLeft, now.size)
    }.edge(motion, corner, edge)
}

private fun Modifier.edge(motion: PlayerMotion?, corner: Dp, color: Color?) = if (color == null) this else drawWithContent {
    drawContent()
    val line = 4.dp.toPx()
    val body = bodyOf(size, motion?.rect(PlayerPart.BODY)?.let { it to motion.open.value }, corner)
    drawRoundRect(
        color, Offset(body.left + line / 2, body.top + line / 2), Size(body.width - line, body.height - line),
        CornerRadius((body.topLeftCornerRadius.x - line / 2).coerceAtLeast(0f)), Stroke(line)
    )
}

/** From the corners of the mini player to those of the radio. */
private fun Density.bodyOf(size: Size, moving: Pair<Rect, Float>?, corner: Dp): RoundRect {
    val radius = if (moving == null) corner else androidx.compose.ui.unit.lerp(28.dp, corner, moving.second.coerceIn(0f, 1f))
    return RoundRect(moving?.first ?: Rect(Offset.Zero, size), CornerRadius(radius.toPx()))
}

private data class BodyShape(val moving: Pair<Rect, Float>?, val corner: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(density.bodyOf(size, moving, corner))
}
