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

    /** What the encryption protects has changed. A language that has the old promises but not the new texts would be wrong, and none is English. */
    @Test
    fun `no translation promises what is no longer true`() {
        val promises = listOf("enc_text", "enc_warning", "enc_text_code", "enc_warning_code", "prv_outside", "encrypt_schedules_note", "schedule_encrypted_library_note", "library_open_copy_keep")
        val new = listOf("enc_limits", "rec_encrypted_note", "library_open_copy_recordings")
        for (folder in File("src/main/res").listFiles().orEmpty().filter { it.name.startsWith("values-") }) {
            val texts = folder.listFiles().orEmpty().filter { it.name.startsWith("strings") }.joinToString("") { it.readText() }
            fun has(key: String) = "name=\"$key\"" in texts
            if (!new.all(::has)) assertEquals(folder.name, emptyList<String>(), promises.filter(::has))
        }
    }

}
