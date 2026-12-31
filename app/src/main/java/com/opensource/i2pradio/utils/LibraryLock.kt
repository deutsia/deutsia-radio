package com.opensource.i2pradio.utils

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import com.opensource.i2pradio.alarm.AlarmTags
import com.opensource.i2pradio.data.DirectoryCache
import com.opensource.i2pradio.data.LibraryException
import com.opensource.i2pradio.data.LibraryLockedException
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserOfflineCatalog
import com.opensource.i2pradio.recording.RecordingEngine
import com.opensource.i2pradio.recording.RecordingMove
import com.opensource.i2pradio.recording.ScheduleCopyMark
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.recording.ScheduledRecordingService
import com.opensource.i2pradio.recording.SealedRecordings
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.FirstLogos
import com.opensource.i2pradio.util.SecureImageLoader
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.LibraryFile.Kind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher

/** What the user is told once, after the login. */
internal enum class LibraryNotice {
    /** The file was missing, and a new library was made. */
    GONE,

    /** As above, and there is a copy that nobody can open. */
    GONE_WITH_COPY,

    /** The user has started a new one. */
    NEW
}

/**
 * The lock of the app and of its library. An encrypted library has a random key, and only the password, on this
 * phone, opens that key, or a finger or a recovery code if the user wants that. [KeyFile] holds it, [StartRules] says what is valid when the app starts, [Upgrade] takes
 * over what older versions have left.
 *
 * Trying or changing a password is slow and must not run on the main thread.
 */
internal object LibraryLock {
    private const val PREFERENCES = "DeutsiaRadioPrefs"
    /** There was a key file once. Without it the app must not open as if it was new. */
    private const val KEY_WAS_MADE = "lock_file_made"
    /** The settings of the old version still open the library, if the key file is gone. */
    private const val KEY_OLD_COUNTS = "old_lock_counts"
    /** Beside the room for the copy itself. */
    private const val SPARE_BYTES = 8L * 1024 * 1024

    private const val CLEARING_MILLIS = 3_000L

    /** Of a new password for an encrypted library. Those that are there stay valid. */
    const val MIN_LENGTH_ENCRYPTED = 8

    /** What the app knows about the lock while it runs. */
    private class State(
        /** Null before an upgrade, or if there is none that can be read. */
        val keys: KeyFile?,
        val isEncrypted: Boolean,
        val hasPassword: Boolean,
        /** The settings of the old version count. */
        val isUpgrade: Boolean = false,
        val trouble: LibraryTrouble? = null,
        /** They can't be read, and the plain library was opened without them. */
        val isOldUnreadable: Boolean = false
    ) {
        constructor(keys: KeyFile) : this(keys, keys.now.isEncrypted, keys.now.password != null)
    }

    /** Only changed while no file can be opened or replaced, see [RadioDatabase.withFile]. */
    @Volatile
    private var state: State? = null
        set(value) {
            field = value
            _hasFinger.value = value?.keys?.now?.finger != null
        }

    private val _hasFinger = MutableStateFlow(false)

    /** Whether a finger opens the encrypted library. */
    val hasFinger: StateFlow<Boolean> = _hasFinger.asStateFlow()

    /** The upgrade happened since the app was started. */
    @Volatile
    private var isJustUpgraded = false

    @Volatile
    private var cachedSlots: PasswordSlots? = null

    /** The Keystore has refused the right to try the password of a plain library, since the last start or login. */
    @Volatile
    private var isPasswordUseless = false

    /** For the tests: called with a name after every step that changes something on the disk. */
    @Volatile
    var afterStep: (String) -> Unit = {}

    private fun slots(app: Context): PasswordSlots = cachedSlots ?: PasswordSlots.of(app).also {
        it.makeRoom = { SecureImageLoader.invalidateCache() }
        cachedSlots = it
    }

    private fun libraryOf(app: Context) = app.getDatabasePath(RadioDatabase.NAME)
    private fun folderOf(app: Context) = File(app.noBackupFilesDir, "lock")
    private fun storeOf(app: Context) = KeyFileStore(folderOf(app))
    private fun recoveryFileOf(app: Context) = RecoveryFile(libraryOf(app))
    private fun preferences(app: Context) = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    // ===== The start =====

    /** Find out what is valid, and complete an interrupted change. Nothing opens the library before this has ended. */
    fun start(context: Context) {
        RadioDatabase.withFile { find(context.applicationContext) }
    }

    private fun ready(context: Context): State =
        state ?: RadioDatabase.withFile { state ?: find(context.applicationContext) }

    private fun rules(app: Context) = StartRules(
        libraryOf(app), storeOf(app),
        wasMade = preferences(app).getBoolean(KEY_WAS_MADE, false),
        oldCounts = preferences(app).getBoolean(KEY_OLD_COUNTS, false),
        hasOld = { LegacyLock.exists(app) },
        readOld = { LegacyLock.read(app) }
    )

    private fun find(app: Context): State {
        isPasswordUseless = false
        val found = try {
            bringBackLibrary(app)
            val pending = (storeOf(app).read() as? KeyFileStore.Found.Valid)?.keys?.next
            when (val start = rules(app).run()) {
                is Start.Open -> State(start.keys).also {
                    recoveryFollows(app, start.keys)
                    recordingKeyFollows(app, start.keys)
                }
                is Start.Locked -> State(start.keys).also {
                    recoveryFollows(app, start.keys)
                    // The app may have ended while the library got another key
                    recordingKeyFollows(app, start.keys, isNew = pending?.head != null && pending.head.contentEquals(start.keys.now.head))
                }
                is Start.Blocked -> blocked(app, start.trouble, start.keys)
                is Start.Upgrade -> beforeUpgrade(app, start.keys)
                Start.New -> begin(app)
            }
        } catch (e: IOException) {
            android.util.Log.e("LibraryLock", "The library can't be read: ${e.javaClass.simpleName}")
            blocked(app, LibraryTrouble.OTHER)
        }
        state = found
        hideTraces(app)
        LibraryMove.cleanUp(app, found.keys?.now?.takeIf { it.isEncrypted && found.trouble == null }?.head)
        return found
    }

    /**
     * The file beside the library says what [keys] says, unless it could belong to something else than them: a library that was put
     * back over a new one brings its own. As long as the lock has no head, only a login tells whose library it is, see [rememberHead].
     */
    private fun recoveryFollows(app: Context, keys: KeyFile) {
        val head = LibraryFile.headOf(libraryOf(app))
        val isOurs = if (keys.now.isEncrypted) keys.now.head != null && keys.now.head.contentEquals(head) else LibraryFile.kindOf(head) == Kind.PLAIN
        if (isOurs) recoveryFileOf(app).follow(keys.now)
    }

    private fun recordingKeyFollows(app: Context, keys: KeyFile, isNew: Boolean = false) =
        RecordingKeys.follow(app, if (keys.now.isEncrypted) keys.now.head ?: ByteArray(0) else null, isNew)

    /** The lists of the directories and the last station lie beside the library as plain text. They tell what was looked at and heard. */
    private fun hideTraces(app: Context) {
        if (state?.isEncrypted != true) return
        hideDates(app)
        DirectoryCache.of(app).clear()
        PreferencesHelper.hideCurrentStation(app)
        // This can be the main thread
        appScope.launch(Dispatchers.IO) {
            LibraryMove.deleteCaches(app)
            RadioBrowserOfflineCatalog.forgetIfLocked(app)
        }
    }

    /** The system notes when a file was changed. So these say when the app was left, as the library itself does, and not when a station was. */
    private fun hideDates(app: Context) {
        ScheduleCopyMark.get(app).hideDate()
        ScheduleCopyMark.ofAlarms(app).hideDate()
    }

    private fun blocked(app: Context, trouble: LibraryTrouble, keys: KeyFile? = null): State {
        val kind = kindOrNull(app)
        val isEncrypted = keys?.now?.isEncrypted == true || kind == null || kind == Kind.ENCRYPTED
        return State(keys, isEncrypted, isEncrypted || PreferencesHelper.isAppLockEnabled(app), trouble = trouble)
    }

