package com.opensource.i2pradio.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LookToStoreTest {
    @Test
    fun aNewInstallStartsWithCream() =
        assertEquals(mapOf("material_you_enabled" to false, "color_scheme" to "classic"), PreferencesHelper.lookToStore(emptyMap<String, Any>()))

    @Test
    fun whoHadTheAppKeepsWhatTheySaw() {
        val old = mapOf("presets_initialized" to true)
        assertEquals(mapOf("material_you_enabled" to true, "color_scheme" to "purple"), PreferencesHelper.lookToStore(old))
        assertEquals(mapOf("material_you_enabled" to true), PreferencesHelper.lookToStore(old + ("color_scheme" to "blue")))
        assertEquals(mapOf("color_scheme" to "purple"), PreferencesHelper.lookToStore(old + ("material_you_enabled" to false)))
    }

    @Test
    fun whatIsStoredIsNeverChanged() =
        assertEquals(emptyMap<String, Any>(), PreferencesHelper.lookToStore(mapOf("material_you_enabled" to false, "color_scheme" to "green")))
}
