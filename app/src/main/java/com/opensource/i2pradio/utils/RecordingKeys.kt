package com.opensource.i2pradio.utils

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import androidx.core.util.AtomicFile
import androidx.sqlite.db.SupportSQLiteDatabase
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.recording.SealedRecordings
import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * The keys for [SealedFile]. The private ones are in the encrypted library, the public one beside it, so that something can be
 * closed while the library is locked. An old private key stays for as long as something is closed with it, see [forgetOld].
 */
internal object RecordingKeys {
    const val KEY = "recording_key/"
    private const val NOW = "recording_key_now"
    private const val BITS = 3072
    private const val KEY_TIME = 30_000L
    /** Before the name of the public key for a library that is still a copy. The beginning of that library follows. */
    private const val NEXT = "next-"

    class Pair(val public: PublicKey, val private: PrivateKey)

    /** Also of the recordings. In an encrypted library it means that they have to be closed, see [SealedRecordings]. */
    fun folder(context: Context) = File(context.filesDir, "sealed")
    fun hasFolder(context: Context) = folder(context).isDirectory
    private fun publicFile(context: Context) = File(folder(context), "public")

    /**
     * See to it that there is a key and that the public one is the right one. Called for an open, encrypted library.
     * A new library has none yet, and one that was changed has got it before, see [prepare].
     * @return null if it could not be stored
     */
    @Synchronized
    fun ensure(context: Context, library: RadioDatabase, isOpen: () -> Boolean): Pair? {
        val db = library.openHelper.writableDatabase
        val there = now(library)
        val pair = there ?: newPair()
        val id = SealedFile.idOf(pair.public)
        if (there == null) {
            LibraryRows.put(db, mapOf(rowOf(pair)))
            if (!isOpen() || !HiddenSettings.isWrittenBack(library) || keyOf(library, id) == null || !isOpen()) return null
            LibraryLock.afterStep("private key written")
        }
        if (publicKey(context) != pair.public) {
            write(context, publicFile(context), pair.public)
            LibraryLock.afterStep("public key written")
        }
        if (there == null) {
            LibraryRows.put(db, mapOf(NOW to id))
            if (!isOpen()) return null
        }
        return pair
    }

    /** Slow. */
    fun newPair(): Pair = KeyPairGenerator.getInstance("RSA").run { initialize(BITS); generateKeyPair() }.let { Pair(it.public, it.private) }