    private fun kindOrNull(app: Context): Kind? = try { LibraryFile.kindOf(libraryOf(app)) } catch (e: IOException) { null }

    /** Neither encryption nor a password. If that can't be written, the next start tries again. */
    private fun begin(app: Context): State {
        val keys = KeyFile(1, LockState(isEncrypted = false, head = null, password = null))
        return if (store(app, keys)) State(keys) else State(null, isEncrypted = false, hasPassword = false)
    }

    private fun store(app: Context, keys: KeyFile): Boolean {
        if (!storeOf(app).write(keys)) return false
        mark(app, keys)
        return true
    }

    private fun mark(app: Context, keys: KeyFile) {
        preferences(app).edit()
            .putBoolean(KEY_WAS_MADE, true)
            .putBoolean(KEY_OLD_COUNTS, keys.old == OldLock.KEPT)
            .commit()
    }

    private fun change(app: Context, keys: KeyFile) {
        if (!store(app, keys)) {
            // The new file can be in its place all the same, if only the folder could not be synced. The next start goes by it, so it counts now.
            val found = (storeOf(app).read() as? KeyFileStore.Found.Valid)?.keys
            if (found == null || !found.toBytes().contentEquals(keys.toBytes())) throw RefusedException(Refusal.FAILED)
            mark(app, keys)
        }
        state = State(keys)
    }

    private fun beforeUpgrade(app: Context, keys: KeyFile?): State {
        val library = libraryOf(app)
        val old = try {
            if (keys == null) LegacyLock.finishConversion(app, library)
            LegacyLock.read(app)
        } catch (e: OldSettings.UnreadableException) {
            android.util.Log.e("LibraryLock", "The old settings can't be read: ${e.javaClass.simpleName}")
            // A plain library without a second file beside it is the valid one, whatever they say
            val isOpen = keys == null && isPlainAndAlone(app) && !PreferencesHelper.isAppLockEnabled(app)
            return if (isOpen) State(null, isEncrypted = false, hasPassword = false, isOldUnreadable = true) else blocked(app, LibraryTrouble.KEY_STORE, keys)
        }
        val kind = LibraryFile.kindOf(library)
        if (kind == Kind.ENCRYPTED && old.salt == null) return blocked(app, LibraryTrouble.MISMATCH, keys)
        if (old.passwordHash == null && kind != Kind.ENCRYPTED) {
            // Nobody could log in. This is all an upgrade is for most people.
            if (kind == Kind.MISSING) {
                Leftovers.of(library).firstOrNull { LibraryFile.kindOf(it) == Kind.PLAIN && Upgrade.isIntact(it) }?.let { Upgrade.adopt(it, library) }
            }
            return begin(app)
        }
        return State(keys, isEncrypted = old.isEncrypted || kind == Kind.ENCRYPTED, hasPassword = true, isUpgrade = true)
    }

    private fun isPlainAndAlone(app: Context) =
        kindOrNull(app) == Kind.PLAIN && !LibraryFile.converted(libraryOf(app)).exists()

    // ===== What the app asks =====

    /** Whether the library is encrypted. If nobody can tell, it counts as encrypted. */
    fun isEncrypted(context: Context): Boolean = ready(context).isEncrypted

    fun hasPassword(context: Context): Boolean = ready(context).hasPassword

    /** Why the library stays shut, whatever the password is. */
    val trouble: LibraryTrouble? get() = state?.trouble

    /** Whether somebody has to log in before the library can be opened. */
    fun isLocked(context: Context): Boolean = ready(context).isEncrypted && key == null

    /**
     * A copy of the key of the library, null for a plain one.
     * @throws LibraryLockedException [LibraryException]
     */
    fun keyFor(context: Context): ByteArray? {
        val state = ready(context)
        state.trouble?.let { throw LibraryException(it) }
        if (!state.isEncrypted) return null
        return synchronized(guard) { key?.copyOf() } ?: throw LibraryLockedException()
    }

    fun leftover(context: Context): LeftoverKey? = ready(context).keys?.now?.leftover

    fun forgetLeftover(context: Context, file: String) = RadioDatabase.withFile {
        val keys = ready(context).keys ?: return@withFile
        // If this can't be written, the key of a file that is gone stays. That does not matter.
        // While a change is announced, writing would forget it.
        if (keys.now.leftover?.file == file && keys.next == null) keys.following(now = keys.now.copy(leftover = null)).let { if (store(context, it)) state = State(it) }
    }

    @Volatile
    private var notice: LibraryNotice? = null

    fun takeNotice(): LibraryNotice? = notice.also { notice = null }

    // ===== Logging in =====

    /** Held for a moment while the key or what waits for the main thread changes. */
    private val guard = Any()

    /** Of the encrypted library, while somebody is logged in. */
    @Volatile
    private var key: ByteArray? = null

    /** How many libraries began in the place of another one since the app was started. */
    @Volatile
    var newLibraries = 0
        private set

    /** Raised whenever the app is locked. A login that began before does not count then. */
    private val generation = AtomicInteger()

    /** One password at a time. */
    private val unlocking = Any()

    private var pending: Unlocked? = null

    /** The password was right. Nothing is open until [publish]. */
    class Unlocked(
        val generation: Int,
        val proof: Proof,
        /** The encrypted library, open. */
        val database: RadioDatabase? = null,
        /** What the library has for the app, null if that could not be read. */
        val settings: Map<String, String>? = null,
        val notice: LibraryNotice? = null,
        /** The app still has the password of before, and nobody has entered it. */
        val asksForPassword: Boolean = false,
        private val password: CharArray? = null,
        val afterwards: () -> Unit = {}
    ) {
        /** It should be encrypted and is not. The user decides with [keepPlain] or [encryptAgain]. */
        val isUndecided get() = proof.isUndecided

        fun discard() {
            database?.close()
            proof.opened.wipe()
            password?.fill('\u0000')
        }
    }

    /**
     * Try the password, and open an encrypted library with it. If the user leaves the app meanwhile, an upgrade is still
     * completed, but nothing stays open, and [publish] refuses the result.
     *
     * @throws RefusedException
     * @throws LibraryException
     */
    fun unlock(context: Context, password: CharArray): Unlocked = synchronized(unlocking) {
        val app = context.applicationContext
        val began = generation.get()
        discard()
        isPasswordUseless = false
        val proof = try {
            prove(app, password)
        } catch (e: RefusedException) {
            isPasswordUseless = e.why == Refusal.KEY_STORE && !isEncrypted(app)
            throw e
        }
        open(app, proof, began, password)
    }

    private fun open(
        app: Context, proof: Proof, began: Int, password: CharArray, notice: LibraryNotice? = proof.notice, asksForPassword: Boolean = false
    ): Unlocked {
        val slot = proof.opened.slot
        val copy = if (slot != null && slots(app).isWeak(slot)) password.copyOf() else null
        fun unlocked(database: RadioDatabase?, notice: LibraryNotice?) =
            Unlocked(began, proof, database, database?.let(HiddenSettings::load), notice, asksForPassword, copy) {
                // The pictures can take a while, and must not hold up what is about the lock
                try { tidy(app, copy, proof) } finally { if (database != null) moveIn(app) }
            }
        // Also if the app was left meanwhile: then nothing is opened at all
        if (!proof.isEncrypted || generation.get() != began) return waiting(unlocked(null, notice))
        val unlocked = try {
            val isNew = LibraryFile.kindOf(libraryOf(app)) == Kind.MISSING
            val isLost = isNew && proof.keys?.now?.head != null
            if (isLost) RadioDatabase.withFile {
                // Before the file is made: one with another beginning would not fit
                change(app, proof.keys!!.following(now = proof.keys.now.copy(head = null)))
                newLibraries++
                AlarmTags.loosen(app)
                RecordingKeys.forgetPublic(app, isEncrypted = true)
                PreferencesHelper.clearCurrentStation(app)
            }
            val database = RadioDatabase.openWith(app, proof.opened.secret, mayMake = isNew)
            // Otherwise what is stored belongs to another library
            if (proof.keys != null) rememberHead(app)
            unlocked(database, notice ?: LibraryNotice.GONE.takeIf { isLost })
        } catch (e: Exception) {
            copy?.fill('\u0000')
            proof.opened.wipe()
            throw e
        }
        return waiting(unlocked)
    }

