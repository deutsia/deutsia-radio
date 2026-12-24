package com.opensource.i2pradio

import android.content.ComponentName
import android.content.pm.PackageManager
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.auto.DeutsiaMediaLibraryService
import com.opensource.i2pradio.ui.PreferencesHelper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4

import org.junit.Test
import org.junit.runner.RunWith

import org.junit.Assert.*

/**
 * Instrumented test, which will execute on an Android device.
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContext() {
        // Context of the app under test.
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.opensource.i2pradio.test", appContext.packageName)
    }

    /** The debug build has another application ID than the package of its classes. */
    @Test
    fun androidAutoCanBeSwitchedOnUnderAnyApplicationId() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = ComponentName(context, DeutsiaMediaLibraryService::class.java)
        val before = PreferencesHelper.isAndroidAutoEnabled(context)
        try {
            for (on in listOf(true, false)) {
                AndroidAutoComponentManager.setAndroidAutoEnabled(context, on)
                assertEquals(
                    if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    context.packageManager.getComponentEnabledSetting(service)
                )
            }
        } finally {
            AndroidAutoComponentManager.setAndroidAutoEnabled(context, before)
        }
    }
}
