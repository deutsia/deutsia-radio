package com.opensource.i2pradio.ui

import android.app.Instrumentation
import android.os.ParcelFileDescriptor

/** Gives the whole device another size, as a tablet or a turned phone would have. [reset] has to follow. */
class ScreenSize(private val test: Instrumentation) {
    fun set(width: Int, height: Int) {
        shell("wm density 320")
        shell("wm size ${width * 2}x${height * 2}")
    }

    fun reset() {
        shell("wm size reset")
        shell("wm density reset")
    }

    /** Waits until it is done, and never prints. */
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
}
