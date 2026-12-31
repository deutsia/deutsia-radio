package com.opensource.i2pradio.ui.connection

import android.content.Context
import android.content.Intent
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.alarm.AlarmScheduler
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.RuleGuard
import com.opensource.i2pradio.recording.RecordingScheduler
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.util.FirstLogos

/** What the user decides about how the app connects. The only code that changes the rule or its proxy. */
object Connections {
    private const val PREFERENCES = "connections"
    private const val KEY_TOR_BY_RULE = "tor_by_rule"

    /**
     * The proxy stays stored, whatever [rule] is chosen, and Tor goes on when a rule does not need
     * it: its own stations may. From a visible screen only, because it reaches a service.
     */
    fun choose(context: Context, rule: AppRule) {
        val app = context.applicationContext
        val before = PreferencesHelper.getForceFlags(app)
        if (before == rule.flags) return FirstLogos.chosen(app)
        PreferencesHelper.setForceFlags(app, rule.flags)
        // Only now, so that none is loaded the old way.
        FirstLogos.chosen(app)
        // Only the leftovers of an old version are gone. Everything connects as before.
        if (AppRule.of(before) == rule) return
        if (rule.needsTor) {
            if (!PreferencesHelper.isEmbeddedTorEnabled(app)) notes(app).edit().putBoolean(KEY_TOR_BY_RULE, true).apply()
            // A look at the port of this phone. InviZible opens after a touch on Start.
            PreferencesHelper.setEmbeddedTorEnabled(app, true)
            TorManager.initialize(app)
        } else if (notes(app).getBoolean(KEY_TOR_BY_RULE, false)) {
            // The rule had turned it on. Without Tor, every start of the app would go on asking for it.
            if (TorManager.state !in setOf(TorManager.TorState.CONNECTED, TorManager.TorState.STARTING)) PreferencesHelper.setEmbeddedTorEnabled(app, false)
            notes(app).edit().remove(KEY_TOR_BY_RULE).apply()
        }
        endOldConnections(app)
    }

    /** The user starts or stops Tor himself. From then on it is his choice, and no rule takes it back. */
    fun chooseTor(context: Context, on: Boolean) {
        val app = context.applicationContext
        notes(app).edit().remove(KEY_TOR_BY_RULE).apply()
        PreferencesHelper.setEmbeddedTorEnabled(app, on)
    }

    private fun notes(app: Context) = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /**
     * Does not choose a rule. An empty host clears the proxy, and a rule that uses it then blocks.
     *
     * @param keepsPassword the saved one could not be read, and nobody has typed another
     * @return false if the password can't be stored
     */
    fun setProxy(context: Context, proxy: ProxySettings, keepsPassword: Boolean = false): Boolean {
        val app = context.applicationContext
        val changes = PreferencesHelper.getCustomProxy(app) != proxy
        val isSaved = PreferencesHelper.setCustomProxy(app, proxy, keepsPassword)
        if (changes && AppRule.of(PreferencesHelper.getForceFlags(app)).usesProxy) endOldConnections(app)
        return isSaved
    }

    /** What still runs was connected by the old rule or through the old proxy. */
    private fun endOldConnections(app: Context) {
        // Playback, and the recording of the station that plays.
        app.startService(Intent(app, RadioService::class.java).setAction(RadioService.ACTION_STOP))
        // Logos, the directories and playlists that are looked up.
        RuleGuard.rulesChanged()
        AndroidAutoComponentManager.applyStoredPreference(app)
        // What one needs to start while the library is locked
        ScheduleRepository.settingsChanged(app)
        // Scheduled recordings that run change over, and so does an alarm.
        RecordingScheduler.refresh(app)
        AlarmScheduler.refresh(app)
    }
}
