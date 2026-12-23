package com.opensource.i2pradio.ui.shell

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How a window of this size is divided: the three places in a bar below or in a rail at the side,
 * and the radio as a mini player or in a pane of its own. [width] and [height] leave out the bars
 * of the system. Its limits also stand in the names of the folders with shell_division.xml.
 */
data class ShellFrame(val width: Dp, val height: Dp, private val fontScale: Float) {
    /** A phone on its side, or half of one. The strip and the mini player share a line there. */
    val low = height < 480.dp && width >= 560.dp

    /** The places stand at the side. */
    val rail = low || width >= 600.dp

    /** The radio stays beside the places. It needs the height of a small phone. */
    val pane: Dp? = when {
        width < 840.dp || height < 600.dp -> null
        // Else less than the width of a phone would be left for the list.
        width < 960.dp -> 360.dp
        else -> 412.dp
    }

    /** What the places have. */
    val place: Dp = width - (if (rail) RAIL else 0.dp) - (pane ?: 0.dp)

    /** Genre and country stand in columns of their own. Large words need the line for themselves. */
    val columns = fits(600.dp)

    /** A form has room for two halves beside each other. */
    val halves = fits(680.dp)

    /** Whether a place is as wide as [least] would be with words of the usual size. */
    private fun fits(least: Dp) = place >= least * fontScale.coerceAtLeast(1f)

    companion object {
        val RAIL = 96.dp

        /** Beside a pane there is always more, see ShellFrameTest. Less is a window that is just changing its size. */
        val LEAST_PLACE = 320.dp

        fun of(configuration: Configuration) =
            ShellFrame(configuration.screenWidthDp.dp, configuration.screenHeightDp.dp, configuration.fontScale)

        val current
            @Composable @ReadOnlyComposable get() = of(LocalConfiguration.current)
    }
}
