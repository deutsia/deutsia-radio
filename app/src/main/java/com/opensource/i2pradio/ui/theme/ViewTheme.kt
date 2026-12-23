package com.opensource.i2pradio.ui.theme

import android.app.Activity
import android.content.res.Configuration
import android.os.Build
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import com.google.android.material.color.DynamicColors
import com.opensource.i2pradio.R

/** The [Look] for what is still made of views, such as the login and its dialogs. Call it before the content is set, when the activity knows whether it is dark. */
fun Activity.applyLook() {
    val look = Look.stored(this)
    if (look.wallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) DynamicColors.applyToActivityIfAvailable(this)
    else setTheme(
        when (look.scheme) {
            Scheme.CREAM -> R.style.Theme_I2PRadio
            Scheme.BLUE -> R.style.Theme_I2PRadio_Blue
            Scheme.PEACH -> R.style.Theme_I2PRadio_Peach
            Scheme.GREEN -> R.style.Theme_I2PRadio_Green
            Scheme.PURPLE -> R.style.Theme_I2PRadio_Purple
            Scheme.ORANGE -> R.style.Theme_I2PRadio_Orange
        }
    )
    val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    if (look.black && dark) theme.applyStyle(R.style.ThemeOverlay_I2PRadio_Black, true)
}

/** The bars of the system have the colour of the page, and signs that can be read on it. */
fun Activity.colorSystemBars(page: Int) {
    val light = ColorUtils.calculateLuminance(page) > 0.5
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    window.statusBarColor = page
    controller.isAppearanceLightStatusBars = light
    // Before Android 8 the buttons are always white and need their dark ground.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        window.navigationBarColor = page
        controller.isAppearanceLightNavigationBars = light
    }
}