    /** It waits for [publish], unless the app was left since the login began. Then nobody would come for it, and it is worth nothing. */
    private fun waiting(unlocked: Unlocked): Unlocked = unlocked.also {
        val counts = synchronized(guard) { (generation.get() == it.generation).also { isValid -> if (isValid) pending = it } }
        if (!counts) it.discard()
    }

    private fun rememberHead(app: Context) = RadioDatabase.withFile {
        val keys = state?.keys ?: return@withFile
        val head = LibraryFile.headOf(libraryOf(app))
        // If this can't be written, the password tells again next time
        if (keys.now.isEncrypted && keys.now.head == null && head != null) {
            keys.following(now = keys.now.copy(head = head)).let { if (store(app, it)) state = State(it).also { _ -> recoveryFollows(app, it) } }
        }
    }

    /**
     * The end of a login. On the main thread, in one step with what the screen does then.
     * @return false if the app was left since the password was typed. It has to be typed again.
     */
    fun publish(context: Context, unlocked: Unlocked): Boolean {
        check(!unlocked.isUndecided)
        val isValid = synchronized(guard) {
            isWaiting(unlocked).also {
                if (it) {
                    pending = null
                    if (unlocked.database != null) key = unlocked.proof.opened.secret.copyOf()
                }
            }
        }
        if (!isValid) {
            discard()
            return false
        }
        unlocked.database?.let {
            HiddenSettings.take(unlocked.settings)
            RadioDatabase.publish(context.applicationContext, it)
            FirstLogos.known()
        }
        unlocked.notice?.let { notice = it }
        tidying = appScope.launch(Dispatchers.IO) { unlocked.afterwards() }
        return true
    }

    /** What is done after a login, so that nobody waits for it. */
    @Volatile
    var tidying: Job? = null
        private set

    /** The app can be left meanwhile, which closes the library. The next login goes on then. */
    private fun moveIn(app: Context) {
        val library = RadioDatabase.openOrNull() ?: return
        HiddenSettings.store(app)
        LibraryMove.moveIn(app, library) { RadioDatabase.isOpen(library) }
        UpdateReceiver.forget(app)
        RecordingMove.goOn(app, library)
        SealedRecordings.renew(app, library)
    }

    private fun tidy(app: Context, password: CharArray?, proof: Proof): Unit = try {
        val opened = proof.opened
        // Not in the process that did the upgrade: the new lock has to have worked once.
        // And only if this login came through it. If a new one could not be made, the old settings are all that opens the library.
        if (!isJustUpgraded && proof.keys != null && opened.slot != null) RadioDatabase.withFile {
            val keys = state?.keys
            val isOurs = keys?.now?.password?.key?.contentEquals(opened.slot.key) == true
            if (keys != null && isOurs && (keys.old == OldLock.KEPT || keys.old == OldLock.RETIRED) && keys.next == null) {
                // The new lock works, so nothing needs them any more, even if they can't be written. A finger waits for this.
                val fenced = retired(app, keys, keys.now.isEncrypted)
                if (fenced !== keys && store(app, fenced)) state = State(fenced)
            }
        }
        forgetOldLocks(app)
        // It was made when the memory was short, or on a weaker phone
        if (password != null) strengthen(app, password, opened)
        tidyFingers(app, isProven = opened.slot != null)
    } finally {
        password?.fill('\u0000')
        proof.opened.wipe()
    }

    private fun strengthen(app: Context, password: CharArray, opened: PasswordSlots.Opened) {
        val stronger = try {
            slots(app).create(password, opened.secret, opened.slot)
        } catch (e: RefusedException) {
            return
        }
        if (!slots(app).isWeak(stronger.slot!!)) RadioDatabase.withFile {
            val keys = state?.keys ?: return@withFile
            // The password may have been changed meanwhile
            if (keys.next == null && keys.now.password?.key?.contentEquals(opened.slot!!.key) == true) {
                keys.following(now = keys.now.copy(password = stronger.slot)).let { if (store(app, it)) state = State(it) }
            }
        }
        stronger.stretched.fill(0)
    }

    /** Make the old settings useless, if they still open anything. The old mark is stored after them, or they are fenced once more. */
    private fun fenced(app: Context, keys: KeyFile, encrypted: Boolean): KeyFile {
        if (keys.old != OldLock.KEPT && keys.old != OldLock.RETIRED && !(encrypted && OldSettings.exists(app, OldSettings.DATABASE))) return keys
        val mark = LegacyLock.fence(app, encrypted) ?: return keys
        afterStep("fenced")
        return keys.following(old = OldLock.FENCED, oldMark = mark)
    }

    /**
     * As [fenced], for a change after which the old settings are not right any more. If they could not be made useless, the
     * app itself no longer goes by them: they would open a plain library with the old password, and call the new one of an encrypted library wrong.
     */
    private fun retired(app: Context, keys: KeyFile, encrypted: Boolean): KeyFile = fenced(app, keys, encrypted).let {
        if (it.old == OldLock.KEPT) it.following(old = OldLock.RETIRED) else it
    }

    /** Whether [unlocked] can still be used: the app was not left since. */
    fun isWaiting(unlocked: Unlocked): Boolean = synchronized(guard) { pending === unlocked && unlocked.generation == generation.get() }

    /** Forget a login that nobody will [publish]. */
    fun discard() {
        synchronized(guard) { pending.also { pending = null } }?.discard()
    }

    /** The app is left. An encrypted library is closed, and a login that is under way does not count. */
    fun lock(context: Context) {
        generation.incrementAndGet()
        discard()
        if (!isEncrypted(context)) return
        forgetKey()
        HiddenSettings.lock(context.applicationContext)
        RadioDatabase.closeDatabase()
        hideDates(context.applicationContext)
        appScope.launch(Dispatchers.IO) { RadioBrowserOfflineCatalog.forgetIfLocked(context.applicationContext) }
        clearMemory()
    }

    private var clearing: Job? = null

    /** A typed password and what the screens have shown can't be wiped. They are only gone after Android has collected what nobody uses. */
    private fun clearMemory() {
        clearing?.cancel()
        clearing = appScope.launch(Dispatchers.IO) {
            // Soon, because Android may stop an app that was left after some seconds
            repeat(2) {
                delay(CLEARING_MILLIS)
                if (key == null) Runtime.getRuntime().gc()
            }
        }
    }

    /** For the tests: as if the process had ended here. */
    fun forgetEverything() {
        RadioDatabase.withFile {
            lock()
            isJustUpgraded = false
            notice = null
            state = null
        }
        HiddenSettings.forget()
        LibraryMove.forget()
    }

    private fun lock() {
        generation.incrementAndGet()
        discard()
        forgetKey()
        RadioDatabase.closeDatabase()
        RadioDatabase.forgetTrouble()
    }

    private fun forgetKey() = synchronized(guard) {
        key?.fill(0)
        key = null
    }

    /** @throws RefusedException [LibraryException] */
    private fun prove(app: Context, password: CharArray): Proof {
        val state = ready(app)
        state.trouble?.let { throw LibraryException(it) }
        if (state.isUpgrade) {
            val old = try {
                LegacyLock.readPatiently(app)
            } catch (e: OldSettings.UnreadableException) {
                throw RefusedException(Refusal.KEY_STORE, e)
            }
            return upgrade(app, state.keys, old, password)
        }
        val keys = state.keys ?: throw RefusedException(Refusal.FAILED)
        val slot = keys.now.password ?: throw RefusedException(Refusal.WRONG_PASSWORD)
        val opened = try {
            slots(app).open(slot, password)
        } catch (e: RefusedException) {
            if (e.why == Refusal.KEY_STORE) return proveWithKeptOld(app, keys, password) ?: throw e
            val old = if (e.why == Refusal.WRONG_PASSWORD) changedOld(app, keys) else null
            return upgrade(app, keys, old ?: throw e, password)
        }
        if (!keys.now.isEncrypted || LibraryFile.kindOf(libraryOf(app)) != Kind.PLAIN) return Proof(keys, opened, keys.now.isEncrypted)
        val fresh = slots(app).rewrap(opened, newSecret())
        opened.wipe()
        return Proof(keys.following(now = LockState(false, null, fresh.slot)), fresh, isEncrypted = false, isUndecided = true)
    }

