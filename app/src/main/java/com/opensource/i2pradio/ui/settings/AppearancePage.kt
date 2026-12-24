package com.opensource.i2pradio.ui.settings

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.parts.ConnectedGroup
import com.opensource.i2pradio.ui.parts.ListChoice
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.parts.SwitchLine
import com.opensource.i2pradio.ui.theme.Mode
import com.opensource.i2pradio.ui.theme.RadioColors
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.Scheme
import com.opensource.i2pradio.ui.theme.radioString

internal enum class ThemeChoice(val night: Int) {
    SYSTEM(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM), LIGHT(AppCompatDelegate.MODE_NIGHT_NO), DARK(AppCompatDelegate.MODE_NIGHT_YES)
}

internal data class LookChoices(
    val mode: ThemeChoice, val scheme: Scheme, val wallpaper: Boolean, val black: Boolean, val stationColors: Boolean,
    /** A code of [LANGUAGES], or "system". */
    val language: String
)

internal fun choicesOf(context: Context) = LookChoices(
    ThemeChoice.entries.firstOrNull { it.night == PreferencesHelper.getThemeMode(context) } ?: ThemeChoice.SYSTEM,
    Scheme.of(PreferencesHelper.getColorScheme(context)),
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && PreferencesHelper.isMaterialYouEnabled(context),
    PreferencesHelper.isPureBlack(context), PreferencesHelper.hasStationColors(context), PreferencesHelper.getAppLanguage(context)
)

@get:StringRes
internal val Scheme.title
    get() = when (this) {
        Scheme.CREAM -> R.string.settings_color_classic
        Scheme.BLUE -> R.string.settings_color_blue
        Scheme.PEACH -> R.string.settings_color_peach
        Scheme.GREEN -> R.string.settings_color_green
        Scheme.PURPLE -> R.string.settings_color_purple
        Scheme.ORANGE -> R.string.settings_color_orange
    }

/** Each is named in itself. */
internal val LANGUAGES = mapOf(
    "ar" to R.string.language_arabic, "de" to R.string.language_german, "en" to R.string.language_english, "es" to R.string.language_spanish,
    "fa" to R.string.language_farsi, "fr" to R.string.language_french, "hi" to R.string.language_hindi, "id" to R.string.language_indonesian, "it" to R.string.language_italian,
    "ja" to R.string.language_japanese, "ko" to R.string.language_korean, "my" to R.string.language_burmese, "pt" to R.string.language_portuguese,
    "ru" to R.string.language_russian, "tr" to R.string.language_turkish, "uk" to R.string.language_ukrainian, "vi" to R.string.language_vietnamese,
    "zh" to R.string.language_chinese
)

@Composable
internal fun languageName(code: String): String = radioString(LANGUAGES[code] ?: R.string.set_language_system)

@Composable
internal fun AppearancePage(model: SettingsModel, shell: SettingsShell) {
    val context = LocalContext.current
    val look = stored(::choicesOf)
    var choosesLanguage by rememberSaveable { mutableStateOf(false) }
    /** The colours are read when the screen is made, so another choice makes it anew. */
    fun change(store: () -> Unit) {
        store()
        shell.recreate()
    }
    SettingsFrame(R.string.set_appearance, model, SettingsPage.APPEARANCE) {
        ConnectedGroup(
            listOf(radioString(R.string.set_system), radioString(R.string.settings_theme_light), radioString(R.string.settings_theme_dark)), look.mode.ordinal, {
                val night = ThemeChoice.entries[it].night
                PreferencesHelper.saveThemeMode(context, night)
                // Makes the screen anew by itself if this changes anything.
                AppCompatDelegate.setDefaultNightMode(night)
            }, Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp), fill = true
        )
        SwitchLine(
            radioString(R.string.set_black), look.black, { change { PreferencesHelper.setPureBlack(context, it) } }, detail = radioString(R.string.set_black_detail)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SwitchLine(
            radioString(R.string.set_use_wallpaper), look.wallpaper, { change { PreferencesHelper.setMaterialYouEnabled(context, it) } },
            detail = radioString(R.string.set_use_wallpaper_detail)
        )
        SectionTitle(radioString(R.string.set_color), Modifier.padding(start = 6.dp, top = 12.dp, bottom = 12.dp))
        val columns = if (LocalDensity.current.fontScale >= 1.4f) 2 else 3
        Column(Modifier.selectableGroup().alpha(if (look.wallpaper) 0.38f else 1f), Arrangement.spacedBy(12.dp)) {
            Scheme.entries.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                    row.forEach { scheme ->
                        Swatch(scheme, scheme == look.scheme && !look.wallpaper, !look.wallpaper, Modifier.weight(1f)) {
                            if (scheme != look.scheme) change { PreferencesHelper.setColorScheme(context, scheme.key) }
                        }
                    }
                }
            }
        }
        val cream = look.scheme == Scheme.CREAM && !look.wallpaper
        SwitchLine(
            radioString(R.string.set_station_color), look.stationColors && cream, { change { PreferencesHelper.setStationColors(context, it) } },
            Modifier.padding(top = 10.dp), radioString(if (cream) R.string.set_station_color_detail else R.string.set_station_color_cream), enabled = cream
        )
        ListLine(radioString(R.string.settings_language), detail = languageName(look.language), onClick = { choosesLanguage = true })
    }
    if (choosesLanguage) RadioSheet(radioString(R.string.settings_language), { choosesLanguage = false }) {
        Column(Modifier.selectableGroup()) {
            (listOf("system") + LANGUAGES.keys).forEach { code ->
                ListChoice(languageName(code), code == look.language || code == "system" && look.language !in LANGUAGES, {
                    choosesLanguage = false
                    if (code != look.language) change {
                        PreferencesHelper.setAppLanguage(context, code)
                        LocaleHelper.setLocale(context, code)
                    }
                })
            }
        }
    }
}

/** The radio in the colours of a [scheme]. */
@Composable
private fun Swatch(scheme: Scheme, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = RadioTheme.colors
    val its = RadioColors.of(scheme, if (c.light) Mode.LIGHT else c.mode)
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier.clip(shape).selectable(selected, enabled, Role.RadioButton, onClick = onClick).padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Canvas(
            Modifier.fillMaxWidth().height(96.dp).clip(shape).background(its.page).border(if (selected) 3.dp else 1.5.dp, if (selected) c.ink else c.line, shape)
        ) {
            // Drawn on 112 x 96, and in the middle of wider ones.
            translate((size.width - 112.dp.toPx()) / 2) {
                scale(density, Offset.Zero) {
                    drawLine(its.ink, Offset(54f, 40f), Offset(80f, 20f), 6f, StrokeCap.Round)
                    drawCircle(its.ink, 6.5f, Offset(82f, 19f))
                    drawRoundRect(its.body, Offset(16f, 38f), Size(80f, 46f), CornerRadius(14f))
                    for (y in listOf(48f, 58f, 68f)) drawRoundRect(its.dial, Offset(25f, y), Size(24f, 6f), CornerRadius(3f))
                    drawCircle(its.dial, 15f, Offset(74f, 61f))
                    drawCircle(its.knob, 7f, Offset(74f, 61f))
                }
            }
        }
        RadioText(
            radioString(scheme.title), Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp), RadioType.chip.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            align = TextAlign.Center
        )
    }
}
