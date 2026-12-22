package com.opensource.i2pradio.ui.trial

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R

/** Cream only. The real theme, with every scheme, replaces this. */
class TrialColors(dark: Boolean) {
    val page = Color(if (dark) 0xFF141311 else 0xFFF5F0E6)
    val panel = Color(if (dark) 0xFF26231F else 0xFFE9E1CF)
    val ink = Color(if (dark) 0xFFF1EADB else 0xFF1D1D1D)
    val ink2 = Color(if (dark) 0xFFB0A797 else 0xFF5A5347)
    val off = Color(if (dark) 0xFF2D2A25 else 0xFF1D1D1D)
    val on = Color(if (dark) 0xFFF1EADB else 0xFFF5F0E6)
    val offOn2 = Color(if (dark) 0xFFBCB3A2 else 0xFFBFB6A5)
    val dial = Color(if (dark) 0xFFECE4D4 else 0xFFF5F0E6)
    val knob = Color(0xFF1D1D1D)
    val mark = Color(0xFFF2B61F)
    val hidden = Color(if (dark) 0xFF86CFA4 else 0xFF1D6343)
    val bad = Color(0xFFA82C18)
    val badText = Color(if (dark) 0xFFFF9D8A else 0xFFA82C18)
    val badEdge = Color(0xFFE8543C)
    val record = Color(0xFFC42F1C)
}

/** deep is the radio, bright the plate, pale the pattern on it. */
class Cabinet(deep: Long, bright: Long, pale: Long) {
    val deep = Color(deep)
    val bright = Color(bright)
    val pale = Color(pale)
}

val cabinets = listOf(
    Cabinet(0xFF164A66, 0xFF62B1D6, 0xFF8ECBE8),
    Cabinet(0xFF2C3A99, 0xFF93A3F2, 0xFFB5C0F8),
    Cabinet(0xFF5A2C62, 0xFFC793D2, 0xFFDBB3E3),
    Cabinet(0xFF85274F, 0xFFEE8FB4, 0xFFF6B2CC),
    Cabinet(0xFF7A3914, 0xFFEF9D66, 0xFFF7BB91),
    Cabinet(0xFF6B4A08, 0xFFE8B93C, 0xFFF2CE6C),
    Cabinet(0xFF0D5659, 0xFF5CBFBC, 0xFF8AD5D2),
    Cabinet(0xFF3F4A57, 0xFFA3B3C2, 0xFFBFCCD8)
)

/** The variable file: weights work from Android 8 only. The foundation package brings static cuts. */
@OptIn(ExperimentalTextApi::class)
val geologica = FontFamily(
    listOf(400, 500, 600, 700).map {
        Font(
            R.font.trial_geologica, FontWeight(it),
            variationSettings = FontVariation.Settings(FontVariation.weight(it))
        )
    }
)

@Composable
fun TrialPlate(station: TrialStation, size: Dp) {
    val c = cabinets[station.cabinet]
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.27f)).clearAndSetSemantics {}) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(c.bright)
            scale(this.size.width / 56, Offset.Zero) {
                when (station.pattern) {
                    0 -> for (q in 0 until 3) {
                        val y = 7f + q * 11
                        val wave = Path().apply {
                            moveTo(-4f, y)
                            for (i in 0 until 5) {
                                val x = -4f + i * 15
                                quadraticTo(x + 7.5f, if (i % 2 == 0) y - 7 else y + 7, x + 15, y)
                            }
                        }
                        drawPath(wave, c.pale, style = Stroke(5f, cap = StrokeCap.Round))
                    }
                    1 -> for (i in 0 until 3) {
                        drawRoundRect(c.pale, Offset(20f, 6f + i * 10), Size(52f, 6f), CornerRadius(3f))
                    }
                    2 -> {
                        drawLine(c.pale, Offset(14f, 40f), Offset(44f, 14f), 8f, StrokeCap.Round)
                        drawCircle(c.pale, 9f, Offset(45f, 13f))
                    }
                    3 -> drawCircle(c.pale, 22f, Offset(42f, 17f))
                    else -> for (i in 0 until 7) {
                        val x = 4f + i * 8
                        drawLine(c.pale, Offset(x, 0f), Offset(x, if (i % 3 == 0) 20f else 11f), 4f, StrokeCap.Round)
                    }
                }
            }
        }
        val letters = when (station.initials.length) { 1 -> 24; 2 -> 23; 3 -> 20; 4 -> 19; else -> 15 }
        // Sized with the plate, not with the text setting: it is a drawing.
        val sp = with(androidx.compose.ui.platform.LocalDensity.current) { (size * (letters / 56f)).toSp() }
        Text(
            station.initials, color = Color(0xFF1D1D1D), fontSize = sp, fontWeight = FontWeight.Bold,
            fontFamily = geologica, letterSpacing = sp * -0.043f, maxLines = 1, softWrap = false,
            style = androidx.compose.ui.text.TextStyle(textDirection = TextDirection.Ltr),
            modifier = Modifier.layout { measurable, constraints ->
                val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val baseline = p[androidx.compose.ui.layout.FirstBaseline]
                layout(constraints.maxWidth, constraints.maxHeight) {
                    p.place((size * (6f / 56)).roundToPx(), (size * (49f / 56)).roundToPx() - baseline)
                }
            }
        )
    }
}

object TrialIcons {
    val down = stroked("M5 9l7 7 7-7")
    val right = icon("right", mirrored = true) { line("M9 5l7 7-7 7") }
    val heart = filled("M12 21S2.5 15.5 2.5 8.9A5.3 5.3 0 0 1 12 5.5a5.3 5.3 0 0 1 9.5 3.4C21.5 15.5 12 21 12 21z")
    val heartEmpty = stroked("M12 20.2S3.5 15 3.5 9A4.4 4.4 0 0 1 12 6.8 4.4 4.4 0 0 1 20.5 9C20.5 15 12 20.2 12 20.2z")
    val more = filled(dot(12f, 5f, 1.9f) + dot(12f, 12f, 1.9f) + dot(12f, 19f, 1.9f))
    val record = filled(dot(12f, 12f, 7.5f))
    val recordOff = stroked(dot(12f, 12f, 6.5f))
    val sleep = filled("M20 14.5A8.5 8.5 0 1 1 10 3.6a7 7 0 0 0 10 10.9z")
    val sound = icon("sound") {
        line("M6 4v16M12 4v16M18 4v16")
        fill(dot(6f, 15f, 3.2f) + dot(12f, 8f, 3.2f) + dot(18f, 13f, 3.2f))
    }
    val previous = filled("M5 5.5h2.6v13H5zM19.5 6.2v11.6a.8 .8 0 0 1-1.2 .7L9 12.7a.8 .8 0 0 1 0-1.4l9.3-5.8a.8 .8 0 0 1 1.2 .7z")
    val next = filled("M19 5.5h-2.6v13H19zM4.5 6.2v11.6a.8 .8 0 0 0 1.2 .7l9.3-5.8a.8 .8 0 0 0 0-1.4L5.7 5.5a.8 .8 0 0 0-1.2 .7z")

    private fun dot(x: Float, y: Float, r: Float) =
        "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    private fun filled(d: String) = icon("filled") { fill(d) }
    private fun stroked(d: String) = icon("stroked") { line(d) }

    private fun icon(name: String, mirrored: Boolean = false, block: ImageVector.Builder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).apply(block).build()

    private fun ImageVector.Builder.fill(d: String) = addPath(addPathNodes(d), fill = SolidColor(Color.Black))
    private fun ImageVector.Builder.line(d: String) = addPath(
        addPathNodes(d), stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
    )
}
