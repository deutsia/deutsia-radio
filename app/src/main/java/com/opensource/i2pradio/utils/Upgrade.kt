package com.opensource.i2pradio.utils

import android.database.sqlite.SQLiteDatabase
import com.opensource.i2pradio.data.LibraryException
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.utils.LibraryFile.Kind
import java.io.File
import java.io.IOException

/** What a right password has opened. */
internal class Proof(
    /** Null if the new lock could not be made or stored. The next login tries again. */
    val keys: KeyFile?,
    val opened: PasswordSlots.Opened,
    val isEncrypted: Boolean,
    val notice: LibraryNotice? = null,
    /** The library should be encrypted and is not. [keys] says plain, and is not stored yet: the user decides. */
    val isUndecided: Boolean = false
) {
    /**
     * Whether the library can be opened although the new lock was not stored: the old one still opens it next time.
     * A new library would be lost, and one that is not encrypted any more would stay shut.
     */
    fun canDoWithout(old: OldValues): Boolean = notice == null && isEncrypted == old.isEncrypted
}

/**
 * The first login after an update from 1.8.1 or older, or after somebody has gone back to such a version.
 * The library keeps the key it has. Only the way to it changes, and a complete library is not written to.
 */
internal class Upgrade(
    private val library: File,
    private val slots: PasswordSlots,
    private val old: OldValues,
    private val before: KeyFile?
) {
    /** The result is not stored yet. @throws RefusedException [LibraryException] */
    fun prove(password: CharArray): Proof = Login(password).run {
        try { prove() } finally { wipe() }
    }

    private inner class Login(private val password: CharArray) {
        private var stretched: ByteArray? = null

        fun wipe() = stretched?.fill(0)

        /** The key of a file, for the salt that is stored. Null if another password or another salt belongs to it. */
        private fun keyOf(file: File): ByteArray? {
            val salt = old.salt ?: throw LibraryException(LibraryTrouble.MISMATCH)
            val stretched = stretched ?: LegacyLock.stretch(password, salt).also { stretched = it }
            val key = LegacyLock.fileKey(stretched, LibraryFile.headOf(file)!!)
            return key.takeIf { CipherFile.opens(file, it, mayRollBack = file == library) }
        }

        private val isRight by lazy { old.passwordHash != null && PasswordHashUtil.verifyPassword(password, old.passwordHash) }

        private fun mustBeRight() {
            if (!isRight) throw RefusedException(Refusal.WRONG_PASSWORD)
        }

        /** Every old version stored a new password before it changed the library, and may have been ended in between. */
        private fun refuse(): Nothing = throw RefusedException(if (isRight) Refusal.EARLIER_PASSWORD else Refusal.WRONG_PASSWORD)

        fun prove(): Proof = when {
            LibraryFile.kindOf(library) == Kind.ENCRYPTED -> encrypted(keyOf(library) ?: refuse())
            LibraryFile.kindOf(library) == Kind.MISSING && old.isEncrypted -> withoutLibrary()
            else -> {
                mustBeRight()
                plain(isUndecided = old.isEncrypted)
            }
        }

        /** An old version deleted the library before it renamed the new one. */
        private fun withoutLibrary(): Proof {
            val (plain, encrypted) = Leftovers.of(library).partition { LibraryFile.kindOf(it) == Kind.PLAIN }
            plain.firstOrNull(::isIntact)?.let {
                mustBeRight()
                adopt(it, library)
                return plain(isUndecided = false)
            }
            for (file in encrypted) {
                val key = keyOf(file) ?: continue
                adopt(file, library)
                return encrypted(key)
            }
            // The salt of a new password was stored last. Without it nobody can open the file.
            if (encrypted.any { !it.name.endsWith(Leftovers.REKEYED) }) refuse()
            mustBeRight()
            if (plain.isNotEmpty()) throw LibraryException(LibraryTrouble.DAMAGED)
            return encrypted(newSecret(), if (encrypted.isEmpty()) LibraryNotice.GONE else LibraryNotice.GONE_WITH_COPY)
        }

        private fun plain(isUndecided: Boolean) = withSlot(newSecret(), false, null, isUndecided) { LockState(false, null, it) }

        private fun encrypted(key: ByteArray, notice: LibraryNotice? = null): Proof {
            val head = LibraryFile.headOf(library)
            val leftover = if (head == null) null else Leftovers.of(library).filter { LibraryFile.kindOf(it) == Kind.ENCRYPTED }.firstNotNullOfOrNull { file ->
                try {
                    keyOf(file)?.let { Leftovers.close(file, it, key) }
                } catch (e: Exception) {
                    // A half one. It is kept.
                    null
                }
            }
            // Only the way to the key was lost. An old version that had changed the key would have made another file.
            val same = before?.now?.takeIf { head != null && head.contentEquals(it.head) }
            return withSlot(key, true, notice, false) { LockState(true, head, it, leftover, same?.recovery, same?.news) }
        }

        private fun withSlot(secret: ByteArray, isEncrypted: Boolean, notice: LibraryNotice?, isUndecided: Boolean, state: (PasswordSlot) -> LockState): Proof {
            val opened = try {
                slots.create(password, secret, before?.now?.password)
            } catch (e: RefusedException) {
                android.util.Log.e("Upgrade", "The new lock can't be made. The old one stays.: ${e.javaClass.simpleName}")
                return Proof(null, PasswordSlots.Opened(null, secret, ByteArray(0)), isEncrypted, notice, isUndecided)
                    .takeIf { it.canDoWithout(old) } ?: throw e
            }
            val keys = KeyFile((before?.sequence ?: 0) + 1, state(opened.slot!!), old = OldLock.KEPT, oldMark = old.mark)
            return Proof(keys, opened, isEncrypted, notice, isUndecided)
        }
    }

    companion object {
        /** Give a complete copy the place of the library, which is gone. */
        fun adopt(leftover: File, library: File) {
            LibraryFile.deleteJournals(library)
            if (!leftover.renameTo(library)) throw IOException("${leftover.name} can't be renamed")
            syncFolder(library.parentFile!!)
        }

        /** A plain copy is complete. */
        fun isIntact(file: File): Boolean = try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY) { /* nothing is deleted */ }.use { db ->
                db.rawQuery("PRAGMA quick_check(1)", null).use { it.moveToFirst() && it.getString(0) == "ok" } &&
                    db.rawQuery("SELECT 1 FROM sqlite_master WHERE name = 'radio_stations'", null).use { it.moveToFirst() }
            }
        } catch (e: android.database.sqlite.SQLiteException) {
            false
        }
    }
}
