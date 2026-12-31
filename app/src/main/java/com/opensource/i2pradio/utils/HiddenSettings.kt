package com.opensource.i2pradio.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.recording.LentSettings
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.appScope
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Settings that say something about the user. Those of one group are stored together, or a proxy could get the password of another. */
internal enum class HiddenGroup(vararg val keys: String) {
    PROXY(
        PreferencesHelper.KEY_CUSTOM_PROXY_HOST, PreferencesHelper.KEY_CUSTOM_PROXY_PORT, PreferencesHelper.KEY_CUSTOM_PROXY_PROTOCOL,
        PreferencesHelper.KEY_CUSTOM_PROXY_USERNAME, PreferencesHelper.KEY_CUSTOM_PROXY_PASSWORD, PreferencesHelper.KEY_CUSTOM_PROXY_AUTH_TYPE,
        PreferencesHelper.KEY_CUSTOM_PROXY_CONNECTION_TIMEOUT, PreferencesHelper.KEY_CUSTOM_PROXY_SAVES
    ),
    VIEW(
        PreferencesHelper.KEY_SORT_ORDER, PreferencesHelper.KEY_LIBRARY_LIKED, PreferencesHelper.KEY_LIBRARY_NETWORKS, PreferencesHelper.KEY_LIBRARY_GENRES,
        PreferencesHelper.KEY_LIBRARY_SEED, PreferencesHelper.KEY_GENRE_FILTER
    ),
    PLACES(PreferencesHelper.KEY_PINNED_PLACES),
    LOGOS(PreferencesHelper.KEY_WAITING_LOGOS),
    STATION(PreferencesHelper.KEY_CURRENT_STATION_ID, PreferencesHelper.KEY_CURRENT_STATION_JSON),
    BYTES(PreferencesHelper.KEY_BANDWIDTH_USAGE_TOTAL, PreferencesHelper.KEY_BANDWIDTH_USAGE_SESSION, PreferencesHelper.KEY_BANDWIDTH_USAGE_LAST_RESET),
    FOLDER(PreferencesHelper.KEY_RECORDING_DIRECTORY_URI);

    /** In the table. Never change it. */
    val row = "settings/${name.lowercase(java.util.Locale.ROOT)}"
}

/** @property isKnown false if there may be something that can't be read now. It never means that there is nothing. */
internal class Stored(val values: Map<String, Any>, val isKnown: Boolean = true) {
    fun string(key: String) = values[key] as? String
    fun int(key: String, default: Int) = (values[key] as? Number)?.toInt() ?: default
    fun long(key: String) = (values[key] as? Number)?.toLong() ?: 0
    fun boolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    @Suppress("UNCHECKED_CAST") fun strings(key: String) = values[key] as? Set<String>
}

/**
 * The settings of [HiddenGroup]. Without encryption they lie in the settings of the app, as they always did. An encrypted library has
 * them itself, and here is a copy while it is open. What has not been moved yet still counts.
 *
 * A write to a library that was closed is lost without an error. So nothing counts as stored before the library was seen open after it.
 */
internal object HiddenSettings {
    private const val PREFERENCES = "DeutsiaRadioPrefs"
    /** In the row of the proxy: its password could not be read, and is still where it was. */
    const val PASSWORD_OUTSIDE = "password_outside"
    private const val STORE_BYTES_MILLIS = 60_000L

    /** What may change while the library is locked: a folder is chosen in another app. It waits in memory for the next login. */
    private val WHILE_LOCKED = setOf(HiddenGroup.STATION, HiddenGroup.BYTES, HiddenGroup.FOLDER)
    /** What a station that goes on playing or recording may need. Its recordings stay in the app, whatever folder was chosen. */
    private val TO_CONNECT = listOf(HiddenGroup.PROXY)

    private class Row(val text: String) {
        val values: Map<String, Any> by lazy { parse(text) }
        override fun equals(other: Any?) = other is Row && other.text == text
        override fun hashCode() = text.hashCode()
    }