    /**
     * The phone has lost the key of the new lock before that has worked once in a later process. This is what the old settings were
     * kept for: they still open the library, and a new lock is made.
     * @return null if they don't help
     * @throws RefusedException if they say that the password is wrong
     */
    private fun proveWithKeptOld(app: Context, keys: KeyFile, password: CharArray): Proof? {
        if (keys.old != OldLock.KEPT || keys.next != null) return null
        // The app can have been ended after they were made useless and before that was stored. An old version can have changed them too.
        var isUnchanged = false
        return try {
            val old = LegacyLock.readPatiently(app)
            isUnchanged = old.mark.contentEquals(keys.oldMark)
            // Without the file there is nothing that they could open
            if (keys.now.isEncrypted && (old.salt == null || LibraryFile.kindOf(libraryOf(app)) == Kind.MISSING)) return null
            // Whether it is encrypted was settled by the upgrade
            upgrade(app, keys, OldValues(keys.now.isEncrypted, old.salt, old.passwordHash, old.mark), password)
        } catch (e: RefusedException) {
            // Otherwise a slip of the finger would look like a lost library
            if (e.why == Refusal.WRONG_PASSWORD && isUnchanged) throw e
            null
        } catch (e: Exception) {
            android.util.Log.w("LibraryLock", "The old settings don't help: ${e.javaClass.simpleName}")
            null
        }
    }

    /** What an old version has changed since the upgrade, if somebody has gone back to one. */
    private fun changedOld(app: Context, keys: KeyFile): OldValues? = try {
        if (keys.old == OldLock.NONE || keys.old == OldLock.RETIRED) null else LegacyLock.read(app).takeUnless { it.mark.contentEquals(keys.oldMark) }
    } catch (e: OldSettings.UnreadableException) {
        null
    }

    private fun upgrade(app: Context, before: KeyFile?, old: OldValues, password: CharArray): Proof = RadioDatabase.withFile {
        val proof = try {
            Upgrade(libraryOf(app), slots(app), old, before).prove(password)
        } catch (e: IOException) {
            throw RefusedException(Refusal.FAILED, e)
        }
        if (proof.keys == null || proof.isUndecided) return@withFile proof
        if (works(app, proof)) {
            state = State(proof.keys)
            isJustUpgraded = true
            afterStep("upgraded")
            return@withFile proof
        }
        // The library is opened all the same, and the next login tries again. What was stored may not open, and must not count.
        if (before == null) storeOf(app).remove()
        else if ((storeOf(app).read() as? KeyFileStore.Found.Valid)?.keys?.sequence != before.sequence) storeOf(app).write(before)
        if (!proof.canDoWithout(old)) throw RefusedException(Refusal.FAILED)
        Proof(null, proof.opened, proof.isEncrypted, proof.notice)
    }

    /** Store the new lock, read it again and open it. */
    private fun works(app: Context, proof: Proof): Boolean = try {
        storeOf(app).write(proof.keys!!) &&
            (storeOf(app).read() as? KeyFileStore.Found.Valid)?.keys?.now?.password
                ?.let { slots(app).unwrap(it, proof.opened.stretched).contentEquals(proof.opened.secret) } == true &&
            store(app, proof.keys)
    } catch (e: RefusedException) {
        false
    }

    // ===== A library that is not encrypted any more =====

    /** The user leaves it as it is. @return what can be published */
    fun keepPlain(context: Context, unlocked: Unlocked): Unlocked = synchronized(unlocking) {
        val proof = decided(context.applicationContext, unlocked)
        waiting(Unlocked(unlocked.generation, proof, afterwards = { proof.opened.wipe() }))
    }

    /** The user wants it encrypted, with the same password. @param onConverted see [setEncrypted] */
    fun encryptAgain(context: Context, unlocked: Unlocked, onConverted: () -> Unit) = synchronized(unlocking) {
        val app = context.applicationContext
        refuseWhileRecording()
        convert(app, decided(app, unlocked), encrypt = true, newPassword = null, onConverted = onConverted)
    }

    private fun decided(app: Context, unlocked: Unlocked): Proof {
        synchronized(guard) {
            // Otherwise the app was left, and what the password has opened is gone
            if (!isWaiting(unlocked)) throw RefusedException(Refusal.FAILED)
            pending = null
        }
        RadioDatabase.withFile {
            if (state?.isUpgrade == true) isJustUpgraded = true
            change(app, unlocked.proof.keys ?: throw RefusedException(Refusal.KEY_STORE))
            recoveryFollows(app, unlocked.proof.keys)
        }
        return Proof(unlocked.proof.keys, unlocked.proof.opened, isEncrypted = false)
    }

    // ===== Changes =====

    // Whoever calls these wipes the passwords afterwards. Nothing here keeps them.

    /** A change ends the process, and a new library has other keys. @throws RefusedException */
    internal fun refuseWhileRecording() {
        if (RecordingEngine.isRunning || ScheduledRecordingService.running.value.isNotEmpty()) throw RefusedException(Refusal.RECORDING)
        if (RecordingMove.isRunning) throw RefusedException(Refusal.MOVING)
    }

    /**
     * What an old version has stored about its lock can't be read, and nothing depends on it: the library is plain, and the app
     * opens without a password. Only the user may decide that it does not count any more, see [setPassword].
     */
    fun canForgetOld(context: Context): Boolean = ready(context).isOldUnreadable && isPlainAndAlone(context)

    /**
     * The first password. The library stays plain.
     * @param forgetsOld the user has agreed that what [canForgetOld] says does not count any more. It stays on the disk.
     * @throws RefusedException
     */
    fun setPassword(context: Context, password: CharArray, forgetsOld: Boolean = false) {
        val app = context.applicationContext
        // What kept it from being written may be over
        if (ready(app).keys == null) start(app)
        for (pause in listOf(100L, 500L, 1500L)) if (canForgetOld(app)) {
            Thread.sleep(pause)
            start(app)
        }
        if (forgetsOld) RadioDatabase.withFile { if (canForgetOld(app)) state = begin(app) }
        val keys = ready(app).keys ?: throw RefusedException(if (LegacyLock.exists(app)) Refusal.KEY_STORE else Refusal.FAILED)
        check(keys.now.password == null) { "There is a password already" }
        val opened = slots(app).create(password, newSecret())
        try {
            RadioDatabase.withFile { change(app, keys.following(now = keys.now.copy(password = opened.slot))) }
        } finally {
            opened.wipe()
        }
    }

    /**
     * An encrypted library gets a new key too, so what opened the old one opens nothing any more.
     * @param code see [setEncrypted]. Without a new one, there is none afterwards.
     * @param onProven see [setEncrypted]
     * @param onConverted see [setEncrypted]. Not called for a plain library.
     * @throws RefusedException [LibraryException]
     */
    fun changePassword(
        context: Context, password: CharArray, newPassword: CharArray, code: String? = null, onProven: () -> Unit = {}, onConverted: () -> Unit
    ) = synchronized(unlocking) {
        val app = context.applicationContext
        if (isEncrypted(app)) refuseWhileRecording()
        val proof = proveForChange(app, password)
        if (proof.isEncrypted) {
            onProven()
            return@synchronized convert(app, proof, encrypt = true, newPassword, code, onConverted = onConverted)
        }
        try {
            val opened = slots(app).create(newPassword, newSecret(), proof.opened.slot)
            opened.wipe()
            RadioDatabase.withFile {
                change(app, retired(app, state!!.keys!!, false).run { following(now = now.copy(password = opened.slot)) })
            }
        } finally {
            proof.opened.wipe()
        }
    }

