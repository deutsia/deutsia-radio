package com.opensource.i2pradio.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.sqlite.db.SupportSQLiteDatabase
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.recording.SealedRecordings
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.OwnPictures
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * What lies beside the library and belongs into an encrypted one: settings and pictures. They move in when the encryption is turned on,
 * and after each login if something was left, and out when it is turned off.
 *
 * Nothing is deleted before its copy is on the disk and was read again. Each step can be the last one, and all of it can run again.
 * In an encrypted library its rows count, and in a plain one what lies beside it.
 */
internal object LibraryMove {
    private const val UNFINISHED = ".unfinished"
    private const val FILES_AT_ONCE = 20
    private const val LENT_BYTES = 8 * 1024 * 1024
    private const val FROM_PICTURES = "SELECT coverArtUri FROM radio_stations WHERE coverArtUri IS NOT NULL UNION SELECT coverArtUri FROM browse_history WHERE coverArtUri IS NOT NULL"

    /** Pictures that nobody uses are only looked for once: later a form can be open that has one. */
    @Volatile private var hasSwept = false

    /** For the tests: another process. */
    fun forget() {
        hasSwept = false
        OwnPictures.forget()
    }

    // ===== In =====

    /**
     * @param isOpen whether [library] has been open all the time. What was written to a closed one is lost.
     */
    fun moveIn(context: Context, library: RadioDatabase, isOpen: () -> Boolean = { true }) {
        // None of them waits for another
        for (step in listOf(
            // First: until then nothing can be recorded
            { RecordingKeys.ensure(context, library, isOpen) },
            { check(OwnPictures.writePending()) },
            { HiddenSettings.moveIn(context, library, isOpen) },
            { PasswordEncryptionUtil.forgetReplaced(context) },
            { movePictures(context, library, isOpen) },
            { copyLent(context, library, isOpen) },
            { sweep(context, library, isOpen) },
            { releaseFiles(context, library, isOpen) }
        )) try {
            if (!isOpen()) return
            step()
        } catch (e: Exception) {
            // The next login tries again
            android.util.Log.w("LibraryMove", "Something stays beside the library for now: ${e.javaClass.simpleName}")
        }
        deleteCaches(context)
    }

    private fun movePictures(context: Context, library: RadioDatabase, isOpen: () -> Boolean): Boolean {
        val db = library.openHelper.writableDatabase
        val (unfinished, files) = OwnPictures.folder(context).listFiles().orEmpty().filter { it.isFile }.partition { it.name.endsWith(UNFINISHED) }
        unfinished.forEach { it.delete() }
        val there = OwnPictures.ids(db)
        for (batch in files.chunked(FILES_AT_ONCE)) {
            val ids = batch.associateWith { file ->
                val isThere = file.name in there
                if (isThere && OwnPictures.isSame(db, file.name, file)) return@associateWith file.name
                val id = if (isThere) "${UUID.randomUUID()}.${file.extension}" else file.name
                id.also { file.inputStream().use { OwnPictures.write(db, id, it) } }
            }
            LibraryLock.afterStep("pictures written")
            if (!isOpen() || !HiddenSettings.isWrittenBack(library)) return false
            if (ids.any { (file, id) -> !OwnPictures.isSame(db, id, file) }) throw IOException("A picture is not the same")
            point(library, ids.map { (file, id) -> Pointer(tailOf(file.name), OwnPictures.hiddenUri(id), isTail = true) })
            LibraryLock.afterStep("pictures pointed to")
            if (!isOpen() || !HiddenSettings.isWrittenBack(library)) return false
            batch.forEach { it.delete() }
            LibraryLock.afterStep("picture files gone")
        }
        // An open form, or a copy of an old version, can bring back the address of a file that has moved
        val now = OwnPictures.ids(db)
        val moved = addresses(db).filter { it.startsWith("file:") }.mapNotNull { uri -> OwnPictures.nameOf(uri)?.takeIf { it in now }?.let { Pointer(uri, OwnPictures.hiddenUri(it)) } }
        if (moved.isNotEmpty()) point(library, moved)
        // Also the empty folder tells that there were pictures. One that is not empty stays.
        if (OwnPictures.folder(context).delete()) syncFolder(context.filesDir)
        return true
    }

    /** Old versions left the address of the picture itself. The picture is not the app's, so it stays, but Android may stop to lend it. */
    private fun copyLent(context: Context, library: RadioDatabase, isOpen: () -> Boolean): Boolean {
        val db = library.openHelper.writableDatabase
        val new = addresses(db).filter { it.startsWith("content:") }.mapNotNull { uri ->
            try {
                val id = "${UUID.randomUUID()}.img"
                (context.contentResolver.openInputStream(Uri.parse(uri)) ?: return@mapNotNull null).use {
                    OwnPictures.write(db, id, readAhead(it))
                }
                Pointer(uri, OwnPictures.hiddenUri(id))
            } catch (e: Exception) {
                if (!isOpen()) return false
                null
            }
        }
        if (new.isEmpty()) return true
        if (!isOpen() || !HiddenSettings.isWrittenBack(library)) return false
        point(library, new)
        return isOpen()
    }