    /** Of the open library. Null while it is locked, or if they could not be read. */
    @Volatile
    private var rows: Map<String, Row>? = null
    /** Not in the library yet. It counts more than [rows]. */
    private val waiting = LinkedHashMap<String, Row>()
    /** Of [TO_CONNECT], while the library is locked and one of [users] needs it. */
    private val kept = HashMap<String, Row>()
    private val users = HashSet<Any>()
    private val counted = AtomicLong()
    private val isStoreDue = AtomicBoolean()
    /** Held while the library is written. Always taken before the monitor of this object. */
    private val writing = Any()

    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private fun preferences(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    // ===== What the app reads and writes =====

    fun read(context: Context, group: HiddenGroup): Stored {
        if (!LibraryLock.isEncrypted(context)) return Stored(plain(context, group))
        rowOf(group)?.let { return Stored(it.values) }
        val plain = plain(context, group)
        return Stored(plain, isKnown = plain.isNotEmpty() || rows != null)
    }

    /**
     * @param change of all values of the group. Nothing left is stored too: that there is nothing.
     * @param isNow for whoever has to know whether it is stored. Otherwise that happens later, and is tried again at the next login.
     * @return false if it is not stored
     */
    fun edit(context: Context, group: HiddenGroup, isNow: Boolean = false, change: MutableMap<String, Any>.() -> Unit): Boolean {
        val app = context.applicationContext
        if (!LibraryLock.isEncrypted(app)) {
            // Without a lock: on the main thread everybody who listens to the settings is told before this returns, and may wait for
            // somebody who waits for it. So only what is changed is written.
            val before = plain(app, group)
            val after = before.toMutableMap().apply(change)
            preferences(app).edit().apply { put(after, group.keys.filter { before[it] != after[it] }) }.apply()
            return true
        }
        val before = read(app, group)
        synchronized(this) {
            if (rows == null && group !in WHILE_LOCKED) return false
            waiting[group.row] = Row(textOf(before.values.toMutableMap().apply(change)))
        }
        _changes.update { it + 1 }
        if (isNow) return store(app)
        appScope.launch(Dispatchers.IO) { store(app) }
        return true
    }

    /** Several values that belong together. */
    fun <T> steady(read: () -> T): T = synchronized(this) { read() }

    /** Of an encrypted library. Null if it can't be read now, although there may be one. */
    fun proxyPassword(context: Context): String? {
        val row = rowOf(HiddenGroup.PROXY)
        val password = (row?.values ?: plain(context, HiddenGroup.PROXY))[PreferencesHelper.KEY_CUSTOM_PROXY_PASSWORD] as? String
        if (!password.isNullOrEmpty()) return password
        val isMoved = row != null && row.values[PASSWORD_OUTSIDE] != true
        return if (isMoved) "" else PasswordEncryptionUtil.getCustomProxyPasswordOrNull(context)
    }

    private fun rowOf(group: HiddenGroup): Row? = synchronized(this) { waiting[group.row] ?: rows?.get(group.row) ?: kept[group.row] }

    /** Called for every piece that is loaded, so it is stored once a minute. */
    fun count(context: Context, bytes: Long) {
        counted.addAndGet(bytes)
        if (rows == null && LibraryLock.isEncrypted(context) || !isStoreDue.compareAndSet(false, true)) return
        val app = context.applicationContext
        appScope.launch(Dispatchers.IO) {
            delay(STORE_BYTES_MILLIS)
            isStoreDue.set(false)
            store(app)
        }
    }

    /** Not in what [read] says yet. */
    val uncounted: Long get() = counted.get()

    private fun addCounted(context: Context) {
        if (!LibraryLock.isEncrypted(context)) {
            val more = counted.getAndSet(0)
            if (more > 0) edit(context, HiddenGroup.BYTES) {
                for (key in listOf(PreferencesHelper.KEY_BANDWIDTH_USAGE_TOTAL, PreferencesHelper.KEY_BANDWIDTH_USAGE_SESSION)) put(key, ((get(key) as? Number)?.toLong() ?: 0L) + more)
            }
            return
        }
        if (rows == null) return
        val before = read(context, HiddenGroup.BYTES)
        val more = counted.getAndSet(0)
        if (more == 0L) return
        val values = before.values + listOf(PreferencesHelper.KEY_BANDWIDTH_USAGE_TOTAL, PreferencesHelper.KEY_BANDWIDTH_USAGE_SESSION).associateWith { before.long(it) + more }
        synchronized(this) { waiting[HiddenGroup.BYTES.row] = Row(textOf(values)) }
    }

    /** Write what waits. @return false if something still does */
    fun store(context: Context): Boolean = synchronized(writing) {
        addCounted(context)
        val new = synchronized(this) { waiting.toMap() }
        if (new.isEmpty()) return true
        val library = RadioDatabase.openOrNull()
        if (library == null || rows == null) return false
        val isLent = TO_CONNECT.any { it.row in new }
        try {
            if (isLent) LentSettings.during(context) { write(library.openHelper.writableDatabase, new) }
            else write(library.openHelper.writableDatabase, new)
            if (!RadioDatabase.isOpen(library)) return false
        } catch (e: Exception) {
            android.util.Log.w("HiddenSettings", "Not stored: ${e.javaClass.simpleName}")
            return false
        }
        synchronized(this) {
            rows = rows?.plus(new)
            new.forEach { (name, row) -> if (waiting[name] === row) waiting.remove(name) }
        }
        val groups = HiddenGroup.entries.filter { it.row in new && hasPlain(context, it) }
        if (groups.isNotEmpty() && isWrittenBack(library)) groups.forEach { forgetPlain(context, it, new.getValue(it.row)) }
        if (isLent) ScheduleRepository.settingsChanged(context)
        true
    }

    // ===== The login =====

    /** The rows of [library], or null if they can't be read. Not on the main thread. */
    fun load(library: RadioDatabase): Map<String, String>? = try {
        LibraryRows.all(library.openHelper.writableDatabase, "settings/")
    } catch (e: Exception) {
        android.util.Log.w("HiddenSettings", "They can't be read: ${e.javaClass.simpleName}")
        null
    }

    /** Before anybody gets the library. */
    fun take(loaded: Map<String, String>?) {
        synchronized(this) {
            rows = loaded?.mapValues { Row(it.value) }
            kept.clear()
        }
        _changes.update { it + 1 }
    }

    /** Before the library is closed. */
    fun lock(context: Context) {
        store(context)
        synchronized(this) {
            if (users.isNotEmpty()) for (group in TO_CONNECT) (waiting[group.row] ?: rows?.get(group.row))?.let { kept[group.row] = it }
            rows = null
        }
        _changes.update { it + 1 }
    }

    /** Another library, or for the tests another process. */
    fun forget() {
        synchronized(this) {
            rows = null
            waiting.clear()
            kept.clear()
            counted.set(0)
        }
        _changes.update { it + 1 }
    }

    // ===== While it is locked =====

    /** [user] may connect until [release], also after the library was locked. */
    fun hold(user: Any): Unit = synchronized(this) { users += user }

    fun release(user: Any) {
        synchronized(this) {
            users -= user
            if (users.isNotEmpty() || kept.isEmpty()) return
            kept.clear()
        }
        _changes.update { it + 1 }
    }

    /** For a user that starts while the library is locked, from the copy that was made for it. Nothing that is known is replaced. */
    fun lend(values: Map<String, String>) {
        synchronized(this) {
            if (rows != null || users.isEmpty()) return
            val new = TO_CONNECT.filter { it.row in values && it.row !in kept }
            if (new.isEmpty()) return
            for (group in new) kept[group.row] = Row(values.getValue(group.row))
        }
        _changes.update { it + 1 }
    }

    /** What [lend] needs of [group], complete. Null if it is not known, or its password can't be read. */
    fun toLend(context: Context, group: HiddenGroup): String? {
        val stored = read(context, group)
        if (!stored.isKnown || stored.values.isEmpty()) return null
        if (group != HiddenGroup.PROXY) return textOf(stored.values)
        val password = PreferencesHelper.getCustomProxyPasswordOrNull(context) ?: return null
        return textOf(stored.values - PASSWORD_OUTSIDE + (PreferencesHelper.KEY_CUSTOM_PROXY_PASSWORD to password))
    }

    // ===== Moving, see LibraryMove =====

    /**
     * Take what lies beside [library] into it. What it has already counts.
     * @param isOpen whether [library] has been open all the time
     * @return false if something is left
     */
    fun moveIn(context: Context, library: RadioDatabase, isOpen: () -> Boolean): Boolean = synchronized(writing) {
        val db = library.openHelper.writableDatabase
        val there = LibraryRows.all(db, "settings/").mapValues { Row(it.value) }
        val ownPassword = there[HiddenGroup.PROXY.row]?.takeIf { it.values[PASSWORD_OUTSIDE] == true }?.let { row ->
            PasswordEncryptionUtil.getCustomProxyPasswordOrNull(context)?.let {
                Row(textOf(row.values - PASSWORD_OUTSIDE + (PreferencesHelper.KEY_CUSTOM_PROXY_PASSWORD to it)))
            }
        }
        val first = HiddenGroup.entries.filter { it.row !in there && synchronized(this) { it.row !in waiting } }
            .mapNotNull { group -> whole(context, group)?.let { group.row to Row(textOf(it)) } }.toMap()
        // It came when the library was being encrypted, and the app may start anew right after that
        val station = synchronized(this) { waiting[HiddenGroup.STATION.row] }?.let { mapOf(HiddenGroup.STATION.row to it) }.orEmpty()
        val new = first + station + (if (ownPassword == null) emptyMap() else mapOf(HiddenGroup.PROXY.row to ownPassword))
        if (new.isNotEmpty()) write(db, new)
        if (!isOpen()) return false
        val groups = HiddenGroup.entries.filter { (it.row in there || it.row in new) && hasPlain(context, it) }
        if (new.isEmpty() && groups.isEmpty()) return true
        LibraryLock.afterStep("settings written")
        if (!isWrittenBack(library)) return false
        val now = LibraryRows.all(db, "settings/").mapValues { Row(it.value) }
        if (!isOpen() || new.any { (name, row) -> now[name] != row }) return false
        synchronized(this) { rows = rows?.plus(new) }
        // Until the next login nothing else can tell the proxy to what is planned
        if (HiddenGroup.PROXY in groups) LentSettings.update(context)
        for (group in groups) if (!forgetPlain(context, group, now.getValue(group.row))) return false
        LibraryLock.afterStep("plain settings gone")
        HiddenGroup.entries.none { it.row !in now && hasPlain(context, it) }
    }

    /**
     * All rows of [library] as plain settings, and whether that is on the disk. The rows stay.
     * @throws RefusedException if only the password of the proxy can't be stored
     */
    fun moveOut(context: Context, library: RadioDatabase): Boolean = synchronized(writing) {
        val rows = LibraryRows.all(library.openHelper.writableDatabase, "settings/").mapValues { Row(it.value) } + synchronized(this) { waiting.toMap() }
        for (group in HiddenGroup.entries) {
            val row = rows[group.row] ?: continue
            var values = row.values - PreferencesHelper.KEY_CUSTOM_PROXY_PASSWORD - PASSWORD_OUTSIDE
            // Android does not lend it any more. Every recording would fail, and in the usual folder none does.
            if (group == HiddenGroup.FOLDER && context.contentResolver.persistedUriPermissions.none { it.isWritePermission && it.uri.toString() == row.values[PreferencesHelper.KEY_RECORDING_DIRECTORY_URI] }) values = emptyMap()
            if (!preferences(context).commitAnew { put(values, group.keys.toList()) } || plain(context, group) != values) return false
            if (group != HiddenGroup.PROXY || row.values[PASSWORD_OUTSIDE] == true) continue
            val password = row.values[PreferencesHelper.KEY_CUSTOM_PROXY_PASSWORD] as? String ?: ""
            // The password of the library was right just now, so the Keystore answers. What can't be read all the same has lost its key.
            val isLost = PasswordEncryptionUtil.lookAgain(context) == PasswordEncryptionUtil.Look.UNREADABLE
            if (isLost && password.isEmpty()) continue
            if (isLost && !PasswordEncryptionUtil.replaceUnreadable(context)) throw RefusedException(Refusal.KEY_STORE)
            if (!PasswordEncryptionUtil.saveCustomProxyPassword(context, password) || PasswordEncryptionUtil.getCustomProxyPasswordOrNull(context) != password) return false
        }
        true
    }

    /** After [moveOut], if the library stays encrypted. */
    fun takeBack(context: Context, library: RadioDatabase) = synchronized(writing) {
        val rows = LibraryRows.all(library.openHelper.writableDatabase, "settings/")
        for (group in HiddenGroup.entries) rows[group.row]?.let { forgetPlain(context, group, Row(it)) }
    }

    /** The same without the library, which has all of [rows]. For this only their names count, and where the password is. */
    fun forgetPlain(context: Context, rows: Map<String, String>): Boolean =
        HiddenGroup.entries.filter { it.row in rows }.map { forgetPlain(context, it, Row(rows.getValue(it.row))) }.all { it }

    /** What [forgetPlain] needs of [rows], without what they say. */
    fun namesOf(rows: Map<String, String>): Map<String, String> =
        rows.mapValues { (_, text) -> if (Row(text).values[PASSWORD_OUTSIDE] == true) "{\"$PASSWORD_OUTSIDE\":true}" else "{}" }

    // ===== The rows =====

    private fun write(db: SupportSQLiteDatabase, rows: Map<String, Row>) = LibraryRows.put(db, rows.mapValues { it.value.text })

    /** SQLite keeps what is new in a journal first, and nothing says when that is on the disk. */
    fun isWrittenBack(library: RadioDatabase): Boolean {
        repeat(5) { round ->
            if (round > 0) Thread.sleep(100L * round)
            // Without a journal of this kind it answers 0 too
            if (library.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() && it.getInt(0) == 0 }) return true
        }
        return false
    }

