package com.opensource.i2pradio.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LookToStoreTest {
    private val moved = "tell_what_moved" to true
    private val seen = "shows_intro" to false

    @Test
    fun aNewInstallStartsWithCream() =
        assertEquals(mapOf("material_you_enabled" to false, "color_scheme" to "classic", "tell_what_moved" to false, "shows_intro" to true), PreferencesHelper.lookToStore(emptyMap<String, Any>()))

    @Test
    fun whoHadTheAppKeepsWhatTheySaw() {
        val old = mapOf("presets_initialized" to true)
        assertEquals(mapOf("material_you_enabled" to true, "color_scheme" to "purple", moved, seen), PreferencesHelper.lookToStore(old))
        assertEquals(mapOf("material_you_enabled" to true, moved, seen), PreferencesHelper.lookToStore(old + ("color_scheme" to "blue")))
        assertEquals(mapOf("color_scheme" to "purple", moved, seen), PreferencesHelper.lookToStore(old + ("material_you_enabled" to false)))
    }

    @Test
    fun whatIsStoredIsNeverChanged() =
        assertEquals(emptyMap<String, Any>(), PreferencesHelper.lookToStore(mapOf("material_you_enabled" to false, "color_scheme" to "green", "tell_what_moved" to false, seen)))

    @Test
    fun greyscaleStaysWithoutColoursButCreamHasThem() {
        val grey = mapOf("material_you_enabled" to false, "color_scheme" to "classic")
        assertEquals(mapOf(moved, seen, "station_colors" to false), PreferencesHelper.lookToStore(grey))
        assertEquals(emptyMap<String, Any>(), PreferencesHelper.lookToStore(grey + ("tell_what_moved" to false) + seen))
    }
}