    /**
     * Encrypt the library, or decrypt it.
     * @param newPassword the app has it from then on. Encryption needs one if [password] is shorter than [MIN_LENGTH_ENCRYPTED].
     * @param code the recovery code of the encrypted library, which the user has seen already. It only counts if this succeeds.
     * @param onProven the password was right, and the conversion begins
     * @param onConverted runs before anything can open the library again. Should end the process,
     *   because screens still hold the old one.
     * @throws RefusedException [LibraryException]
     */
    fun setEncrypted(
        context: Context, password: CharArray, encrypt: Boolean, newPassword: CharArray? = null, code: String? = null, onProven: () -> Unit = {},
        onConverted: () -> Unit
    ) = synchronized(unlocking) {
        val app = context.applicationContext
        if (encrypt && (newPassword ?: password).size < MIN_LENGTH_ENCRYPTED) throw RefusedException(Refusal.TOO_SHORT)
        refuseWhileRecording()
        val proof = proveForChange(app, password)
        check(proof.isEncrypted != encrypt) { "Nothing to change" }
        onProven()
        convert(app, proof, encrypt, newPassword, code, onConverted = onConverted)
    }

    private fun proveForChange(app: Context, password: CharArray): Proof = prove(app, password).also {
        // Nothing can be changed without a lock that works, or before the user has decided at the login
        if (it.keys == null) throw RefusedException(Refusal.KEY_STORE)
        if (it.isUndecided) throw RefusedException(Refusal.FAILED)
    }

    /**
     * The file, its key and the password must always fit together, or nobody can open the library again. So the
     * converted copy is written beside it first. One write to the key file then announces it, and [StartRules.settle]
     * puts it in its place, at the next start if this process dies. Until that write nothing has changed.
     */
    private fun convert(
        app: Context, proof: Proof, encrypt: Boolean, newPassword: CharArray?, code: String? = null, news: RecoveryNews? = null, onConverted: () -> Unit
    ) {
        val library = libraryOf(app)
        var opened: PasswordSlots.Opened? = null
        // Before the library is closed, because it takes long
        val recordingKeys = if (encrypt) RecordingKeys.newPair() else null
        // What waits would be lost with this process
        HiddenSettings.store(app)
        try {
            opened = if (newPassword == null) slots(app).rewrap(proof.opened, newSecret())
            else slots(app).create(newPassword, newSecret(), proof.opened.slot)
            RadioDatabase.whileClosed {
                // Once more: a scheduled one can begin at any time
                refuseWhileRecording()
                beforeChange(app, library, proof, encrypt)
                try {
                    prepare(app, library, proof, encrypt, opened, code, news, recordingKeys)
                    afterStep("announced")
                    if (!settle(app)) throw RefusedException(Refusal.FAILED)
                } catch (e: Exception) {
                    // It is still encrypted, and nothing of it may lie beside it
                    if (!encrypt && state?.isEncrypted == true && trouble == null) quietly { withLibrary(app, library, proof.opened.secret) { LibraryMove.takeBack(app, it) } }
                    throw e
                }
                afterStep("key file settled")
                if (encrypt) recordingKeyFollows(app, state!!.keys!!, isNew = true)
                afterStep("settled")
                recoveryFollows(app, state!!.keys!!)
                afterStep("recovery")
                quietly {
                    withLibrary(app, library, opened.secret.takeIf { encrypt }) {
                        if (!encrypt) return@withLibrary LibraryMove.finishOut(app, it)
                        LibraryMove.moveIn(app, it)
                        // Otherwise names and numbers of stations would stay beside it until the first login
                        runBlocking { ScheduleRepository.hideStations(app, it) }
                    }
                }
                sweepFingers()
                forgetKey()
                onConverted()
            }
        } finally {
            opened?.wipe()
            proof.opened.wipe()
        }
    }

    /** What belongs to an encrypted library goes back beside it. In a plain one, an interrupted change can have left rows that would count then. */
    private fun beforeChange(app: Context, library: File, proof: Proof, encrypt: Boolean) {
        if (encrypt && proof.isEncrypted) return
        LibraryMove.forgetMark(app)
        try {
            if (encrypt) withLibrary(app, library, null) { LibraryMove.finishOut(app, it) }
            else withLibrary(app, library, proof.opened.secret) { LibraryMove.moveOut(app, it) }
        } catch (e: Exception) {
            android.util.Log.e("LibraryLock", "The library can't be prepared: ${e.javaClass.simpleName}")
            throw e as? RefusedException ?: RefusedException(Refusal.FAILED, e)
        }
    }

    /** For the change alone. Nobody else may take the library for open meanwhile. */
    private fun withLibrary(app: Context, library: File, key: ByteArray?, work: (RadioDatabase) -> Unit) {
        if (!RadioDatabase.awaitRelease(library)) throw IOException("The library is still in use")
        val expected = if (key == null) Kind.PLAIN else Kind.ENCRYPTED
        if (LibraryFile.kindOf(library) != expected) throw IOException("It is not the library of this key")
        val database = RadioDatabase.openOther(app, library.name, key)
        try { work(database) } finally { database.close() }
        if (!RadioDatabase.awaitRelease(library)) throw IOException("The library is still in use")
    }

    /** The change has succeeded, or failed for another reason. What is left is done at the next start or login. */
    private fun quietly(work: () -> Unit) = try {
        work()
    } catch (e: Exception) {
        android.util.Log.w("LibraryLock", "Something is left for later: ${e.javaClass.simpleName}")
    }

    private fun prepare(
        app: Context, library: File, proof: Proof, encrypt: Boolean, opened: PasswordSlots.Opened, code: String?, news: RecoveryNews?,
        recordingKeys: RecordingKeys.Pair?
    ) {
        try {
            if (!RadioDatabase.awaitRelease(library)) throw IOException("The library is still in use")
            val keys = state!!.keys!!
            val from = proof.opened.secret.takeIf { proof.isEncrypted }
            val leftover = keys.now.leftover?.let {
                if (encrypt) Leftovers.rewrap(library, it, proof.opened.secret, opened.secret)
                else null.also { _ -> Leftovers.decrypt(library, it, proof.opened.secret) }
            }
            var hasNewKey = false
            val converted = writeCopy(library, from, opened.secret.takeIf { encrypt }) {
                // One that was never opened since an old version has no place for it. The login makes one then.
                if (!LibraryFile.hasHidden(it)) return@writeCopy
                RecordingKeys.change(it, recordingKeys)
                hasNewKey = recordingKeys != null
            }
            if (hasNewKey) {
                RecordingKeys.prepare(app, LibraryFile.headOf(converted)!!, recordingKeys!!)
                afterStep("key prepared")
            } else if (encrypt) RecordingKeys.makeFolder(app)
            val recovery = code?.takeIf { encrypt }?.let { Recovery.close(it, opened.secret) }
            val next = LockState(
                encrypt, LibraryFile.headOf(converted).takeIf { encrypt }, opened.slot, leftover, recovery, 
                // What the user has not been told yet is still true
                news ?: recovery?.let { newsOf(keys, it) } ?: keys.now.news.takeIf { encrypt },
                // Whatever it opened was the old key
                finger = null, offersFinger = encrypt && hadFinger(app, keys.now)
            )
            if (!store(app, retired(app, keys, encrypt).following(next = next))) throw IOException("The key file can't be written")
        } catch (e: Exception) {
            android.util.Log.e("LibraryLock", "The library can't be converted: ${e.javaClass.simpleName}")
            LibraryFile.deleteWithJournals(LibraryFile.unfinished(library))
            takeBack(app, library)
            throw e as? RefusedException ?: RefusedException(Refusal.FAILED, e)
        }
    }

