package com.opensource.i2pradio.ui.theme

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ScriptsTest {

    private fun runs(text: String) = scriptRuns(text).map { text.substring(it.start, it.end) to it.script }

    @Test
    fun latinAndCyrillicShareTheMainFont() {
        assertEquals(listOf("Привіт, Tor 91.9!" to Script.LATIN), runs("Привіт, Tor 91.9!"))
        assertEquals(emptyList<Any>(), runs(""))
    }

    @Test
    fun eachScriptIsItsOwnRunAndKeepsItsSpaces() {
        assertEquals(
            listOf("راديو الجزر" to Script.ARABIC, " Tor" to Script.LATIN),
            runs("راديو الجزر Tor")
        )
        assertEquals(listOf("夜の波" to Script.CJK, " FM" to Script.LATIN), runs("夜の波 FM"))
        assertEquals(listOf(Script.HINDI, Script.BURMESE), runs("हैमြန်").map { it.second })
    }

    @Test
    fun aJoinerDoesNotSplitAPersianWord() {
        assertEquals(listOf("می‌شود" to Script.ARABIC), runs("می‌شود"))
        assertEquals(listOf("شود " to Script.ARABIC), runs("شود "))
    }

    @Test
    fun charactersOutsideTheBasicPlaneStayWhole() {
        assertEquals(listOf("𠮷" to Script.CJK, "a" to Script.LATIN), runs("𠮷a"))
    }

    @Test
    fun onlyArabicChangesTheFontAndNoJoinedScriptIsSpacedOut() {
        val latin = AnnotatedString("Tor")
        assertSame(latin, latin.withScripts(RadioType.title, scriptRuns("Tor")))
        val arabic = AnnotatedString("مرحبا").let { it.withScripts(RadioType.title, scriptRuns(it.text)) }
        assertEquals(Vazirmatn, arabic.spanStyles.single().item.fontFamily)
        assertEquals(0f, arabic.spanStyles.single().item.letterSpacing.value)
        val hindi = AnnotatedString("है").let { it.withScripts(RadioType.title, scriptRuns(it.text)) }
        assertEquals(null, hindi.spanStyles.single().item.fontFamily)
        assertEquals(0f, hindi.spanStyles.single().item.letterSpacing.value)
    }

    @Test
    fun tallScriptsGetMoreLeading() {
        assertSame(RadioType.title, RadioType.title.leadingFor(scriptRuns("Tor")))
        assertEquals(Script.BURMESE.leading, RadioType.title.leadingFor(scriptRuns("Tor မြန်")).lineHeight.value)
    }
}
