package com.opensource.i2pradio.utils

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What could not be stored is not taken for stored when it is tried again. Android 7 does that by itself. */
class CommitAnewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "commit_anew_test"
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun disk() = File(context.dataDir, "shared_prefs/$name.xml").readText()

    @After
    fun tearDown() {
        context.deleteSharedPreferences(name)
    }

    @Test
    fun theSameValuesAreWrittenAgain() {
        assertTrue(prefs.commitAnew { putString("proxy", "first") })
        withoutRoomForSettings(context) { repeat(2) { assertFalse(prefs.commitAnew { putString("proxy", "second") }) } }
        assertTrue("first" in disk())
        assertTrue(prefs.commitAnew { putString("proxy", "second") })
        assertTrue("second" in disk())
        withoutRoomForSettings(context) { repeat(2) { assertFalse(prefs.commitAnew { remove("proxy") }) } }
        assertTrue("second" in disk())
        assertTrue(prefs.commitAnew { remove("proxy") })
        assertFalse("second" in disk())
    }
}