    // ===== The settings of the app =====

    private fun plain(context: Context, group: HiddenGroup): Map<String, Any> {
        val all = preferences(context).all
        return buildMap { for (key in group.keys) all[key]?.let { put(key, if (it is Set<*>) it.toSet() as Any else it) } }
    }

    /** With the password of the proxy. If only that can't be read, it alone stays where it is, until a later login. Null if there is nothing. */
    private fun whole(context: Context, group: HiddenGroup): Map<String, Any>? {
        val values = plain(context, group)
        if (group != HiddenGroup.PROXY) return values.ifEmpty { null }
        val old = values[PreferencesHelper.KEY_CUSTOM_PROXY_PASSWORD] as? String
        val password = if (old.isNullOrEmpty()) PasswordEncryptionUtil.getCustomProxyPasswordOrNull(context) else old
        if (password == null) return if (values.isEmpty()) null else values - PreferencesHelper.KEY_CUSTOM_PROXY_PASSWORD + (PASSWORD_OUTSIDE to true)
        return if (values.isEmpty() && password.isEmpty()) null else values + (PreferencesHelper.KEY_CUSTOM_PROXY_PASSWORD to password)
    }

    private fun hasPlain(context: Context, group: HiddenGroup) =
        plain(context, group).isNotEmpty() || group == HiddenGroup.PROXY && PasswordEncryptionUtil.mayHaveCustomProxyPassword(context)

