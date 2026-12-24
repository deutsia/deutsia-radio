package com.opensource.i2pradio.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.radioString

private const val LAST = 2

/** Three short pages at the first start. [onDone] gets the section of the settings that was chosen, or null. */
@Composable
internal fun Intro(onDone: (String?) -> Unit) = Dialog(
    { onDone(null) }, DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val c = RadioTheme.colors
    BackHandler(page > 0) { page-- }
    // It is a window of its own, whose clock would stay white.
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = c.light
            isAppearanceLightNavigationBars = c.light
        }
    }
    Column(
        Modifier.fillMaxSize().background(c.page).safeDrawingPadding().testTag("intro"), horizontalAlignment = Alignment.CenterHorizontally
    ) {
        key(page) {
            Column(
                Modifier.weight(1f).widthIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp), Arrangement.spacedBy(12.dp)
            ) {
                when (page) {
                    0 -> {
                        Box(Modifier.padding(top = 40.dp, bottom = 20.dp).size(112.dp).background(c.ink, RadioShapes.card), Alignment.Center) { Glyph(RadioIcons.library, 68.dp, c.page) }
                        Title(R.string.intro_welcome)
                        RadioText(radioString(R.string.intro_welcome_text), color = c.ink2)
                    }
                    1 -> {
                        Title(R.string.intro_start)
                        ListLine(radioString(R.string.tab_browse), detail = radioString(R.string.intro_browse), icon = RadioIcons.browse)
                        ListLine(radioString(R.string.tab_radios), detail = radioString(R.string.intro_library), icon = RadioIcons.library)
                        ListLine(radioString(R.string.intro_player), detail = radioString(R.string.intro_player_detail), icon = RadioIcons.play)
                    }
                    else -> {
                        Title(R.string.intro_extras)
                        RadioText(radioString(R.string.intro_extras_text), color = c.ink2)
                        ListLine(
                            radioString(R.string.set_appearance), detail = radioString(R.string.intro_look), icon = RadioIcons.image,
                            onClick = { onDone(MainActivity.SETTINGS_SECTION_APPEARANCE) }
                        )
                        ListLine(
                            radioString(R.string.set_auto_title), detail = radioString(R.string.settings_android_auto_description), icon = RadioIcons.car,
                            onClick = { onDone(MainActivity.SETTINGS_SECTION_ANDROID_AUTO) }
                        )
                        ListLine(
                            radioString(R.string.find_tor_i2p), detail = radioString(R.string.intro_hidden), icon = RadioIcons.link,
                            onClick = { onDone(MainActivity.SETTINGS_SECTION_TOR) }
                        )
                    }
                }
            }
        }
        Column(Modifier.widthIn(max = 520.dp).padding(horizontal = 24.dp, vertical = 16.dp), Arrangement.spacedBy(10.dp)) {
            PrimaryButton(radioString(if (page == LAST) R.string.intro_done else R.string.player_next), { if (page == LAST) onDone(null) else page++ }, Modifier.fillMaxWidth())
            if (page < LAST) SecondaryButton(radioString(R.string.intro_skip), { onDone(null) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Title(id: Int) = RadioText(radioString(id), Modifier.padding(bottom = 4.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite }, RadioType.title)