    private fun rowOf(pair: Pair) = KEY + SealedFile.idOf(pair.public) to Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP)

    /** From now on no recording of an encrypted library is an ordinary file, also if there is no key yet. */
    fun makeFolder(context: Context) {
        val folder = folder(context)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("${folder.name} can't be made")
        syncFolder(context.filesDir)
    }

    private fun write(context: Context, to: File, key: PublicKey) {
        makeFolder(context)
        val file = AtomicFile(to)
        val out = file.startWrite()
        try {
            out.write(key.encoded)
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
        syncFolder(folder(context))
        if (publicKey(to) != key) throw IOException("The key can't be written")
    }

    /** Null if there is none, or a damaged one. */
    fun publicKey(context: Context): PublicKey? = publicKey(publicFile(context))

    private fun publicKey(file: File): PublicKey? = try {
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(AtomicFile(file).readFully()))
    } catch (_: Exception) {
        null
    }

    /** For a recording. Null if nobody could open what is closed with it. Waits, because the library may just be made or changed. */
    fun toSeal(context: Context): PublicKey? {
        val end = SystemClock.elapsedRealtime() + KEY_TIME
        while (true) {
            // Without the library its private key is gone too
            if (context.getDatabasePath(RadioDatabase.NAME).exists()) publicKey(context)?.let { return it }
            if (SystemClock.elapsedRealtime() > end) return null
            Thread.sleep(200)
        }
    }

    /** Null if there is none. */
    fun now(library: RadioDatabase): Pair? {
        val id = LibraryRows.all(library.openHelper.writableDatabase, NOW)[NOW] ?: return null
        // Before Android 13 it does not tell its public exponent. All of them have the usual one, and the id proves it.
        val private = keyOf(library, id) as? RSAPrivateKey ?: return null
        val public = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(private.modulus, RSAKeyGenParameterSpec.F4))
        return if (SealedFile.idOf(public) == id) Pair(public, private) else null
    }

    fun keyOf(library: RadioDatabase, id: String): PrivateKey? = LibraryRows.all(library.openHelper.writableDatabase, KEY + id)[KEY + id]?.let {
        try {
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(it, Base64.NO_WRAP)))
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Before the library is put aside: nothing may be closed any more for one that nobody can open. The next login of it writes it again.
     * @param isEncrypted whether the library that comes is
     */
    fun forgetPublic(context: Context, isEncrypted: Boolean) {
        AtomicFile(publicFile(context)).delete()
        if (isEncrypted) makeFolder(context)
        // Only if it is empty
        else folder(context).delete()
    }

    // ===== Another key of the library =====

    /**
     * What is recorded from now on gets another key: whoever has an old copy of the library must not open it. This is done to the
     * copy, before it becomes the library, so that nothing can come in between. The old keys stay, for the old recordings.
     * @param new null for a plain library
     */
    fun change(copy: SupportSQLiteDatabase, new: Pair?) {
        LibraryRows.remove(copy, NOW)
        if (new == null) return
        val row = rowOf(new)
        LibraryRows.put(copy, mapOf(row, NOW to SealedFile.idOf(new.public)))
        if (LibraryRows.all(copy, row.first) != mapOf(row)) throw IOException("The key is not in the library")
    }

    /** The public key beside the copy, before that is announced. [follow] puts it in its place, also at the next start. */
    fun prepare(context: Context, head: ByteArray, new: Pair) = write(context, File(folder(context), NEXT + head.toHex()), new.public)

    /**
     * The public key follows the library, which counts. One that was prepared for another library goes.
     * @param head of the encrypted library, null if it is plain
     * @param isNew it has replaced another one just now. The key of that one goes, also if none was prepared.
     */
    fun follow(context: Context, head: ByteArray?, isNew: Boolean = false) {
        val prepared = folder(context).listFiles().orEmpty().filter { it.name.startsWith(NEXT) }
        val ours = prepared.find { head != null && it.name == NEXT + head.toHex() }
        if (ours != null || isNew) AtomicFile(publicFile(context)).delete()
        // Otherwise the login writes it
        ours?.renameTo(publicFile(context))
        prepared.forEach { it.delete() }
        if (prepared.isNotEmpty() || isNew) syncFolder(folder(context))
        // Only if it is empty
        if (prepared.isNotEmpty() && head == null) folder(context).delete()
    }

    /** Of another library, only to open what is there. */
    fun take(library: RadioDatabase, keys: Map<String, String>) {
        val db = library.openHelper.writableDatabase
        val new = keys - LibraryRows.all(db, KEY).keys
        if (new.isNotEmpty()) LibraryRows.put(db, new)
    }

    /**
     * Without those that nothing is closed with any more: of an old password, or made at a login that did not know its key.
     * Not while something is recorded, which can have taken its key already and have no file yet.
     */
    @Synchronized
    fun forgetOld(context: Context, library: RadioDatabase) {
        val now = now(library) ?: return
        val db = library.openHelper.writableDatabase
        val old = LibraryRows.all(db, KEY).keys - (KEY + SealedFile.idOf(now.public))
        if (old.isEmpty() || publicKey(context) != now.public) return
        val needed = (SealedRecordings.keysInUse(context) ?: return) + (OpenCopies.keysInUse(context) ?: return)
        for (row in old) if (row.removePrefix(KEY) !in needed) LibraryRows.remove(db, row)
    }

    /** The library is plain. Keys that something is closed with stay, but nothing new may be closed with them. */
    fun forget(context: Context, library: RadioDatabase, keepsAll: Boolean) {
        val db = library.openHelper.writableDatabase
        LibraryRows.remove(db, NOW)
        if (keepsAll) return
        val needed = SealedRecordings.keysInUse(context) ?: return
        for (row in LibraryRows.all(db, KEY).keys) if (row.removePrefix(KEY) !in needed) LibraryRows.remove(db, row)
    }
}