    /**
     * Before the transaction: whoever closes the library waits for the end of that, and the other app can be slow.
     * All of any ordinary picture is read, but not of a file that does not fit into the memory.
     */
    internal fun readAhead(stream: InputStream): InputStream {
        val start = ByteArrayOutputStream()
        val part = ByteArray(64 * 1024)
        while (start.size() < LENT_BYTES) {
            val count = stream.read(part)
            if (count < 0) break
            start.write(part, 0, count)
        }
        return SequenceInputStream(start.toByteArray().inputStream(), stream)
    }

    /** Another library, which can have the addresses of pictures too. */
    private fun mayComeBack(context: Context) = LibraryLock.keptFolders(context).isNotEmpty() || Leftovers.of(context.getDatabasePath(RadioDatabase.NAME)).isNotEmpty()

    private fun sweep(context: Context, library: RadioDatabase, isOpen: () -> Boolean) {
        if (hasSwept || mayComeBack(context)) return
        val db = library.openHelper.writableDatabase
        val used = addresses(db).mapNotNullTo(mutableSetOf()) { OwnPictures.nameOf(it) }
        for (id in OwnPictures.ids(db) - used - OwnPictures.fresh) if (isOpen()) db.execSQL("DELETE FROM pictures WHERE id = ?", arrayOf(id))
        hasSwept = true
    }

