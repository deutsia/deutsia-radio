package com.opensource.i2pradio.ui.trial

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import com.opensource.i2pradio.ui.parts.PlateLook
import com.opensource.i2pradio.ui.parts.PlatePattern
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.theme.StationColor

/** Cream only. The names that the trial had before RadioColors. */
class TrialColors(dark: Boolean) {
    val page = Color(if (dark) 0xFF141311 else 0xFFF5F0E6)
    val panel = Color(if (dark) 0xFF26231F else 0xFFE9E1CF)
    val ink = Color(if (dark) 0xFFF1EADB else 0xFF1D1D1D)
    val ink2 = Color(if (dark) 0xFFB0A797 else 0xFF5A5347)
    val off = Color(if (dark) 0xFF2D2A25 else 0xFF1D1D1D)
    val on = Color(if (dark) 0xFFF1EADB else 0xFFF5F0E6)
    val offOn2 = Color(if (dark) 0xFFBCB3A2 else 0xFFBFB6A5)
    val dial = Color(if (dark) 0xFFECE4D4 else 0xFFF5F0E6)
    val knob = Color(0xFF1D1D1D)
    val mark = Color(0xFFF2B61F)
    val hidden = Color(if (dark) 0xFF86CFA4 else 0xFF1D6343)
    val bad = Color(0xFFA82C18)
    val badText = Color(if (dark) 0xFFFF9D8A else 0xFFA82C18)
    val badEdge = Color(0xFFE8543C)
    val record = Color(0xFFC42F1C)
}

@Composable
fun TrialPlate(station: TrialStation, size: Dp) = StationArt(
    uri = null, isHiddenStation = false,
    plate = PlateLook(station.initials, StationColor.entries[station.cabinet], PlatePattern.entries[station.pattern]),
    size = size
)
