package com.opensource.i2pradio.ui.library

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class GenreNamesTest {
    /** The page of a station shows the name and writes the genre that has it, so Punk could become Funk. */
    @Test
    fun noLanguageCallsTwoGenresTheSame() {
        val names = File("src/main/res").walk().filter { it.name == "strings.xml" }.associate { file ->
            file.parentFile!!.name to Regex("""<string name="genre_\w+">(.*?)</string>""").findAll(file.readText()).map { it.groupValues[1].lowercase() }.toList()
        }
        assertEquals(17, names.count { it.value.size > 30 })
        names.forEach { (language, all) -> assertEquals(language, all.distinct(), all) }
    }
}
