package com.opensource.i2pradio.ui.settings

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.ui.library.counted
import com.opensource.i2pradio.ui.player.Aerial
import com.opensource.i2pradio.ui.player.AerialColors
import com.opensource.i2pradio.ui.player.AerialState
import com.opensource.i2pradio.ui.player.rememberAerialMotion
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.radioString

/** Over the whole app while the library is converted. Nothing can be done meanwhile, and the app begins anew afterwards. */
@Composable
internal fun Working(work: Work, stations: Int?) = Dialog(
    {}, DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
) { WorkingScreen(work, stations) }

@Composable
internal fun WorkingScreen(work: Work, stations: Int?) = BoxWithConstraints(
    Modifier.fillMaxSize().background(RadioTheme.colors.page).safeDrawingPadding().testTag("working"), Alignment.TopCenter
) {
    val c = RadioTheme.colors
    val width = minOf(maxWidth, 560.dp)
    // High on a screen that is, and still a bit of the aerial on a phone on its side
    val header = ((maxHeight - 360.dp) / 2).coerceIn(56.dp, 220.dp)
    val aerial = minOf(header, 104.dp)
    Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth().height(header), Alignment.BottomStart) {
            Aerial(
                rememberAerialMotion(ProxyType.NONE, AerialState.UP), AerialState.UP, width, aerial, AerialColors(c.ink, c.safeText, c.badText, c.page), Modifier.height(aerial)
            )
        }
        Column(
            Modifier.padding(horizontal = 12.dp).fillMaxWidth().background(c.off, RoundedCornerShape(44.dp)).padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 22.dp)
        ) {
            RadioText(
                radioString(
                    when (work) {
                        Work.DECRYPTING -> R.string.dec_working
                        Work.CHANGING -> R.string.chg_working
                        else -> R.string.enc_working
                    }
                ), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, RadioType.title, c.offOn
            )
            val stay = radioString(R.string.enc_stay)
            RadioText(
                if (stations == null) stay else radioString(R.string.enc_sentences, counted(R.plurals.lib_stations, stations), stay), Modifier.padding(top = 4.dp),
                RadioType.body, c.offOn2
            )
            Bar(Modifier.padding(top = 22.dp))
            FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.SpaceBetween) {
                RadioText(radioString(R.string.enc_copying), Modifier.padding(end = 12.dp), RadioType.meta, c.offOn)
                RadioText(radioString(R.string.enc_then), style = RadioType.meta, color = c.offOn2)
            }
        }
        RadioText(radioString(R.string.enc_keeps), Modifier.padding(horizontal = 32.dp, vertical = 28.dp), RadioType.body, c.ink2)
    }
}

/** One step without any news from SQLite, so it only says that something goes on. */
@Composable
private fun Bar(modifier: Modifier) {
    val c = RadioTheme.colors
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val at by rememberInfiniteTransition(label = "work").animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "work")
    Canvas(modifier.fillMaxWidth().height(16.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
        val round = CornerRadius(size.height / 2)
        val part = Size(size.width * 0.34f, size.height)
        drawRoundRect(c.offOn.copy(alpha = 0.16f), cornerRadius = round)
        drawRoundRect(c.offOn, Offset((size.width - part.width) * if (rtl) 1 - at else at, 0f), part, round)
    }
}
