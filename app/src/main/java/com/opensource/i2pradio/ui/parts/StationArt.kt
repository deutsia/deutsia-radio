package com.opensource.i2pradio.ui.parts

import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.ui.theme.Geologica
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.Script
import com.opensource.i2pradio.ui.theme.StationColor
import com.opensource.i2pradio.ui.theme.scriptRuns
import com.opensource.i2pradio.ui.theme.withScripts
import com.opensource.i2pradio.util.SecureImageLoader

/**
 * What logos depend on besides their address, for example the inputs of the route. When it
 * changes, a logo that was blocked is asked for again.
 */
val LocalLogoRoute = staticCompositionLocalOf<Any?> { null }

/**
 * A station's picture: the drawn plate, and its logo on top once that has loaded.
 *
 * The only place that may load an image in Compose, see ImageLoadingRuleTest. It takes the
 * loader of the route that is right for this image. The Coil artifact in use has no default
 * loader that could connect directly by mistake.
 *
 * @param isHiddenStation Whether it is a Tor or I2P station. There is no default: forgetting
 *        it would fetch such a station's logo directly.
 */
@Composable
fun StationArt(uri: String?, isHiddenStation: Boolean, plate: PlateLook, size: Dp, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(size * 0.27f)
    Box(modifier.size(size).clip(shape).clearAndSetSemantics {}) {
        Plate(plate, size)
        if (!uri.isNullOrBlank()) {
            val context = LocalContext.current
            val pixels = with(LocalDensity.current) { size.roundToPx() }
            key(uri, isHiddenStation, LocalLogoRoute.current) {
                val request = remember(pixels) { logoRequest(context, uri, pixels) }
                if (request != null) {
                    val loader = remember { SecureImageLoader.getImageLoader(context, uri, isHiddenStation) }
                    var loaded by remember { mutableStateOf(false) }
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        imageLoader = loader,
                        modifier = Modifier.fillMaxSize(),
                        onSuccess = { loaded = true }
                    )
                    if (loaded) Box(Modifier.fillMaxSize().border(1.dp, RadioTheme.colors.ink.copy(alpha = 0.14f), shape))
                }
            }
        }
    }
}

@Composable
fun StationArt(station: RadioStation, size: Dp, modifier: Modifier = Modifier) = StationArt(
    station.coverArtUri, station.isHiddenService(), remember(station) { PlateLook.of(station) }, size, modifier
)

/** Null when the person switched logos off. Pictures from the phone itself are still shown. */
private fun logoRequest(context: Context, uri: String, pixels: Int): ImageRequest? {
    if (SecureImageLoader.isRemoteUrl(uri) && SecureImageLoader.isCoverArtDisabled(context)) return null
    // Never less than the least size of a logo, or a small plate would make every logo look too small.
    val side = maxOf(pixels, LogoOnTile.LEAST)
    return ImageRequest.Builder(context).data(uri)
        .size(side).scale(Scale.FILL).precision(Precision.INEXACT)
        .transformations(LogoOnTile(side) { LogoColors.put(uri, it) })
        .crossfade(150)
        .build()
}

/**
 * The colour that a logo gave its station when it was shown. It is only ever looked up here:
 * no logo is requested to find a colour.
 */
object LogoColors {
    private val known = LruCache<String, StationColor>(500)

    internal fun put(uri: String, color: StationColor) {
        known.put(uri, color)
    }

    /** Until the logo was seen, the colour is that of the plate. Ask once when the player opens. */
    fun of(station: RadioStation): StationColor =
        station.coverArtUri?.let { known.get(it) } ?: PlateLook.colorOf(station)
}

@Composable
internal fun Plate(look: PlateLook, size: Dp) {
    val colors = RadioTheme.colors
    val c = colors.plate(look.color)
    Canvas(Modifier.fillMaxSize()) {
        drawRect(c.ground)
        scale(this.size.width / 56, Offset.Zero) {
            when (look.pattern) {
                PlatePattern.WAVES -> for (q in 0 until 3) {
                    val y = 7f + q * 11
                    val wave = Path().apply {
                        moveTo(-4f, y)
                        for (i in 0 until 5) {
                            val x = -4f + i * 15
                            quadraticTo(x + 7.5f, if (i % 2 == 0) y - 7 else y + 7, x + 15, y)
                        }
                    }
                    drawPath(wave, c.pattern, style = Stroke(5f, cap = StrokeCap.Round))
                }
                PlatePattern.BARS -> for (i in 0 until 3) {
                    drawRoundRect(c.pattern, Offset(20f, 6f + i * 10), Size(52f, 6f), CornerRadius(3f))
                }
                PlatePattern.AERIAL -> {
                    drawLine(c.pattern, Offset(14f, 40f), Offset(44f, 14f), 8f, StrokeCap.Round)
                    drawCircle(c.pattern, 9f, Offset(45f, 13f))
                }
                PlatePattern.DISC -> drawCircle(c.pattern, 22f, Offset(42f, 17f))
                PlatePattern.SCALE -> for (i in 0 until 7) {
                    val x = 4f + i * 8
                    drawLine(c.pattern, Offset(x, 0f), Offset(x, if (i % 3 == 0) 20f else 11f), 4f, StrokeCap.Round)
                }
            }
        }
    }
    val letters = when (look.letters.length) { 1 -> 24; 2 -> 23; 3 -> 20; 4 -> 19; else -> 15 }
    // Sized with the plate and not with the text setting: it is a drawing.
    val sp = with(LocalDensity.current) { (size * (letters / 56f)).toSp() }
    // Drawings are not mirrored, so the letters stay at the bottom left in every language.
    val style = TextStyle(
        color = colors.onDial, fontFamily = Geologica, fontSize = sp, fontWeight = FontWeight.Bold,
        letterSpacing = sp * -0.043f, textDirection = TextDirection.Ltr
    )
    val runs = remember(look.letters) { scriptRuns(look.letters) }
    // Arabic and Burmese letters reach far below the line, where the corner would cut them.
    val line = if (runs.any { it.script == Script.ARABIC || it.script == Script.BURMESE }) 38 else 49
    Text(
        remember(look.letters, runs, sp) { AnnotatedString(look.letters).withScripts(style, runs) },
        maxLines = 1, softWrap = false, style = style,
        modifier = Modifier.layout { measurable, constraints ->
            val text = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(constraints.maxWidth, constraints.maxHeight) {
                text.place((size * (6f / 56)).roundToPx(), (size * (line / 56f)).roundToPx() - text[FirstBaseline])
            }
        }
    )
}
