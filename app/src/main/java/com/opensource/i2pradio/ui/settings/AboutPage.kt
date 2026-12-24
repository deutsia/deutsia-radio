package com.opensource.i2pradio.ui.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val SOURCE = "https://github.com/deutsia/i2pradio"

internal fun versionOf(context: Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

@Composable
internal fun AboutPage(model: SettingsModel) {
    val context = LocalContext.current
    val c = RadioTheme.colors
    SettingsFrame(R.string.set_about, model, SettingsPage.ABOUT) {
        RadioText(
            "${radioString(R.string.app_name)} ${foreign(remember { versionOf(context) })}", Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp).semantics { heading() },
            RadioType.title.copy(fontSize = RadioType.route.fontSize)
        )
        RadioText(radioString(R.string.set_about_text), Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 10.dp), color = c.ink2)
        ListLine(radioString(R.string.intro_again), icon = RadioIcons.info, onClick = { PreferencesHelper.setShowsIntro(context, true) })
        ListLine(radioString(R.string.set_source), detail = radioString(R.string.set_source_detail), icon = RadioIcons.link, onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, SOURCE, Toast.LENGTH_LONG).show()
            }
        })
        ListLine(radioString(R.string.set_licences), detail = radioString(R.string.set_licences_detail), icon = RadioIcons.list, onClick = { model.open(SettingsPage.LICENCES) })
        Column(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RadioShapes.card).background(c.panel).padding(18.dp)) {
            val address = radioString(R.string.settings_monero_address)
            SectionTitle(radioString(R.string.set_donate))
            RadioText(radioString(R.string.settings_donate_description), Modifier.padding(top = 4.dp), RadioType.meta, c.ink2)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                RadioText(address, Modifier.padding(top = 10.dp, bottom = 14.dp), RadioType.meta)
            }
            PrimaryButton(radioString(R.string.settings_copy_address), {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Monero", address))
                if (!PreferencesHelper.isToastMessagesDisabled(context)) Toast.makeText(context, R.string.toast_address_copied, Toast.LENGTH_SHORT).show()
            }, Modifier.fillMaxWidth(), RadioIcons.copy)
        }
    }
}

/** What others made, under each of the licences whose text is in the app. Names are not translated. */
private enum class Licence(val title: String, val file: String, val what: String) {
    APACHE(
        "Apache License 2.0", "apache-2.0.txt",
        "deutsia radio, AndroidX, Jetpack Compose, Media3, Material Components, Kotlin, kotlinx.coroutines, OkHttp, Okio, Coil, Accompanist, Argon2, Guava, Gson, Tink, JSpecify"
    ),
    SQLCIPHER("SQLCipher", "sqlcipher.txt", "Copyright (c) 2010 Zetetic LLC"),
    ARGON2KT("argon2kt", "argon2kt.txt", "MIT License"),
    OPENSSL("OpenSSL", "openssl.txt", "This product includes software developed by the OpenSSL Project for use in the OpenSSL Toolkit (http://www.openssl.org/)"),
    GEOLOGICA("Geologica", "geologica-OFL.txt", "SIL Open Font License 1.1"),
    VAZIRMATN("Vazirmatn", "vazirmatn-OFL.txt", "SIL Open Font License 1.1")
}

@Composable
internal fun LicencesPage(model: SettingsModel) {
    val assets = LocalContext.current.applicationContext.assets
    var open by rememberSaveable { mutableStateOf<Licence?>(null) }
    SettingsFrame(R.string.set_licences, model, SettingsPage.LICENCES) {
        Licence.entries.forEach { ListLine(foreign(it.title), detail = foreign(it.what), onClick = { open = it }) }
    }
    open?.let { licence ->
        RadioSheet(foreign(licence.title), { open = null }) {
            val text by produceState("", licence) {
                value = withContext(Dispatchers.IO) { assets.open("licenses/${licence.file}").bufferedReader().use { it.readText() } }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { RadioText(text, style = RadioType.meta) }
        }
    }
}
