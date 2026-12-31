package com.opensource.i2pradio.ui.parts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.ui.theme.RadioTheme

/** The icons of the app on a 24 grid. Own drawings. The route signs are in ui.player. */
object RadioIcons {
    val search by stroked(dot(10.5f, 10.5f, 6.5f) + "M15.5 15.5 21 21")
    val plus by stroked("M12 4.5v15M4.5 12h15")
    val check by stroked("M4.5 12.5 10 18 20 6.5")
    val close by stroked("M6 6l12 12M18 6L6 18")
    val more by filled(dot(12f, 5f, 1.9f) + dot(12f, 12f, 1.9f) + dot(12f, 19f, 1.9f))
    val sort by stroked("M4 7h16M4 12h11M4 17h6", mirrored = true)
    val down by stroked("M5 9l7 7 7-7")
    val right by stroked("M9 5l7 7-7 7", mirrored = true)
    val back by stroked("M20 12H4M11 5l-7 7 7 7", mirrored = true)
    val heart by filled("M12 21S2.5 15.5 2.5 8.9A5.3 5.3 0 0 1 12 5.5a5.3 5.3 0 0 1 9.5 3.4C21.5 15.5 12 21 12 21z")
    val heartEmpty by stroked("M12 20.2S3.5 15 3.5 9A4.4 4.4 0 0 1 12 6.8 4.4 4.4 0 0 1 20.5 9C20.5 15 12 20.2 12 20.2z")
    val lock by stroked("${PADLOCK}M8 10.5V8a4 4 0 0 1 8 0v2.5")
    val lockOpen by stroked("${PADLOCK}M8 10.5V7a4 4 0 0 1 7.5-1.8")
    val eye by stroked("M2.5 12C5 7.5 8.3 5.5 12 5.5s7 2 9.5 6.5c-2.5 4.5-5.8 6.5-9.5 6.5S5 16.5 2.5 12z" + dot(12f, 12f, 2.8f))
    val fingerprint by stroked("M4 11.5a8 8 0 0 1 16 0V14M7.5 17.5c0.5-1.5 0.7-3.3 0.7-5.5a3.8 3.8 0 0 1 7.6 0c0 2.5-0.2 4.8-0.8 6.8M12 12c0 3.2-0.4 5.8-1.3 8M4.5 15.5c0-0.7 0.1-1.3 0.1-2")
    val warning by stroked("M12 4L21 19.5H3zM12 10v4.5M12 17v.01")
    val info by stroked(dot(12f, 12f, 8f) + "M12 11.5V16M12 8v.01")
    val record by filled(dot(12f, 12f, 7.5f))
    val recordOff by stroked(dot(12f, 12f, 6.5f))
    val sleep by filled("M20 14.5A8.5 8.5 0 1 1 10 3.6a7 7 0 0 0 10 10.9z")
    val sound by icon(
        line = "M6 4v16M12 4v16M18 4v16",
        fill = dot(6f, 15f, 3.2f) + dot(12f, 8f, 3.2f) + dot(18f, 13f, 3.2f)
    )
    val history by stroked("M4 12a8 8 0 1 0 2.600-5.900M4 4v4h4M12 8v4.500l3 2")
    val list by stroked("M4 7h2M10 7h10M4 12h2M10 12h10M4 17h2M10 17h10", mirrored = true)
    val alarm by stroked(dot(12f, 13f, 7f) + "M12 9v4l2.500 2M3 6.500l3-2.500M21 6.500l-3-2.500")
    val waiting by stroked(dot(12f, 12f, 8f) + "M12 7.5V12l3 2")
    val volume by stroked("${SPEAKER}M15.5 9a4.2 4.2 0 0 1 0 6M18 6.2a8 8 0 0 1 0 11.6")
    val mute by stroked("${SPEAKER}M15.5 9.5l5 5M20.5 9.5l-5 5")
    val link by stroked("M10 14a4 4 0 0 0 5.7 0l3-3A4 4 0 0 0 13 5.3l-1 1M14 10a4 4 0 0 0-5.7 0l-3 3A4 4 0 0 0 11 18.7l1-1")
    val image by stroked("M7 5h10a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3V8a3 3 0 0 1 3-3zM4.5 16l4.5-4 4 3.5 2.5-2 4 3.5" + dot(15f, 9.5f, 1f))
    val pencil by stroked("M4.5 19.5l1-4L16 5l3 3L8.5 18.5z")
    val trash by stroked("M5 7h14M9.500 7V4.500h5V7M7 7l.8 12.500h8.400L17 7M10.500 11v5M13.500 11v5")
    val arrowUp by stroked("M12 20V5M6 10.5L12 4.5l6 6")
    val arrowDown by stroked("M12 4v15M6 13.5l6 6 6-6")
    val grip by stroked("M5 9h14M5 15h14")
    val calendar by stroked("M7 5.500h10a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3v-8a3 3 0 0 1 3-3zM4 10.500h16M8.500 3.500v4M15.500 3.500v4")
    val copy by stroked("M10.500 8.500h7a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2h-7a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2zM15.500 5.500a1.500 1.500 0 0 0-1.500-1H6.500a2 2 0 0 0-2 2V14a1.500 1.500 0 0 0 1 1.500")
    val export by stroked("M12 14V4M8 8l4-4 4 4M4.5 16v3.5h15V16")
    val import by stroked("M12 4v10M8 10.5l4 4 4-4M4.5 16v3.5h15V16")
    val previous by filled("M5 5.5h2.6v13H5zM19.5 6.2v11.6a.8 .8 0 0 1-1.2 .7L9 12.7a.8 .8 0 0 1 0-1.4l9.3-5.8a.8 .8 0 0 1 1.2 .7z")
    val next by filled("M19 5.5h-2.6v13H19zM4.5 6.2v11.6a.8 .8 0 0 0 1.2 .7l9.3-5.8a.8 .8 0 0 0 0-1.4L5.7 5.5a.8 .8 0 0 0-1.2 .7z")

