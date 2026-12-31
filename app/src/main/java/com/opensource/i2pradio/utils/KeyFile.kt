package com.opensource.i2pradio.utils

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.io.encoding.Base64

/** What one run of Argon2id costs. */
internal data class Cost(val memoryKib: Int, val passes: Int, val lanes: Int)

/** A secret that the password of the user opens, but only on this phone. See [PasswordSlots]. */
internal class PasswordSlot(
    val cost: Cost,
    val salt: ByteArray,
    /** The name of the key in the Keystore. */
    val alias: String,
    /** Tells that key from another one. */
    val check: ByteArray,
    val iv: ByteArray,
    /** The secret, encrypted. */
    val key: ByteArray
)

/** The key of a copy that an old version has left, encrypted with the key of the library. See [Leftovers]. */
internal class LeftoverKey(val file: String, val iv: ByteArray, val key: ByteArray)

/** How the library is locked. Its secret is the key of an encrypted library, or else only proves the password. */
internal class LockState(
    val isEncrypted: Boolean,
    /** How the encrypted library begins. It never changes. Null while there is none yet. */
    val head: ByteArray?,
    /** Null if the app has no password. */
    val password: PasswordSlot?,
    val leftover: LeftoverKey? = null,
    /** Null if there is no recovery code. Only for an encrypted library. */
    val recovery: RecoverySlot? = null,
    /** Until the user was told. */
    val news: RecoveryNews? = null,
    /** Null if no finger opens the library. Only for an encrypted one. */
    val finger: FingerSlot? = null,
    /** A finger did open the app, until the library got its present key. The user is asked once whether it should again. */
    val offersFinger: Boolean = false
) {
    fun copy(
        head: ByteArray? = this.head, password: PasswordSlot? = this.password, leftover: LeftoverKey? = this.leftover,
        recovery: RecoverySlot? = this.recovery, news: RecoveryNews? = this.news, finger: FingerSlot? = this.finger, offersFinger: Boolean = this.offersFinger
    ) = LockState(isEncrypted, head, password, leftover, recovery, news, finger, offersFinger)
}

/** Whether the settings of old versions still open the library. */
internal enum class OldLock {
    NONE,
    KEPT,

    /** They were made useless. */
    FENCED,

    /** They should have been when the lock was changed, but could not be written. Nothing here goes by them any more, and it is tried again. */
    RETIRED
}

/** The content of keys.json: everything about the lock but the password and the key of the phone. */
internal class KeyFile(
    val sequence: Int,
    val now: LockState,
    /** Valid as soon as the converted copy has replaced the library. */
    val next: LockState? = null,
    val old: OldLock = OldLock.NONE,
    /** Tells whether an old version has changed its settings since. */
    val oldMark: ByteArray? = null
) {
    fun following(now: LockState = this.now, next: LockState? = null, old: OldLock = this.old, oldMark: ByteArray? = this.oldMark) =
        KeyFile(sequence + 1, now, next, old, oldMark)

    fun toBytes(): ByteArray = JSONObject()
        .put("v", VERSION)
        .put("seq", sequence)
        .put("now", json(now))
        .put("old", old.name.lowercase())
        .apply {
            if (next != null) put("next", json(next))
            if (oldMark != null) put("oldMark", Base64.encode(oldMark))
        }
        .toString().toByteArray()

    /** Not a key file, or a damaged one. */
    class DamagedException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /** A newer version of the app has written it. */
    class TooNewException(message: String) : IOException(message)

    companion object {
        private const val VERSION = 1
        private const val ARGON2ID = "argon2id"
        private const val ARGON2_VERSION = 19

        /** @throws DamagedException [TooNewException] */
        fun parse(bytes: ByteArray): KeyFile = try {
            val json = JSONObject(String(bytes))
            if (json.getInt("v") != VERSION) throw TooNewException("Version ${json.getInt("v")}")
            KeyFile(
                sequence = json.getInt("seq"),
                now = state(json.getJSONObject("now")),
                next = json.optJSONObject("next")?.let(::state),
                old = OldLock.valueOf(json.getString("old").uppercase()),
                oldMark = json.bytesOrNull("oldMark", 32)
            )
        } catch (e: JSONException) {
            throw DamagedException("Not a key file", e)
        } catch (e: IllegalArgumentException) {
            throw DamagedException("Not a key file", e)
        }

        private fun state(json: JSONObject): LockState {
            val isEncrypted = when (json.getString("lib")) {
                "encrypted" -> true
                "plain" -> false
                else -> throw DamagedException("Unknown library")
            }
            val password = json.optJSONObject("password")?.let(::slot)
            if (isEncrypted && password == null) throw DamagedException("Encrypted, but without a password")
            return LockState(
                isEncrypted, json.bytesOrNull("head", LibraryFile.HEAD), password,
                json.optJSONObject("leftover")?.let { LeftoverKey(it.getString("file"), it.bytes("iv", 12), it.bytes("key", 48)) },
                json.optJSONObject("recovery")?.let(RecoverySlot::parse),
                json.optJSONObject("news")?.let { RecoveryNews(RecoveryNews.What.valueOf(it.getString("what").uppercase()), it.getLong("at")) },
                json.optJSONObject("biometric")?.let(FingerSlot::parse), json.optBoolean("offersBiometric")
            )
        }

        private fun slot(json: JSONObject): PasswordSlot {
            if (json.getString("kdf") != ARGON2ID || json.getInt("kdfv") != ARGON2_VERSION) throw TooNewException("Unknown way to stretch a password")
            val cost = Cost(json.getInt("m"), json.getInt("t"), json.getInt("p"))
            // Also a limit for a file that somebody has changed
            if (cost.memoryKib !in 8 * 1024..256 * 1024 || cost.passes !in 1..64 || cost.lanes !in 1..16) throw TooNewException("$cost")
            return PasswordSlot(cost, json.bytes("salt", 16), json.getString("alias"), json.bytes("check", 16), json.bytes("iv", 12), json.bytes("key", 48))
        }

        private fun JSONObject.bytesOrNull(name: String, size: Int): ByteArray? = if (isNull(name)) null else bytes(name, size)

        private fun json(state: LockState) = JSONObject().put("lib", if (state.isEncrypted) "encrypted" else "plain").apply {
            if (state.head != null) put("head", Base64.encode(state.head))
            state.password?.let {
                put("password", JSONObject()
                    .put("kdf", ARGON2ID).put("kdfv", ARGON2_VERSION)
                    .put("m", it.cost.memoryKib).put("t", it.cost.passes).put("p", it.cost.lanes)
                    .put("salt", Base64.encode(it.salt)).put("alias", it.alias).put("check", Base64.encode(it.check))
                    .put("iv", Base64.encode(it.iv)).put("key", Base64.encode(it.key)))
            }
            state.recovery?.let { put("recovery", it.toJson()) }
            state.news?.let { put("news", JSONObject().put("what", it.what.name.lowercase()).put("at", it.at)) }
            state.finger?.let { put("biometric", it.toJson()) }
            if (state.offersFinger) put("offersBiometric", true)
            state.leftover?.let {
                put("leftover", JSONObject().put("file", it.file).put("iv", Base64.encode(it.iv)).put("key", Base64.encode(it.key)))
            }
        }
    }
}

