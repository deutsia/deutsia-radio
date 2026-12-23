package com.opensource.i2pradio.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

enum class SettingsPage(
    /** Where Back leads. Null is the list of the pages. */
    val above: SettingsPage? = null,
    /** It ends with a button of its own. */
    val hidesDock: Boolean = false
) {
    PRIVACY, PLAYBACK, ANDROID_AUTO(PLAYBACK), RECORDINGS, APPEARANCE, STATIONS, EXPORT(STATIONS, hidesDock = true), ABOUT, LICENCES(ABOUT)
}

/** Which page of the settings is open. It outlives the screen, which is made anew for another colour or language. */
class SettingsModel : ViewModel() {
    /** Null while all pages are listed. The pages about the connection are in another model. */
    var page by mutableStateOf<SettingsPage?>(null)
        private set
    private val listScroll = ScrollState(0)
    private val scrolls = mutableMapOf<SettingsPage, ScrollState>()

    /** Of what is shown now. The page about privacy is made of views and scrolls itself. */
    val scroll get() = scrollOf(page)
    fun scrollOf(page: SettingsPage?) = if (page == null) listScroll else scrolls.getOrPut(page) { ScrollState(0) }

    fun open(page: SettingsPage?) {
        if (page != null && page != this.page?.above) scrolls.remove(page)
        this.page = page
    }

    /** False if the list is already shown. */
    fun goBack(): Boolean {
        val from = page ?: return false
        page = from.above
        return true
    }
}
