package com.opensource.i2pradio.ui.theme

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isUnspecified

/**
 * One script, one font, whatever the language of the app. Before Android 10 the system picks no
 * second bundled font by itself, and would show Arabic in its own one.
 *
 * [leading] is the least line height, in em: these scripts reach further up and down than Latin.
 */
internal enum class Script(val leading: Float) {
    LATIN(1f), ARABIC(1.25f), HINDI(1.32f), BURMESE(1.5f), CJK(1.18f), OTHER(1.25f)
}

internal data class ScriptRun(val start: Int, val end: Int, val script: Script)

/** Latin stands for everything that Geologica draws, and for signs and digits. */
private fun scriptOf(code: Int): Script = when (code) {
    in 0x0600..0x06FF, in 0x0750..0x077F, in 0x0870..0x08FF, in 0xFB50..0xFDFF, in 0xFE70..0xFEFE -> Script.ARABIC
    in 0x0900..0x097F, in 0xA8E0..0xA8FF -> Script.HINDI
    in 0x1000..0x109F, in 0xA9E0..0xA9FF, in 0xAA60..0xAA7F -> Script.BURMESE
    in 0x1100..0x11FF, in 0x2E80..0xA4CF, in 0xA960..0xA97F, in 0xAC00..0xD7FF, in 0xF900..0xFAFF,
    in 0xFF00..0xFFEF, in 0x20000..0x3FFFF -> Script.CJK
    in 0x0590..0x1BFF, in 0xA980..0xABFF, in 0xFB13..0xFB4F -> Script.OTHER
    else -> Script.LATIN
}

/** Spaces and joiners belong to the letters round them: a joiner in a run of its own joins nothing. */
private fun isGlue(char: Char) = char == ' ' || char == '\u00A0' || char == '\u200C' || char == '\u200D'

internal fun scriptRuns(text: String): List<ScriptRun> {
    val runs = mutableListOf<ScriptRun>()
    var glue = -1
    var at = 0
    while (at < text.length) {
        val code = text.codePointAt(at)
        val next = at + Character.charCount(code)
        val last = runs.lastOrNull()
        if (last != null && last.script != Script.LATIN && isGlue(text[at])) {
            if (glue < 0) glue = at
        } else {
            val script = scriptOf(code)
            if (last?.script == script) {
                runs[runs.lastIndex] = last.copy(end = next)
            } else {
                runs += ScriptRun(last?.end ?: 0, next, script)
            }
            glue = -1
        }
        at = next
    }
    // Glue at the very end stays with the last letters.
    if (glue >= 0) runs[runs.lastIndex] = runs.last().copy(end = text.length)
    return runs
}

/** [text] with the font and the spacing of each script. Letter spacing would pull joined letters apart. */
internal fun AnnotatedString.withScripts(style: TextStyle, runs: List<ScriptRun>): AnnotatedString {
    if (runs.all { it.script == Script.LATIN }) return this
    val tracked = !style.letterSpacing.isUnspecified && style.letterSpacing.value != 0f
    return AnnotatedString.Builder(this).apply {
        for (run in runs) when {
            run.script == Script.LATIN -> Unit
            run.script == Script.ARABIC -> addStyle(SpanStyle(fontFamily = Vazirmatn, letterSpacing = 0.em), run.start, run.end)
            tracked -> addStyle(SpanStyle(letterSpacing = 0.em), run.start, run.end)
        }
    }.toAnnotatedString()
}

/** The same style with lines far enough apart for every script in the text. */
internal fun TextStyle.leadingFor(runs: List<ScriptRun>): TextStyle {
    val least = runs.maxOfOrNull { it.script.leading } ?: return this
    val own = when {
        lineHeight.isEm -> lineHeight.value
        lineHeight.isSp && fontSize.isSp -> lineHeight.value / fontSize.value
        else -> return copy(lineHeight = least.em)
    }
    return if (own >= least) this else copy(lineHeight = least.em)
}
