package com.opensource.i2pradio.ui

import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate

internal fun isNight(uiMode: Int): Boolean =
    uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

/** Whether the app is dark with [mode], one of [AppCompatDelegate]'s, on a system in [systemUiMode]. */
internal fun isNight(systemUiMode: Int, mode: Int): Boolean = when (mode) {
    AppCompatDelegate.MODE_NIGHT_YES -> true
    AppCompatDelegate.MODE_NIGHT_NO -> false
    else -> isNight(systemUiMode)
}
