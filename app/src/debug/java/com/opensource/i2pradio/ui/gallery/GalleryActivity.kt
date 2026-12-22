package com.opensource.i2pradio.ui.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.Scheme

/**
 * The shared parts with invented stations, to hold them against the mockups. Except for "live"
 * it neither reads nor changes anything of the app, and it never uses the network.
 *
 * adb shell am start -n com.opensource.i2pradio.test/com.opensource.i2pradio.ui.gallery.GalleryActivity
 *   --es section library|strips|parts|choices|filter|recording|live
 *   --es scheme classic|blue|peach|green|purple|orange --es mode light|dark|black --ez wallpaper true
 */
class GalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode")
        val look = Look(
            Scheme.of(intent.getStringExtra("scheme") ?: Scheme.CREAM.key),
            wallpaper = intent.getBooleanExtra("wallpaper", false), black = mode == "black"
        )
        val dark = mode == "dark" || mode == "black"
        val none = android.graphics.Color.TRANSPARENT
        val bars = if (dark) SystemBarStyle.dark(none) else SystemBarStyle.light(none, none)
        enableEdgeToEdge(bars, bars)
        setContent {
            var section by rememberSaveable { mutableStateOf(intent.getStringExtra("section") ?: "library") }
            RadioTheme(look, dark) {
                Box(Modifier.fillMaxSize().background(RadioTheme.colors.page)) { Gallery(section) { section = it } }
            }
        }
    }
}