    /** @param row what the library has instead */
    private fun forgetPlain(context: Context, group: HiddenGroup, row: Row): Boolean {
        val isGone = preferences(context).commitAnew { group.keys.forEach { remove(it) } }
        val keepsPassword = group != HiddenGroup.PROXY || row.values[PASSWORD_OUTSIDE] == true
        return (keepsPassword || PasswordEncryptionUtil.forgetCustomProxyPassword(context)) && isGone
    }

    private fun SharedPreferences.Editor.put(values: Map<String, Any>, keys: List<String>) = keys.forEach { key ->
        when (val value = values[key]) {
            null -> remove(key)
            is String -> putString(key, value)
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is Long -> putLong(key, value)
            is Set<*> -> putStringSet(key, value.mapTo(mutableSetOf()) { it as String })
            else -> error("Not a setting")
        }
    }

    /** With the kinds that Android has for settings, because they come back to them. */
    private fun textOf(values: Map<String, Any>): String = JSONObject().apply {
        for ((key, value) in values.toSortedMap()) put(
            key, when (value) {
                is Long -> JSONObject().put("long", value)
                is Set<*> -> JSONArray(value.map { it as String }.sorted())
                else -> value
            }
        )
    }.toString()

    private fun parse(text: String): Map<String, Any> = JSONObject(text).run {
        keys().asSequence().associateWith { key ->
            when (val value = get(key)) {
                is JSONObject -> value.getLong("long")
                is JSONArray -> List(value.length()) { value.getString(it) }.toSet()
                else -> value
            }
        }
    }
}