/** @throws KeyFile.DamagedException [JSONException] [IllegalArgumentException] */
internal fun JSONObject.bytes(name: String, size: Int): ByteArray =
    Base64.decode(getString(name)).also { if (it.size != size) throw KeyFile.DamagedException("$name has ${it.size} bytes") }

/** keys.json and its backup. */
internal class KeyFileStore(val folder: File) {
    private val file = File(folder, "keys.json")
    private val backup = File(folder, "keys.bak.json")

    val files get() = listOf(file, backup)

    sealed interface Found {
        class Valid(val keys: KeyFile) : Found
        data object Missing : Found
        data object Damaged : Found
        data object TooNew : Found
    }

    /** Also repairs one of the two files with the other one. */
    fun read(): Found {
        val first = look(file)
        if (first is Found.TooNew) return first
        if (first is Found.Valid) {
            if (bytesOf(backup)?.contentEquals(bytesOf(file)) != true) copy(file, backup)
            return first
        }
        val second = look(backup)
        if (second is Found.Valid) copy(backup, file)
        return if (second is Found.Missing) first else second
    }

    /** Does not say more about a file that can't be read than that it is damaged: it is not missing. */
    private fun look(file: File): Found {
        if (!file.exists()) return Found.Missing
        return try {
            Found.Valid(KeyFile.parse(file.readBytes()))
        } catch (e: KeyFile.TooNewException) {
            Found.TooNew
        } catch (e: IOException) {
            Found.Damaged
        }
    }

    private fun bytesOf(file: File): ByteArray? = try { file.readBytes() } catch (e: IOException) { null }

    private fun copy(from: File, to: File) {
        bytesOf(from)?.let { put(to, it) }
    }

    /**
     * The old backup goes first: it could open the library with a password that is no longer valid. But not while it is the
     * only good one, because [read] may have failed to repair the other: then it stays until the new file is there.
     * @return whether it is on the disk. If not, [read] tells what is.
     */
    fun write(keys: KeyFile): Boolean {
        val bytes = keys.toBytes()
        folder.mkdirs()
        if (look(file) is Found.Valid) backup.delete()
        if (!put(file, bytes) || bytesOf(file)?.contentEquals(bytes) != true) return false
        backup.delete()
        // Without it the next start makes one
        put(backup, bytes)
        return true
    }

    private fun put(to: File, bytes: ByteArray): Boolean {
        val part = File(to.path + ".tmp")
        return try {
            FileOutputStream(part).use {
                it.write(bytes)
                it.fd.sync()
            }
            part.renameTo(to) && syncFolder(folder)
        } catch (e: IOException) {
            android.util.Log.e("KeyFile", "${to.name} can't be written: ${e.javaClass.simpleName}")
            false
        } finally {
            part.delete()
        }
    }

    /** After an upgrade that did not work. The old settings count then. */
    fun remove() {
        file.delete()
        backup.delete()
    }
}

/** What was made, renamed or deleted in [folder] is on the disk after this. */
internal fun syncFolder(folder: File): Boolean = try {
    val fd = Os.open(folder.path, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(fd)
    } finally {
        Os.close(fd)
    }
    true
} catch (e: ErrnoException) {
    android.util.Log.w("KeyFile", "${folder.name} can't be synced: ${e.javaClass.simpleName}")
    false
}
