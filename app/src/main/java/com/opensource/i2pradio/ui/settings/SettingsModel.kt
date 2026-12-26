package com.opensource.i2pradio.ui.settings

import android.content.Context
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.opensource.i2pradio.utils.LibraryLock

enum class SettingsPage(
    /** Where Back leads. Null is the list of the pages. */
    val above: SettingsPage? = null,
    /** It ends with a button of its own. */
    val hidesDock: Boolean = false,
    /** A password is typed there. */
    val isSecret: Boolean = false
) {
    PRIVACY, SET_PASSWORD(PRIVACY, true, true), CHANGE_PASSWORD(PRIVACY, true, true), ENCRYPT(PRIVACY, true, true), DECRYPT(PRIVACY, true, true),
    RECOVERY(PRIVACY, true, true), FINGER(PRIVACY, true, true), TURN_ON_LOCK(PRIVACY, true, true),
    PLAYBACK, ANDROID_AUTO, RECORDINGS, APPEARANCE, STATIONS, EXPORT(STATIONS, hidesDock = true), ABOUT, LICENCES(ABOUT)
}

/** A part of the page about privacy. */
enum class PrivacyPart { CONTACTS, HISTORY }

/** Which page of the settings is open. It outlives the screen, which is made anew for another colour or language. */
class SettingsModel : ViewModel() {
    /** Null while all pages are listed. The pages about the connection are in another model. */
    var page by mutableStateOf<SettingsPage?>(null)
        private set
    private val listScroll = ScrollState(0)
    private val scrolls = mutableMapOf<SettingsPage, ScrollState>()

    /** Where the page about privacy should be scrolled to, until it is. */
    var wanted by mutableStateOf<PrivacyPart?>(null)

    /** Another place for Back than the usual one. */
    private var cameFrom: SettingsPage? = null

    /** Of what is shown now. */
    val scroll get() = scrollOf(page)
    fun scrollOf(page: SettingsPage?) = if (page == null) listScroll else scrolls.getOrPut(page) { ScrollState(0) }

    /** @param from where Back leads, if not to the page above */
    fun open(page: SettingsPage?, from: SettingsPage? = null) {
        // Not of the one that is shown: its screen would keep the old state, and a link could not scroll it.
        if (page != null && page != this.page && page != this.page?.above) scrolls.remove(page)
        cameFrom = from
        this.page = page
    }

    /** False if the list is already shown. */
    fun goBack(): Boolean {
        val from = page ?: return false
        page = cameFrom ?: from.above
        cameFrom = null
        return true
    }

    /** The app was ended by Android and comes back. What was typed is gone, and what a page is for may have happened meanwhile. */
    fun restore(name: String?, context: Context) {
        val old = SettingsPage.entries.firstOrNull { it.name == name } ?: return
        if (page == null) page = if (old.isOf(context)) old else old.above
    }
}

/** Whether there is anything to do on this page. */
internal fun SettingsPage.isOf(context: Context) = when (this) {
    SettingsPage.SET_PASSWORD -> !LibraryLock.hasPassword(context)
    SettingsPage.CHANGE_PASSWORD -> LibraryLock.hasPassword(context)
    SettingsPage.TURN_ON_LOCK -> LibraryLock.hasPassword(context) && !lockOf(context).asks
    SettingsPage.ENCRYPT -> !LibraryLock.isEncrypted(context)
    SettingsPage.DECRYPT, SettingsPage.RECOVERY -> LibraryLock.isEncrypted(context)
    SettingsPage.FINGER -> LibraryLock.isEncrypted(context) && !LibraryLock.hasFinger.value
    else -> true
}