/**
 * Android 7 writes nothing and calls it stored if the values are already in memory, also if the disk never got them. So there is always a change.
 * @return whether it is on the disk
 */
internal fun SharedPreferences.commitAnew(change: SharedPreferences.Editor.() -> Unit): Boolean = edit().apply {
    change()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) putBoolean("written", !getBoolean("written", false))
}.commit()

/** The table of the hidden values. On whichever thread, and also for a library that nobody else has. */
internal object LibraryRows {
    fun all(db: SupportSQLiteDatabase, prefix: String): Map<String, String> =
        db.query("SELECT name, value FROM hidden_values WHERE substr(name, 1, ${prefix.length}) = ?", arrayOf(prefix)).use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1)) }
        }

    fun put(db: SupportSQLiteDatabase, rows: Map<String, String>) {
        db.beginTransaction()
        try {
            rows.forEach { (name, value) -> db.execSQL("INSERT OR REPLACE INTO hidden_values (name, value) VALUES (?, ?)", arrayOf(name, value)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun remove(db: SupportSQLiteDatabase, name: String) = db.execSQL("DELETE FROM hidden_values WHERE name = ?", arrayOf(name))

    fun delete(db: SupportSQLiteDatabase, prefix: String) =
        db.execSQL("DELETE FROM hidden_values WHERE substr(name, 1, ${prefix.length}) = ?", arrayOf(prefix))
}
