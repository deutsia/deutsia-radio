package com.opensource.i2pradio.util

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule

/**
 * The logos of the ordinary stations that a new installation begins with. They would be loaded
 * directly before the user has seen where to choose a rule, so these stations keep their drawn
 * plate until a rule was chosen, or for one station until it is played.
 */
object FirstLogos {
    /** What shows a logo reads it, and asks again after a change. */
    var changes by mutableIntStateOf(0)
        private set

    /** Before [stations] are written. Not under a rule: it covers the logos too. */
    fun begin(context: Context, stations: List<RadioStation>) {
        if (AppRule.of(PreferencesHelper.getForceFlags(context)) != AppRule.NONE) return
        val logos = stations.filter { it.getProxyTypeEnum() == ProxyType.NONE && !it.isHiddenService() }.mapNotNull { it.coverArtUri }
        PreferencesHelper.setWaitingLogos(context, logos.toSet())
    }

    /** While nobody can tell, every logo waits. */
    fun wait(context: Context, uri: String?): Boolean = PreferencesHelper.waitingLogosOrNull(context)?.let { uri in it } ?: true

    /** The library was opened, so now somebody can tell. */
    fun known() {
        changes++
    }

    fun played(context: Context, uri: String?) {
        val waiting = PreferencesHelper.getWaitingLogos(context)
        if (uri !in waiting) return
        PreferencesHelper.setWaitingLogos(context, waiting - uri.orEmpty())
        changes++
    }

    /** A rule, or "each station its own way", or the switch for logos. */
    fun chosen(context: Context) {
        if (PreferencesHelper.getWaitingLogos(context).isEmpty()) return
        PreferencesHelper.setWaitingLogos(context, emptySet())
        changes++
    }
}
