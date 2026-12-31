package com.opensource.i2pradio.recording

import android.content.Context
import com.opensource.i2pradio.alarm.AlarmStations
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.net.TorSnapshot
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.HiddenGroup
import com.opensource.i2pradio.utils.HiddenSettings
import com.opensource.i2pradio.utils.LibraryLock
import org.json.JSONObject

/**
 * What a recording or an alarm needs of the settings in an encrypted library when it starts while that is locked: the proxy, if
 * that goes through it. There is only a file while something is planned that needs it.
 */
internal object LentSettings {
    /** Also named in OldSettings, or its key could be replaced. */
    private const val FILE = "settings_for_start"

    @Volatile private var file: DeviceKeyFile? = null

    private fun file(context: Context) = file ?: synchronized(this) {
        file ?: DeviceKeyFile(context.applicationContext, FILE, "settings").also { file = it }
    }

    fun exists(context: Context): Boolean = file(context).exists()

    /** After the copies of the stations were written. What can't be read now stays as it was. */
    fun update(context: Context): Unit = synchronized(this) {
        if (!isNeeded(context)) return delete(context)
        if (!HiddenSettings.read(context, HiddenGroup.PROXY).isKnown) return
        val proxy = HiddenSettings.toLend(context, HiddenGroup.PROXY) ?: return delete(context)
        val text = JSONObject().put(HiddenGroup.PROXY.row, proxy).toString()
        val isKnown = try { file(context).holds(text) } catch (e: Exception) { false }
        // An old one could lead to a proxy that the user does not want any more.
        if (!isKnown && !file(context).write(text)) delete(context)
    }

    /** Also while the library is locked. */
    fun deleteUnlessNeeded(context: Context): Unit = synchronized(this) { if (exists(context) && !isNeeded(context)) delete(context) }

    /** Whether anything that is planned goes through the proxy of the app. */
    private fun isNeeded(context: Context): Boolean {
        if (!LibraryLock.isEncrypted(context)) return false
        // Not all at once with getForceFlags: whoever changes the proxy may hold its lock and wait for this one
        val force = PreferencesHelper.run { ForceFlags(isForceTorAll(context), isForceTorExceptI2P(context), isForceCustomProxy(context), isForceCustomProxyExceptTorI2P(context)) }
        if (!force.customProxy && !force.customProxyExceptTorI2P) return false
        val stations = try {
            ScheduleStore.get(context).allOrNull()?.map { it.station }?.plus(AlarmStations.get(context).all().map { it.station })
        } catch (_: Exception) {
            null
        }
        // Without a proxy the answer names what is missing
        return stations?.any {
            StreamRouter.decide(force, TorSnapshot(false, "", 0), false, it.type, it.proxy, it.url, null) == StreamRoute.Blocked(BlockReason.GLOBAL_PROXY_NOT_CONFIGURED)
        } ?: exists(context)
    }

    /** Around a change of the library, so that there is never one that is older than that. */
    fun <T> during(context: Context, write: () -> T): T = synchronized(this) {
        if (!exists(context)) return write()
        delete(context)
        try {
            write()
        } finally {
            update(context)
        }
    }

    fun delete(context: Context) = file(context).delete()

    /** For a service that has said [HiddenSettings.hold]. Reads the disk. */
    fun lend(context: Context) {
        if (!LibraryLock.isEncrypted(context) || !exists(context)) return
        try {
            val json = JSONObject(file(context).read() ?: return)
            HiddenSettings.lend(json.keys().asSequence().associateWith { json.getString(it) })
        } catch (e: Exception) {
            file(context).log("can't be read", e)
        }
    }
}
