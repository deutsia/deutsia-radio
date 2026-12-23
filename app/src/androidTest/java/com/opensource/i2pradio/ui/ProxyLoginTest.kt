package com.opensource.i2pradio.ui

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** The password of the proxy is kept in memory, so a change must not leave the old one there. */
class ProxyLoginTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val before = PreferencesHelper.getCustomProxyPassword(context)

    @After
    fun tearDown() {
        PreferencesHelper.setCustomProxyPassword(context, before)
    }

    @Test
    fun aNewPasswordCountsAtOnce() {
        for (password in listOf("one", "two", "")) {
            PreferencesHelper.setCustomProxyPassword(context, password)
            repeat(2) { assertEquals(password, PreferencesHelper.getCustomProxyPassword(context)) }
        }
    }
}
