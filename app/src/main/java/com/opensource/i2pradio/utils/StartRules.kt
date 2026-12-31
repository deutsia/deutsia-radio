package com.opensource.i2pradio.utils

import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.utils.LibraryFile.Kind
import java.io.File
import java.io.IOException

/** What an old version of the app has stored about the encryption. See [LegacyLock]. */
internal class OldValues(val isEncrypted: Boolean, val salt: ByteArray?, val passwordHash: String?, val mark: ByteArray)

/** What can be done with the library. */
internal sealed interface Start {
    /** Nothing is encrypted. Whether the app asks for the password is up to the user. */
    class Open(val keys: KeyFile) : Start

    /** Only the password opens it. */
    class Locked(val keys: KeyFile) : Start

    /** The settings of an old version decide. [keys] is what a newer one has left before that. */
    class Upgrade(val keys: KeyFile?) : Start

    /** Neither old nor new settings, and no encrypted library. */
    data object New : Start

    /** Nothing is changed until the user decides. */
    class Blocked(val trouble: LibraryTrouble, val keys: KeyFile?) : Start
}

/**
 * Finds out at every start of the app what the files say, and completes an interrupted change.
 * Reads a small file and 16 bytes. The Keystore and the old settings are only asked if the files don't fit together.
 */
internal class StartRules(
    private val library: File,
    private val store: KeyFileStore,
    /** There was a key file once. */
    private val wasMade: Boolean,
    /** The settings of the old version still count, if the key file is gone. */
    private val oldCounts: Boolean,
    private val hasOld: () -> Boolean,
    /** Throws if they can't be read. */
    private val readOld: () -> OldValues?
) {
    private val converted = LibraryFile.converted(library)
    private val unfinished = LibraryFile.unfinished(library)

    fun run(): Start = try {
        LibraryFile.deleteWithJournals(unfinished)
        when (val found = store.read()) {
            is KeyFileStore.Found.Valid -> withKeys(found.keys)
            KeyFileStore.Found.TooNew -> Start.Blocked(LibraryTrouble.TOO_NEW, null)
            KeyFileStore.Found.Damaged -> withoutKeys(true)
            KeyFileStore.Found.Missing -> withoutKeys(wasMade)
        }
    } catch (e: IOException) {
        android.util.Log.e("StartRules", "The library can't be read: ${e.javaClass.simpleName}")
        Start.Blocked(LibraryTrouble.OTHER, null)
    }

    private fun withoutKeys(wasMade: Boolean): Start = when {
        // Never a new installation: that would open the app without its password
        wasMade -> if (oldCounts && hasOld()) Start.Upgrade(null) else Start.Blocked(LibraryTrouble.LOCK_LOST, null)
        hasOld() -> Start.Upgrade(null)
        LibraryFile.kindOf(library) == Kind.ENCRYPTED -> Start.Blocked(LibraryTrouble.LOCK_LOST, null)
        else -> Start.New
    }

    private fun withKeys(found: KeyFile): Start {
        val keys = if (found.next == null) found else when (val settled = settle(found)) {
            is Settled.Done -> settled.keys
            is Settled.Kept -> settled.keys
            is Settled.Unknown -> return Start.Blocked(settled.trouble, found)
        }
        val head = LibraryFile.headOf(library)
        val kind = LibraryFile.kindOf(head)
        val now = keys.now
        return when {
            !now.isEncrypted -> if (kind != Kind.ENCRYPTED) Start.Open(keys) else changedByOld(keys)
            kind == Kind.ENCRYPTED && now.head != null && !now.head.contentEquals(head) -> changedByOld(keys)
            // Also if the file is missing or plain. The user is told after the login.
            else -> Start.Locked(keys)
        }.also {
            // Left by a change that never became valid. Without the library it could be all there is.
            if (it !is Start.Blocked && it !is Start.Upgrade && kind != Kind.MISSING) LibraryFile.deleteWithJournals(converted)
        }
    }

    /** Somebody has gone back to an old version, encrypted the library or changed its password there, and updated again. */
    private fun changedByOld(keys: KeyFile): Start = try {
        val old = if (hasOld()) readOld() else null
        if (old != null && old.isEncrypted && keys.oldMark?.contentEquals(old.mark) != true) Start.Upgrade(keys)
        else Start.Blocked(LibraryTrouble.MISMATCH, keys)
    } catch (e: OldSettings.UnreadableException) {
        Start.Blocked(LibraryTrouble.KEY_STORE, keys)
    }

    sealed interface Settled {
        /** The new library and the new lock are valid. */
        class Done(val keys: KeyFile) : Settled

        /** The old ones are. */
        class Kept(val keys: KeyFile) : Settled

        /** Both files are kept, and nothing may be written to either. */
        class Unknown(val trouble: LibraryTrouble) : Settled
    }

    /** Complete the change that [keys] announces, or take it back. */
    fun settle(keys: KeyFile): Settled {
        val next = keys.next ?: return Settled.Done(keys)
        fun done(): Settled {
            val settled = keys.following(now = next)
            return if (store.write(settled)) Settled.Done(settled) else Settled.Unknown(LibraryTrouble.OTHER)
        }
        fun takeBack(): Settled {
            val before = keys.following()
            // In this order: a copy that still counts must not be gone
            if (!store.write(before)) return Settled.Unknown(LibraryTrouble.OTHER)
            LibraryFile.deleteWithJournals(converted)
            return Settled.Kept(before)
        }
        val head = LibraryFile.headOf(library)
        if (next.fits(head)) return done()
        if (head != null && !keys.now.fits(head)) return Settled.Unknown(LibraryTrouble.MISMATCH)
        val isReady = next.fits(LibraryFile.headOf(converted)) && !LibraryFile.hasOpenJournal(library)
        if (!isReady) return if (head != null) takeBack() else Settled.Unknown(LibraryTrouble.MISMATCH)
        LibraryFile.deleteJournals(library)
        if (!converted.renameTo(library)) {
            android.util.Log.e("StartRules", "The converted library can't be put in its place")
            return takeBack()
        }
        syncFolder(library.parentFile!!)
        return done()
    }

    private fun LockState.fits(head: ByteArray?): Boolean = when (LibraryFile.kindOf(head)) {
        Kind.MISSING -> false
        Kind.PLAIN -> !isEncrypted
        // Without a head it was never seen, and the password will tell
        Kind.ENCRYPTED -> isEncrypted && (this.head == null || this.head.contentEquals(head))
    }
}
