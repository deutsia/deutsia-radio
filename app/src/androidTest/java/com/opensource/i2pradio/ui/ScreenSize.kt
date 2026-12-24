package com.opensource.i2pradio.ui

import android.app.Instrumentation
import android.os.ParcelFileDescriptor

/** Gives the whole device another size, as a tablet or a turned phone would have. [reset] has to follow. */
class ScreenSize(private val test: Instrumentation) {
    fun set(width: Int, height: Int) {
        // Android 11 cuts off what is more than twice the real width, so a tablet needs smaller pixels.
        val density = if (width > 1000) 240 else 320
        shell("wm density $density")
        shell("wm size ${width * density / 160}x${height * density / 160}")
    }

    fun reset() {
        shell("wm size reset")
        shell("wm density reset")
    }

    /** Waits until it is done, and never prints. */
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
}