    /** A copy that was announced after all may only go when it no longer is. */
    private fun takeBack(app: Context, library: File) {
        val keys = (storeOf(app).read() as? KeyFileStore.Found.Valid)?.keys
        if (keys == null || keys.next != null && !store(app, keys.following())) {
            state = blocked(app, LibraryTrouble.OTHER, keys)
        } else {
            LibraryFile.deleteWithJournals(LibraryFile.converted(library))
            state = State(if (keys.next == null) keys else keys.following())
            recordingKeyFollows(app, keys)
        }
    }

    private fun writeCopy(library: File, from: ByteArray?, to: ByteArray?, change: (SupportSQLiteDatabase) -> Unit): File {
        val needed = 2 * library.length() + SPARE_BYTES
        if (library.parentFile!!.usableSpace < needed) throw IOException("Less than $needed bytes are free")
        val unfinished = LibraryFile.unfinished(library)
        val converted = LibraryFile.converted(library)
        LibraryFile.deleteWithJournals(unfinished)
        LibraryFile.deleteWithJournals(converted)
        CipherFile.copy(library, from, unfinished, to, change)
        afterStep("copied")
        if (!unfinished.renameTo(converted)) throw IOException("The copy can't be renamed")
        syncFolder(library.parentFile!!)
        afterStep("named")
        return converted
    }

    /** @return whether the new library is valid now. If not the old one is, or nothing may be opened. */
    private fun settle(app: Context): Boolean {
        val keys = (storeOf(app).read() as? KeyFileStore.Found.Valid)?.keys
        val settled = if (keys?.next == null) null else rules(app).settle(keys)
        state = when (settled) {
            is StartRules.Settled.Done -> State(settled.keys)
            is StartRules.Settled.Kept -> State(settled.keys).also { recordingKeyFollows(app, settled.keys) }
            is StartRules.Settled.Unknown -> blocked(app, settled.trouble, keys)
            null -> blocked(app, LibraryTrouble.OTHER, keys)
        }
        hideTraces(app)
        return settled is StartRules.Settled.Done
    }

    // ===== The recovery code =====

    private fun newsOf(before: KeyFile, new: RecoverySlot) =
        RecoveryNews(if (before.now.recovery == null) RecoveryNews.What.MADE else RecoveryNews.What.REPLACED, new.made)

    /** When the code that works now was made. Null if there is none. */
    fun recoveryMade(context: Context): Long? = ready(context).keys?.now?.recovery?.made

    /** @throws RefusedException [LibraryException] if [password] is not the one of the app */
    fun verify(context: Context, password: CharArray): Unit = synchronized(unlocking) { proveForChange(context.applicationContext, password).opened.wipe() }

    /** A code that the user has not confirmed yet. It opens nothing before [confirmCode]. */
    class NewCode(val text: String, val slot: RecoverySlot, val head: ByteArray)

    /** @throws RefusedException [LibraryException] */
    fun newCode(context: Context, password: CharArray): NewCode = synchronized(unlocking) {
        val app = context.applicationContext
        val proof = proveForChange(app, password)
        try {
            check(proof.isEncrypted) { "Only an encrypted library needs a code" }
            val head = state!!.keys!!.now.head ?: throw RefusedException(Refusal.FAILED)
            val text = Recovery.newCode()
            NewCode(text, Recovery.close(text, proof.opened.secret), head)
        } finally {
            proof.opened.wipe()
        }
    }

    /** From now on [code] opens the library, and one that was made before does not. @throws RefusedException */
    fun confirmCode(context: Context, code: NewCode) = RadioDatabase.withFile {
        val app = context.applicationContext
        val keys = ready(app).keys
        // The password was changed since, or the library was replaced
        if (keys == null || trouble != null || keys.next != null || !code.head.contentEquals(keys.now.head)) throw RefusedException(Refusal.FAILED)
        changeRecovery(app, keys.following(now = keys.now.copy(recovery = code.slot, news = newsOf(keys, code.slot))))
    }

    /** What the user was not told about the code is still told: whoever has made it could have copied the files. @throws RefusedException [LibraryException] */
    fun removeCode(context: Context, password: CharArray) = synchronized(unlocking) {
        val app = context.applicationContext
        verify(app, password)
        RadioDatabase.withFile {
            val keys = state!!.keys!!
            changeRecovery(app, keys.following(now = keys.now.copy(recovery = null)))
        }
    }

    /** The key file first, because it counts. The other one follows, at the next start if the app dies in between. */
    private fun changeRecovery(app: Context, keys: KeyFile) {
        change(app, keys)
        afterStep("stored")
        recoveryFollows(app, keys)
        afterStep("recovery")
    }

    fun news(context: Context): RecoveryNews? = ready(context).keys?.now?.news

    /** The user knows of [news]. If that can't be written, the next login says it again. */
    fun forgetNews(context: Context, news: RecoveryNews) = RadioDatabase.withFile {
        val keys = ready(context).keys ?: return@withFile
        if (keys.now.news?.at == news.at && keys.next == null) keys.following(now = keys.now.copy(news = null)).let { if (store(context, it)) state = State(it) }
    }

    /**
     * What a code would open now. If the lock works, its own slot counts, and otherwise the file beside the library, as long as
     * that was made for the library that is there.
     */
    private fun recoverable(app: Context): RecoverySlot? {
        val state = ready(app)
        val head = try { LibraryFile.headOf(libraryOf(app)) } catch (e: IOException) { null }
        if (LibraryFile.kindOf(head) != Kind.ENCRYPTED || state.keys?.next != null) return null
        if (state.trouble == null && !state.isUpgrade) {
            val now = state.keys?.now ?: return null
            // Without a head the lock has never opened a library. This one can have been put back, with its own file.
            return if (now.isEncrypted && now.head == null) recoveryFileOf(app).read(head) else now.takeIf { head.contentEquals(it.head) }?.recovery
        }
        // Nothing else that is wrong has to do with the lock, and what a newer version has written stays
        val isLockLost = state.isUpgrade || state.trouble in setOf(LibraryTrouble.LOCK_LOST, LibraryTrouble.MISMATCH, LibraryTrouble.KEY_STORE)
        return if (isLockLost) recoveryFileOf(app).read(head) else null
    }

    /** Whether there is a code that opens the library, for a login without the password. */
    fun offersRecovery(context: Context): Boolean = recoverable(context.applicationContext) != null

    /**
     * Without the password: the library gets a new key and [newPassword], and [code] opens nothing any more. If the lock itself is
     * lost, a new one is made first. Until then nothing has changed, and from then on the new password counts, whatever happens.
     *
     * @param code as [Recovery.clean] returns it
     * @param onConverted see [setEncrypted]
     * @throws RefusedException [LibraryException]
     */
    fun recover(context: Context, code: String, newPassword: CharArray, onConverted: () -> Unit) = synchronized(unlocking) {
        val app = context.applicationContext
        if (newPassword.size < MIN_LENGTH_ENCRYPTED) throw RefusedException(Refusal.TOO_SHORT)
        refuseWhileRecording()
        val slot = recoverable(app) ?: throw RefusedException(Refusal.WRONG_CODE)
        val secret = Recovery.open(slot, code)
        val library = libraryOf(app)
        try {
            discard()
            val isRight = try { CipherFile.opens(library, secret, mayRollBack = true) } catch (e: Exception) { throw RefusedException(Refusal.FAILED, e) }
            if (!isRight) throw LibraryException(LibraryTrouble.MISMATCH)
            val news = RecoveryNews(RecoveryNews.What.USED, System.currentTimeMillis())
            val hadLock = state!!.run { trouble == null && !isUpgrade }
            if (!hadLock) {
                val opened = slots(app).create(newPassword, secret, state!!.keys?.now?.password)
                opened.stretched.fill(0)
                RadioDatabase.withFile {
                    change(app, KeyFile((state!!.keys?.sequence ?: 0) + 1, LockState(true, LibraryFile.headOf(library), opened.slot, news = news)))
                    afterStep("restored")
                }
                RadioDatabase.forgetTrouble()
            }
            val keys = state!!.keys!!
            val proof = Proof(keys, PasswordSlots.Opened(keys.now.password, secret, ByteArray(0)), isEncrypted = true)
            try {
                convert(app, proof, encrypt = true, newPassword, news = news, onConverted = onConverted)
            } catch (e: RefusedException) {
                if (hadLock) throw e
                // The new password is valid already. Only the key is still the old one, until the password is changed.
                android.util.Log.w("LibraryLock", "The library keeps its key: ${e.javaClass.simpleName}")
                RadioDatabase.withFile { recoveryFollows(app, state!!.keys ?: throw e) }
                onConverted()
            }
        } finally {
            secret.fill(0)
        }
    }

