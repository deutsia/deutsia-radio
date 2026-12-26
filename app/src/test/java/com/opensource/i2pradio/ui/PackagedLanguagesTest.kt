package com.opensource.i2pradio.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class PackagedLanguagesTest {

    /** A translation that is missing in localeFilters would be left out of the app without a word. */
    @Test
    fun `every translation is packaged`() {
        val translated = File("src/main/res").listFiles().orEmpty()
            .filter { File(it, "strings.xml").exists() && it.name != "values" }
            .map { it.name.removePrefix("values-") }
        val filters = File("build.gradle.kts").readText().substringAfter("localeFilters += listOf(").substringBefore(")")
        val packaged = Regex("\"([^\"]+)\"").findAll(filters).map { it.groupValues[1] }
            // The regional ones are for the texts of the libraries
            .filter { '-' !in it && '+' !in it }.toList()

        assertEquals((translated + "en").sorted(), packaged.sorted())
    }
}
