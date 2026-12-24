package com.opensource.i2pradio.ui.theme

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.ui.PreferencesHelper
import java.util.Locale

/** What the person chose under Appearance. Light and dark are not here, the activity knows them. */
@Immutable
data class Look(
    val scheme: Scheme = Scheme.CREAM,
    /** Material You. Before Android 12 it does nothing. */
    val wallpaper: Boolean = false,
    /** Pure black instead of dark. */
    val black: Boolean = false,
    /** "Radio takes the station's colour". Only Cream has it. */
    val stationColors: Boolean = true
) {
    fun colors(context: Context, dark: Boolean): RadioColors {
        val mode = if (!dark) Mode.LIGHT else if (black) Mode.BLACK else Mode.DARK
        return if (wallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) RadioColors.fromWallpaper(context, mode)
        else RadioColors.of(scheme, mode, stationColors)
    }

    companion object {
        /** The same that [applyLook] gives the screens that are made of views. */
        fun stored(context: Context) = Look(
            scheme = Scheme.of(PreferencesHelper.getColorScheme(context)),
            wallpaper = PreferencesHelper.isMaterialYouEnabled(context),
            black = PreferencesHelper.isPureBlack(context),
            stationColors = PreferencesHelper.hasStationColors(context)
        )
    }
}

object RadioShapes {
    val sheet = RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp)
    val card = RoundedCornerShape(28.dp)
    val choice = RoundedCornerShape(22.dp)
    val playingRow = RoundedCornerShape(20.dp)
    val strip = RoundedCornerShape(18.dp)
    val field = RoundedCornerShape(16.dp)
    val round = CircleShape
}

object RadioTheme {
    val colors: RadioColors
        @Composable @ReadOnlyComposable get() = LocalRadioColors.current
}

@Composable
fun RadioTheme(look: Look, dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    // The configuration is a key because a new wallpaper arrives as a new configuration.
    val colors = remember(look, dark, context, LocalConfiguration.current) { look.colors(context, dark) }
    MaterialTheme(
        colorScheme = remember(colors) { colors.material() },
        motionScheme = MotionScheme.expressive(),
        shapes = materialShapes,
        typography = materialType
    ) {
        CompositionLocalProvider(
            LocalRadioColors provides colors,
            LocalContentColor provides colors.ink,
            LocalTextStyle provides RadioType.body,
            content = content
        )
    }
}

// The menus that pop up take the smallest one.
private val materialShapes = Shapes(
    extraSmall = RadioShapes.strip,
    small = RadioShapes.field, medium = RadioShapes.strip, large = RadioShapes.choice, extraLarge = RadioShapes.card
)

/** Digits are 0-9 in every language: times, ports and codecs stand next to each other. */
@Composable
@ReadOnlyComposable
fun radioString(@StringRes id: Int, vararg args: Any): String =
    if (args.isEmpty()) stringResource(id) else String.format(Locale.ROOT, stringResource(id), *args)