    /**
     * The same for the files of a plain library, at every start. A form that Android brings back can still have a picture that no station
     * has yet, so new ones stay.
     */
    fun sweepFiles(context: Context, library: RadioDatabase) {
        if (LibraryLock.isEncrypted(context) || mayComeBack(context)) return
        val old = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)
        val files = OwnPictures.folder(context).listFiles().orEmpty().filter { it.isFile && it.lastModified() < old && it.name !in OwnPictures.fresh }
        if (files.isEmpty()) return
        val used = (addresses(library.openHelper.writableDatabase) + listOfNotNull(PreferencesHelper.getCurrentStation(context)?.coverArtUri))
            .mapNotNullTo(mutableSetOf()) { OwnPictures.nameOf(it) }
        for (file in files) if (file.name !in used && RadioDatabase.isOpen(library)) file.delete()
    }

    /** Android keeps a list of the files that the user has lent to the app. For the folders see RecordingMove. */
    private fun releaseFiles(context: Context, library: RadioDatabase, isOpen: () -> Boolean) {
        if (mayComeBack(context)) return
        val lent = context.contentResolver.persistedUriPermissions.filter { !DocumentsContract.isTreeUri(it.uri) }
        if (lent.isEmpty()) return
        val used = addresses(library.openHelper.writableDatabase).toSet()
        if (!isOpen()) return
        for (it in lent) if (it.uri.toString() !in used) context.contentResolver.releasePersistableUriPermission(
            it.uri, (if (it.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or (if (it.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        )
    }

    private fun addresses(db: SupportSQLiteDatabase): List<String> =
        db.query(FROM_PICTURES).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    private fun tailOf(name: String) = "/imported_covers/${Uri.encode(name)}"

    /** @param isTail the app may have been somewhere else when [from] was written, so only its end counts */
    private class Pointer(val from: String, val to: String, val isTail: Boolean = false)

    /** Never by writing a station that was read before: it may have been changed since. */
    private fun point(library: RadioDatabase, pointers: List<Pointer>) {
        // Through Room, so that the screens hear of it
        library.runInTransaction {
            val db = library.openHelper.writableDatabase
            for (table in listOf("radio_stations", "browse_history")) for (it in pointers) {
                val where = if (it.isTail) "coverArtUri LIKE 'file:%' AND substr(coverArtUri, -length(?)) = ?" else "coverArtUri = ?"
                db.execSQL("UPDATE $table SET coverArtUri = ? WHERE $where", if (it.isTail) arrayOf(it.to, it.from, it.from) else arrayOf(it.to, it.from))
            }
        }
    }

    // ===== Out =====

    /**
     * Before an encrypted library is replaced by a plain one. If the app dies after this, the next login takes it all back in.
     * @throws Exception if something could not be written. Nothing is beside the library then that was not there before.
     */
    fun moveOut(context: Context, library: RadioDatabase) {
        val db = library.openHelper.writableDatabase
        try {
            val ids = OwnPictures.ids(db)
            mark(context, db, ids)
            for (id in ids) writeOut(context, db, id)
            syncFolder(OwnPictures.folder(context))
            LibraryLock.afterStep("pictures out")
            if (!HiddenSettings.moveOut(context, library)) throw IOException("The settings can't be written")
            LibraryLock.afterStep("settings out")
        } catch (e: Exception) {
            takeBack(context, library)
            throw e
        }
    }

    /** The library stays encrypted after all. Only what it has itself may go. */
    fun takeBack(context: Context, library: RadioDatabase) {
        val db = library.openHelper.writableDatabase
        for (id in OwnPictures.ids(db)) {
            File(OwnPictures.folder(context), id + UNFINISHED).delete()
            File(OwnPictures.folder(context), id).let { if (it.exists() && OwnPictures.isSame(db, id, it)) it.delete() }
        }
        // Not if one is left in it
        if (OwnPictures.folder(context).delete()) syncFolder(context.filesDir)
        HiddenSettings.takeBack(context, library)
        forgetMark(context)
    }

    private fun markOf(context: Context) = File(context.noBackupFilesDir, "moving_out")

    /** What [moveOut] is about to write beside the library, for [cleanUp]. Only what the library has. */
    private fun mark(context: Context, db: SupportSQLiteDatabase, ids: Set<String>) {
        val folder = OwnPictures.folder(context)
        val text = JSONObject()
            .put("head", LibraryFile.headOf(context.getDatabasePath(RadioDatabase.NAME))!!.toHex())
            .put("pictures", JSONArray(ids.filter { !File(folder, it).exists() }))
            .put("settings", JSONObject(HiddenSettings.namesOf(LibraryRows.all(db, "settings/"))))
        markOf(context).outputStream().use {
            it.write(text.toString().toByteArray())
            it.fd.sync()
        }
        syncFolder(context.noBackupFilesDir)
    }

    fun forgetMark(context: Context) {
        markOf(context).delete()
    }

    /**
     * At a start. The app was ended after [moveOut] and before the library was a plain one: what was written beside it goes without a login.
     * @param head of the encrypted library, null if there is none
     */
    fun cleanUp(context: Context, head: ByteArray?) {
        val mark = markOf(context)
        if (!mark.exists()) return
        try {
            val text = JSONObject(mark.readText())
            if (head != null && text.getString("head") == head.toHex()) {
                val folder = OwnPictures.folder(context)
                val pictures = text.getJSONArray("pictures")
                for (i in 0 until pictures.length()) for (end in listOf("", UNFINISHED)) File(folder, pictures.getString(i) + end).delete()
                if (folder.delete()) syncFolder(context.filesDir)
                val settings = text.getJSONObject("settings")
                if (!HiddenSettings.forgetPlain(context, settings.keys().asSequence().associateWith(settings::getString))) return
            }
        } catch (e: Exception) {
            // The next login takes it in
            android.util.Log.w("LibraryMove", "Something stays beside the library: ${e.javaClass.simpleName}")
        }
        mark.delete()
    }

    private fun writeOut(context: Context, db: SupportSQLiteDatabase, id: String) {
        val folder = OwnPictures.folder(context).apply { mkdirs() }
        val file = File(folder, id)
        if (file.parentFile != folder) throw IOException("Not the name of a picture")
        if (file.exists()) {
            if (OwnPictures.isSame(db, id, file)) return
            throw IOException("There is another picture of this name")
        }
        val unfinished = File(folder, id + UNFINISHED)
        unfinished.outputStream().use { out ->
            OwnPictures.read(db, id) { out.write(it) }
            out.fd.sync()
        }
        if (!OwnPictures.isSame(db, id, unfinished) || !unfinished.renameTo(file)) throw IOException("A picture can't be written")
    }

    /** Whether [finishOut] has something to do. */
    private fun hasRows(db: SupportSQLiteDatabase): Boolean =
        db.query("SELECT EXISTS (SELECT 1 FROM pictures) OR EXISTS (SELECT 1 FROM hidden_values)").use { it.moveToFirst() && it.getInt(0) != 0 }

    /** [library] is plain now, and what it has of an encrypted one goes. The settings beside it count, and may be newer. */
    fun finishOut(context: Context, library: RadioDatabase) {
        val db = library.openHelper.writableDatabase
        if (!hasRows(db)) return
        val ids = OwnPictures.ids(db)
        for (id in ids) writeOut(context, db, id)
        syncFolder(OwnPictures.folder(context))
        point(library, ids.map { Pointer(OwnPictures.hiddenUri(it), Uri.fromFile(File(OwnPictures.folder(context), it)).toString()) })
        LibraryLock.afterStep("pictures pointed out")
        if (!HiddenSettings.isWrittenBack(library)) return
        LibraryRows.delete(db, "settings/")
        SealedRecordings.forgetRenewed(context, library)
        RecordingKeys.forgetPublic(context, isEncrypted = false)
        RecordingKeys.forget(context, library, keepsAll = !OpenCopies.unseal(context, library))
        for (id in ids) db.execSQL("DELETE FROM pictures WHERE id = ?", arrayOf(id))
        LibraryLock.afterStep("rows gone")
    }

    // ===== What needs no copy =====

    /** Logos, and what a crash has left of pictures for the car. Many files, so not on the main thread. */
    fun deleteCaches(context: Context) {
        File(context.cacheDir, "image_cache").deleteRecursively()
        context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("car") && it.name.endsWith(".tmp") }.forEach { it.delete() }
    }
}
