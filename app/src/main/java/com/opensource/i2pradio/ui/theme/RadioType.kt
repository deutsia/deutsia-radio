package com.opensource.i2pradio.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R

// Static cuts: Compose reads the weight of a variable font only from Android 8.
val Geologica = FontFamily(
    Font(R.font.geologica_regular, FontWeight.Normal),
    Font(R.font.geologica_medium, FontWeight.Medium),
    Font(R.font.geologica_semibold, FontWeight.SemiBold),
    Font(R.font.geologica_bold, FontWeight.Bold)
)

/** Arabic and Persian. Never used directly: [RadioText] puts it where the letters are. */
val Vazirmatn = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal),
    Font(R.font.vazirmatn_medium, FontWeight.Medium),
    Font(R.font.vazirmatn_semibold, FontWeight.SemiBold),
    Font(R.font.vazirmatn_bold, FontWeight.Bold)
)

object RadioType {
    private fun style(size: Double, line: Double, weight: FontWeight, tracking: Double = 0.0, title: Boolean = false) = TextStyle(
        fontFamily = Geologica,
        fontSize = size.sp,
        lineHeight = line.sp,
        fontWeight = weight,
        letterSpacing = tracking.em,
        lineBreak = if (title) LineBreak.Heading else LineBreak.Paragraph,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
    )

    /** The song or the station on the radio. The screen lowers the size until it fits, down to 26. */
    val display = style(56.0, 57.0, FontWeight.SemiBold, -0.042, title = true)
    /** The place under the needle. */
    val tuning = style(34.0, 42.0, FontWeight.SemiBold, -0.035, title = true)
    val title = style(36.0, 38.0, FontWeight.SemiBold, -0.035, title = true)
    /** Sheets and subpages. */
    val heading = style(23.0, 27.0, FontWeight.SemiBold, -0.025, title = true)
    /** Between the groups of a sheet or page. */
    val section = style(16.5, 21.0, FontWeight.SemiBold, -0.01, title = true)
    /** The route on the player. */
    val route = style(26.0, 29.0, FontWeight.SemiBold, -0.03, title = true)
    val rowName = style(16.5, 20.0, FontWeight.Medium, -0.012)
    val body = style(16.0, 22.0, FontWeight.Normal)
    val label = style(15.5, 18.0, FontWeight.SemiBold, -0.01)
    val chip = style(14.5, 18.0, FontWeight.Medium)
    val meta = style(13.5, 18.0, FontWeight.Normal)
    /** Navigation and field labels. Nothing is smaller. */
    val small = style(12.5, 16.0, FontWeight.Medium)
}

val TextStyle.strong get() = copy(fontWeight = FontWeight.SemiBold)

/** Digits of one width, for every time and count that changes. */
val TextStyle.numbers get() = copy(fontFeatureSettings = "tnum")

/** All text of the app goes through here, so that each script gets its own font. */
@Composable
fun RadioText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = LocalContentColor.current,
    align: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE
) {
    val runs = remember(text) { scriptRuns(text.text) }
    val fitted = remember(style, runs) { style.leadingFor(runs) }
    val shown = remember(text, style, runs) { text.withScripts(style, runs) }
    Text(shown, modifier, color, style = fitted, textAlign = align, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
fun RadioText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = LocalContentColor.current,
    align: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE
) = RadioText(remember(text) { AnnotatedString(text) }, modifier, style, color, align, maxLines)

/**
 * A name, an address or a song: text that is not in the language of the app. In a right to left
 * layout it stays on the right, but "Radio X!" must not become "!Radio X".
 */
@Composable
fun foreign(text: String): String {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return remember(text, rtl) { if (rtl || text.any(::isRtl)) "\u2068$text\u2069" else text }
}

private fun isRtl(char: Char) = when (Character.getDirectionality(char)) {
    Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
    else -> false
}

internal val materialType = Typography().run {
    copy(
        titleLarge = RadioType.heading, titleMedium = RadioType.section, titleSmall = RadioType.label,
        bodyLarge = RadioType.body, bodyMedium = RadioType.meta, bodySmall = RadioType.meta,
        labelLarge = RadioType.label, labelMedium = RadioType.small, labelSmall = RadioType.small,
        headlineSmall = RadioType.heading, headlineMedium = RadioType.route, headlineLarge = RadioType.title
    )
}
