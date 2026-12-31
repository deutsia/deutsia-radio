package com.opensource.i2pradio.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Android keeps the log, and somebody with the phone can read it. So it never says what is heard, searched or connected to. */
class LogRuleTest {

    private val sources = File("src/main").walkTopDown().filter { it.extension == "kt" || it.extension == "java" }.toList()

    /** Up to the bracket that belongs to the first one. */
    private fun call(text: String, start: Int): String {
        var depth = 0
        for (at in text.indexOf('(', start) until text.length) {
            if (text[at] == '(') depth++
            if (text[at] == ')' && --depth == 0) return text.substring(start, at + 1)
        }
        error("No end")
    }

    private fun calls(of: Regex) = sources.flatMap { file ->
        val text = file.readText()
        of.findAll(text).map { file.name to call(text, it.range.first) }
    }

    @Test
    fun noErrorIsLoggedWithItsMessage() {
        val calls = calls(Regex("""\bLog\.(e|w|i|d|v|wtf)\("""))
        assertTrue("Run from the app folder", calls.size > 100)
        val throwable = Regex(""",\s*(e|e2|ex|error|exception|releaseError|t|cause)\s*\)$""")
        val message = Regex("""\.(message|localizedMessage|cause(?!\?\.javaClass)|stackTraceToString)\b""")
        assertEquals(emptyList<Any>(), calls.filter { (_, call) -> throwable.containsMatchIn(call) || message.containsMatchIn(call) })
    }

    @Test
    fun nothingIsNamed() {
        val telling = Regex(
            """\$\{?(\w+\.)*(url|uri|streamUrl|coverArtUri|name|stationName|station|title|artist|song|line|query|genre|words|params|host|_host|proxyHost|username|password|route|path|errorMessage|dateStr)\b(?!\.(size|javaClass|reason))""",
            RegexOption.IGNORE_CASE
        )
        // The files of the library, and enums
        val allowed = setOf("KeyFile.kt", "OpenCopies.kt", "Leftovers.kt")
        val found = calls(Regex("""\bLog\.(e|w|i|d|v|wtf)\(""")).filter { (file, call) -> file !in allowed && telling.containsMatchIn(call) }
        assertEquals(emptyList<Any>(), found.filter { (_, call) -> KNOWN.none { it in call } })
    }

    /** Or Android gets a report about everything that is played. */
    @Test
    fun noPlayerReportsToAndroid() {
        var players = 0
        for (file in sources) Regex("""\bExoPlayer\.Builder\(""").findAll(file.readText()).forEach {
            players++
            val chain = file.readText().substring(it.range.first).substringBefore(".build()\n").substringBefore(".build().apply")
            assertTrue(file.name, ".setUsePlatformDiagnostics(false)" in chain)
        }
        assertTrue(players >= 3)
    }

    private companion object {
        /** Public servers of the directory, states and kinds. */
        val KNOWN = listOf("API discovered server: $" + "name", "$" + "{_state.name}", "$" + "{format.name}")
    }
}
