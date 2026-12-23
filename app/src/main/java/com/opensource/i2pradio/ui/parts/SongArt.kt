package com.opensource.i2pradio.ui.parts

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.ui.theme.RadioTheme

/**
 * The picture of the song over [station], which is what the station looks like without one. That
 * stays underneath, so it is there at once when a song has no picture or the next one still loads.
 * A picture is shown whole. It is already in memory: nothing is requested here.
 */
@Composable
fun SongArt(picture: Bitmap?, size: Dp, station: @Composable () -> Unit) {
    val shape = RoundedCornerShape(size * 0.27f)
    Box(Modifier.size(size)) {
        station()
        Crossfade(picture, animationSpec = tween(250), label = "song picture") { shown ->
            if (shown != null) Image(
                remember(shown) { shown.asImageBitmap() }, null,
                Modifier.size(size).clip(shape)
                    // Beside one that is not square, and behind one with holes.
                    .background(RadioTheme.colors.dial)
                    .border(1.dp, RadioTheme.colors.ink.copy(alpha = 0.14f), shape)
                    .testTag(SONG_PICTURE),
                contentScale = ContentScale.Fit
            ) else Box(Modifier.fillMaxSize())
        }
    }
}

const val SONG_PICTURE = "song picture"