    // ===== A finger =====

    /** Others only in the tests. */
    @Volatile
    var fingers: FingerKeys = PhoneFingers

    /** Of a [NewFinger] that is not stored yet. */
    @Volatile
    private var newAlias: String? = null

    private fun hadFinger(app: Context, now: LockState) =
        if (now.isEncrypted) now.finger != null || now.offersFinger else PreferencesHelper.isAppLockEnabled(app) && PreferencesHelper.isBiometricEnabled(app)

    /** The old settings still open the library, and only a login with the password in a later process than the upgrade ends that. See [tidy]. */
    private fun isPasswordDue(state: State) = state.keys?.old == OldLock.KEPT && !isJustUpgraded

    /** What a finger opens now. Null as well if only the password can tell what the library is, or if that has to come first. */
    private fun fingerSlot(app: Context): FingerSlot? = usableSlot(app)?.takeUnless { isPasswordDue(ready(app)) }

    private fun usableSlot(app: Context): FingerSlot? {
        val state = ready(app)
        if (state.trouble != null || state.isUpgrade || state.keys?.next != null) return null
        val head = try { LibraryFile.headOf(libraryOf(app)) } catch (e: IOException) { null }
        return state.keys?.now?.takeIf { it.isEncrypted && it.head != null && it.head.contentEquals(head) }?.finger
    }

    fun asksFinger(context: Context): Boolean = fingerSlot(context.applicationContext) != null

    /** Whether the password has to be entered once before a finger opens the library, so that nobody misses the question. */
    fun wantsPasswordFirst(context: Context): Boolean = context.applicationContext.let { usableSlot(it) != null && isPasswordDue(ready(it)) }

    /** For the question of the login. Not on the main thread. Null if there is nothing to ask. */
    fun fingerKey(context: Context): FingerKey? = fingerSlot(context.applicationContext)?.let { fingers.look(it) }

    /** What [unlock] needs to know if the app was left since the finger was asked for. */
    val moment: Int get() = generation.get()

    /**
     * As with a password, but with [cipher] of a [FingerKey], after the finger was recognized.
     * @param since [moment] of that
     * @throws RefusedException [LibraryException]
     */
    fun unlock(context: Context, cipher: Cipher, since: Int): Unlocked = synchronized(unlocking) {
        val app = context.applicationContext
        discard()
        val slot = fingerSlot(app) ?: throw RefusedException(Refusal.FINGER)
        val secret = slot.open(cipher)
        // Without a slot of the password: this login proves nothing about that
        open(app, Proof(state!!.keys, PasswordSlots.Opened(null, secret, ByteArray(0)), isEncrypted = true), since, CharArray(0))
    }

    /** A key that waits for the finger. It opens nothing before [confirmFinger]. Whoever has it must give it to that or to [discardFinger]. */
    class NewFinger(val alias: String, val cipher: Cipher, val secret: ByteArray, val head: ByteArray)

    /** @throws RefusedException [LibraryException] if [password] is not the one of the app */
    fun newFinger(context: Context, password: CharArray): NewFinger = synchronized(unlocking) {
        val app = context.applicationContext
        val proof = proveForChange(app, password)
        val alias = FingerKeys.PREFIX + newSecret().copyOf(8).toHex()
        try {
            check(proof.isEncrypted) { "Only an encrypted library needs a key for a finger" }
            val head = state!!.keys!!.now.head ?: throw RefusedException(Refusal.FAILED)
            newAlias = alias
            val cipher = try { fingers.make(alias) } catch (e: Exception) { throw RefusedException(Refusal.FINGER, e) }
            afterStep("made")
            NewFinger(alias, cipher, proof.opened.secret.copyOf(), head)
        } catch (e: RefusedException) {
            forgetFinger(alias)
            throw e
        } finally {
            proof.opened.wipe()
        }
    }

    /** From now on a finger opens the library. @param cipher that of [new], after the finger was recognized. @throws RefusedException */
    fun confirmFinger(context: Context, new: NewFinger, cipher: Cipher) {
        val app = context.applicationContext
        var isStored = false
        var before: FingerSlot? = null
        try {
            val slot = FingerSlot.close(new.alias, cipher, new.secret)
            RadioDatabase.withFile {
                val keys = ready(app).keys
                // The password was changed since, or the library was replaced
                if (keys == null || trouble != null || keys.next != null || !new.head.contentEquals(keys.now.head)) throw RefusedException(Refusal.FAILED)
                before = keys.now.finger
                change(app, keys.following(now = keys.now.copy(finger = slot, offersFinger = false)))
                isStored = true
            }
            afterStep("stored")
        } finally {
            if (isStored) newAlias = null
            new.secret.fill(0)
            if (!isStored) forgetFinger(new.alias)
        }
        before?.let {
            forgetFinger(it.alias)
            afterStep("deleted")
        }
    }

    /** The finger was not recognized, or the user has thought better of it. */
    fun discardFinger(new: NewFinger) {
        new.secret.fill(0)
        forgetFinger(new.alias)
    }

    /** If that does not work, the next login does it. */
    private fun forgetFinger(alias: String) {
        try {
            fingers.delete(alias)
            if (newAlias == alias) newAlias = null
        } catch (e: Exception) {
            android.util.Log.w("LibraryLock", "The key $alias stays for now: ${e.javaClass.simpleName}")
        }
    }

    /** No finger opens the library any more. First the slot goes, then its key. @throws RefusedException if neither could go, or a change is not settled */
    fun removeFinger(context: Context): Unit = RadioDatabase.withFile {
        val app = context.applicationContext
        val keys = ready(app).keys ?: return@withFile
        val slot = keys.now.finger ?: return@withFile
        // The new key of a change that is not settled is only in there. The next start completes it, which ends the finger too.
        if (trouble != null || keys.next != null) throw RefusedException(Refusal.FAILED)
        val without = keys.following(now = keys.now.copy(finger = null, offersFinger = false))
        try {
            change(app, without)
            afterStep("stored")
        } catch (e: RefusedException) {
            // Without its key the slot is worth nothing. A login with the password takes it away.
            try { fingers.delete(slot.alias) } catch (e: Exception) { throw RefusedException(Refusal.FAILED, e) }
            state = State(without)
        }
        forgetFinger(slot.alias)
        afterStep("deleted")
    }

    /** @param isProven the password was right, so the Keystore answers, and what it says about the finger counts */
    private fun tidyFingers(app: Context, isProven: Boolean) {
        val slot = state?.keys?.now?.finger
        if (isProven && slot != null && fingers.look(slot) is FingerKey.Gone) RadioDatabase.withFile {
            val keys = state?.keys
            // It may have been turned on again meanwhile
            if (keys != null && keys.next == null && keys.now.finger?.alias == slot.alias) {
                keys.following(now = keys.now.copy(finger = null)).let { if (store(app, it)) state = State(it) }
            }
        }
        sweepFingers()
    }

    /** The keys that belong to nothing: the app was ended before one was stored, or after its slot was gone. */
    private fun sweepFingers() {
        try {
            val all = fingers.aliases()
            // In this order: it is stored before it stops being new
            val new = newAlias
            val used = state?.keys?.now?.finger?.alias
            all.filter { it != new && it != used }.forEach(fingers::delete)
        } catch (e: Exception) {
            android.util.Log.w("LibraryLock", "Old keys of fingers stay for now: ${e.javaClass.simpleName}")
        }
    }

    /** Whether to ask the user if a finger should open the app again. */
    fun offersFinger(context: Context): Boolean = ready(context).keys?.now?.run { offersFinger && finger == null } == true