    val stop by filled("M9.6 6h4.8A3.6 3.6 0 0 1 18 9.6v4.8a3.6 3.6 0 0 1-3.6 3.6H9.6A3.6 3.6 0 0 1 6 14.4V9.6A3.6 3.6 0 0 1 9.6 6z")
    val play by filled("M7 4.1v15.8a1.2 1.2 0 0 0 1.8 1l12.3-7.9a1.2 1.2 0 0 0 0-2L8.8 3.1a1.2 1.2 0 0 0-1.8 1z")

    /** The radio of the app icon, with holes for the dial and the bars. */
    val library by icon(
        fill = "M6 9.5h12a3.5 3.5 0 0 1 3.5 3.5v4a3.5 3.5 0 0 1-3.5 3.5H6A3.5 3.5 0 0 1 2.5 17v-4A3.5 3.5 0 0 1 6 9.5z" +
            "M16 12.2a2.9 2.9 0 1 0 0 5.8 2.9 2.9 0 0 0 0-5.8zM5.8 12.4a.8 .8 0 0 0 0 1.6h3.9a.8 .8 0 0 0 0-1.6z" +
            "M5.8 16a.8 .8 0 0 0 0 1.6h3.9a.8 .8 0 0 0 0-1.6z",
        line = "M12 9.5L18.5 4.8M19 4.5v.01"
    )
    val car by stroked("M5 11l1.600-4.300A2 2 0 0 1 8.500 5.400h7a2 2 0 0 1 1.900 1.300L19 11M6 11h12a2.500 2.500 0 0 1 2.500 2.500V17.500h-17v-4A2.500 2.500 0 0 1 6 11zM5.500 17.500V19.500M18.500 17.500V19.500M7.500 14.300v.01M16.500 14.300v.01")
    val browse by stroked("M3 9v6M7.5 10.5v3M16.5 10.5v3M21 9v6M12 4v16")
    val settings by stroked("M4 7h8M18 7h2M4 17h2M12 17h8" + dot(15f, 7f, 2.6f) + dot(9f, 17f, 2.6f))

    private const val PADLOCK = "M8 10.5h8a3 3 0 0 1 3 3V17a3 3 0 0 1-3 3H8a3 3 0 0 1-3-3v-3.5a3 3 0 0 1 3-3z"

    private const val SPEAKER = "M3.5 9.5h3.2L11.5 5.5v13L6.7 14.5H3.5z"

    private fun dot(x: Float, y: Float, r: Float) =
        "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    private fun filled(d: String) = icon(fill = d)
    private fun stroked(d: String, mirrored: Boolean = false) = icon(line = d, mirrored = mirrored)

    // Built when first drawn, so that opening one screen does not build them all.
    private fun icon(line: String? = null, fill: String? = null, mirrored: Boolean = false) = lazy(LazyThreadSafetyMode.NONE) {
        val black = SolidColor(Color.Black)
        ImageVector.Builder("icon", 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).apply {
            if (line != null) addPath(
                addPathNodes(line), stroke = black, strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            )
            if (fill != null) addPath(addPathNodes(fill), PathFillType.EvenOdd, fill = black)
        }.build()
    }
}

/** An icon beside words that say the same, so TalkBack passes over it. */
@Composable
internal fun Glyph(icon: ImageVector, size: Dp, tint: Color = LocalContentColor.current, modifier: Modifier = Modifier) =
    Icon(icon, null, modifier.size(size), tint)

/** The dial of the radio in small: the sign of the tuner and of a surprise. */
@Composable
internal fun Knob(size: Dp) {
    val ring = LocalContentColor.current
    val mark = RadioTheme.colors.mark
    Canvas(Modifier.size(size)) {
        val unit = this.size.width / 24
        drawCircle(ring, 9 * unit, style = Stroke(2 * unit))
        drawLine(mark, Offset(12 * unit, 12 * unit), Offset(7.8f * unit, 7.8f * unit), 3 * unit, StrokeCap.Round)
    }
}