    /** The user has answered. If that can't be written, the next login asks again. */
    fun forgetOffer(context: Context) = RadioDatabase.withFile {
        val keys = ready(context).keys ?: return@withFile
        if (keys.now.offersFinger && keys.next == null) keys.following(now = keys.now.copy(offersFinger = false)).let { if (store(context, it)) state = State(it) }
    }

    // ===== When nothing opens the library =====

    /** Whether the new library will be encrypted too, which needs a password. */
    fun needsPasswordForNew(context: Context): Boolean = isEncrypted(context)

    /** Whether a new library leaves the app its password: it is plain, and only the library itself is the problem. */
    fun keepsPassword(context: Context): Boolean = ready(context).run { !isEncrypted && keys?.now?.password != null }

    /**
     * Begin with an empty library. Everything that belongs to the old one is moved into a folder of its own, so that
     * a later version, or somebody with the means, can still open it.
     *
     * @param password for an encrypted one, null for a plain one
     * @throws RefusedException
     */
    fun startNew(context: Context, password: CharArray?): Unlocked = synchronized(unlocking) {
        val app = context.applicationContext
        val began = generation.get()
        discard()
        require(password != null || !needsPasswordForNew(app)) { "An encrypted library needs a password" }
        refuseWhileRecording()
        val secret = newSecret()
        val opened = password?.let { slots(app).create(it, secret, state?.keys?.now?.password) }
            ?: PasswordSlots.Opened(null, secret, ByteArray(0))
        val keepsPassword = password == null && keepsPassword(app)
        val keys = state!!.keys.let { old ->
            if (keepsPassword) old!!.following(now = LockState(false, null, old.now.password))
            else KeyFile((old?.sequence ?: 0) + 1, LockState(password != null, null, opened.slot))
        }
        HiddenSettings.store(app)
        RadioDatabase.withFile {
            RadioDatabase.closeDatabase()
            if (!RadioDatabase.awaitRelease(libraryOf(app))) throw RefusedException(Refusal.FAILED)
            try {
                RecordingKeys.forgetPublic(app, isEncrypted = password != null)
                val folder = keepOldLibrary(app)
                afterStep("moved")
                change(app, keys)
                AlarmTags.loosen(app)
                File(folder, MOVING).delete()
            } catch (e: Exception) {
                android.util.Log.e("LibraryLock", "The old library can't be put aside: ${e.javaClass.simpleName}")
                // As at a start: either the old one comes back, or the new lock is stored after all
                find(app)
                throw RefusedException(Refusal.FAILED, e)
            }
            newLibraries++
            HiddenSettings.forget()
            // Its id may soon be the one of another station
            PreferencesHelper.clearCurrentStation(app)
            RadioDatabase.damageMark(app).delete()
            fenced(app, keys, password != null).let { if (it !== keys && store(app, it)) state = State(it) }
            if (password == null && !keepsPassword) PreferencesHelper.setAppLockEnabled(app, false)
        }
        RadioDatabase.forgetTrouble()
        open(app, Proof(state!!.keys, opened, password != null), began, password ?: CharArray(0), LibraryNotice.NEW, asksForPassword = keepsPassword)
    }

    /** In a folder of [keepOldLibrary]: the old library still counts, until another key file is stored. */
    private const val MOVING = "moving"
    private const val KEPT = "kept-"

    /** The libraries that were put aside. One that is still being moved is not among them. */
    fun keptFolders(context: Context): List<File> = folderOf(context.applicationContext).listFiles().orEmpty()
        .filter { it.name.startsWith(KEPT) && it.isDirectory && !File(it, MOVING).exists() }

    private val OLD_FILES = listOf(OldSettings.DATABASE, OldSettings.PASSWORD).map { "$it.xml" }
    private const val ASKED = "asked"

    /**
     * Whether the settings of the old version may be the only thing that opens the library that belongs to [store]. Trying passwords on
     * them is quick and needs no phone, so there is no copy of them without need.
     */
    private fun needsOld(store: KeyFileStore): Boolean = (store.read() as? KeyFileStore.Found.Valid)?.keys?.old.let { it == null || it == OldLock.KEPT }

    /** An earlier version copied them always. */
    private fun forgetOldLocks(app: Context) =
        keptFolders(app).filter { !needsOld(KeyFileStore(it)) }.forEach { folder -> OLD_FILES.forEach { File(folder, it).delete() } }

    /** Libraries that were put aside with such a lock, and that the user was not asked about yet. */
    fun weakFolders(context: Context): List<File> = keptFolders(context)
        .filter { folder -> OLD_FILES.any { File(folder, it).exists() } && needsOld(KeyFileStore(folder)) && !File(folder, ASKED).exists() }

    /** The user has answered. */
    fun answerWeak(folders: List<File>, deletes: Boolean) = folders.forEach { if (deletes) it.deleteRecursively() else File(it, ASKED).createNewFile() }

    /** @return the folder that has everything now. While it is marked, [bringBackLibrary] takes it back. */
    private fun keepOldLibrary(app: Context): File {
        val library = libraryOf(app)
        val folder = File(folderOf(app), KEPT + newSecret().copyOf(8).toHex())
        fun write(name: String, bytes: ByteArray) = File(folder, name).outputStream().use {
            it.write(bytes)
            it.fd.sync()
        }
        if (!folder.mkdirs()) throw IOException("${folder.name} can't be made")
        // The keys first, and only as a copy
        val settings = if (needsOld(storeOf(app))) OLD_FILES.map { File(app.dataDir, "shared_prefs/$it") } else emptyList()
        (storeOf(app).files + settings).filter { it.exists() }.forEach { write(it.name, it.readBytes()) }
        write(MOVING, ByteArray(0))
        if (!syncFolder(folder) || !syncFolder(folder.parentFile!!)) throw IOException("${folder.name} is not on the disk")
        // The library itself last
        val files = library.parentFile!!.listFiles().orEmpty().filter { it.name.startsWith(library.name) }.sortedBy { it == library }
        files.forEach { file ->
            if (!file.renameTo(File(folder, file.name))) throw IOException("${file.name} can't be moved")
            afterStep("moving")
        }
        syncFolder(library.parentFile!!)
        syncFolder(folder)
        return folder
    }

    /** A new library was begun, and the app ended before its key file was stored. Without its journals the old one could be damaged. */
    private fun bringBackLibrary(app: Context) {
        val library = libraryOf(app)
        val keyFile = storeOf(app).files.first()
        fun bytesOf(file: File) = if (file.exists()) file.readBytes() else null
        folderOf(app).listFiles().orEmpty().filter { File(it, MOVING).exists() }.forEach { folder ->
            // Another one than when it was put aside: the new library counts
            if (!bytesOf(File(folder, keyFile.name)).contentEquals(bytesOf(keyFile))) {
                AlarmTags.loosen(app)
                File(folder, MOVING).delete()
                return@forEach
            }
            folder.listFiles().orEmpty().filter { it.name.startsWith(library.name) }.forEach { file ->
                val to = File(library.parentFile, file.name)
                if (to.exists() || !file.renameTo(to)) throw IOException("${file.name} can't be brought back")
            }
            syncFolder(library.parentFile!!)
            // Only copies are left
            folder.deleteRecursively()
        }
    }

    /** Only the data of the lock is missing, or the Keystore has lost its key. Everything else could be read without the app too. */
    fun canRemoveLock(context: Context): Boolean =
        (trouble in setOf(LibraryTrouble.LOCK_LOST, LibraryTrouble.KEY_STORE) || isPasswordUseless) && isPlainAndAlone(context)

    /** @throws RefusedException */
    fun removeLock(context: Context) {
        val app = context.applicationContext
        check(canRemoveLock(app)) { "The lock is not the problem" }
        RadioDatabase.withFile {
            val begun = begin(app)
            if (begun.keys == null) throw RefusedException(Refusal.FAILED)
            state = begun
            isPasswordUseless = false
        }
        PreferencesHelper.setAppLockEnabled(app, false)
        RadioDatabase.forgetTrouble()
    }
}
