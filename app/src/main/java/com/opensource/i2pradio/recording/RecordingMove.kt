package com.opensource.i2pradio.recording

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.HiddenGroup
import com.opensource.i2pradio.utils.HiddenSettings
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryRows
import com.opensource.i2pradio.utils.RecordingKeys
import com.opensource.i2pradio.utils.SealedFile
import com.opensource.i2pradio.utils.syncFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.PublicKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Between ordinary files and [SealedRecordings]. The first copy is only deleted when the second one is on the disk, was read again and
 * is the same. Nothing here is for the main thread.
 */
internal object RecordingMove {
    private const val TAG = "RecordingMove"
    /** In the library: the user was asked. It goes when the encryption is turned off. */
    private const val ASKED = "settings/recordings_asked"
    /** There while recordings are moved in, so that the next login knows that something was interrupted. */
    private const val MARK = "moving"
    private const val SPARE_BYTES = 8L * 1024 * 1024

    private val _left = MutableStateFlow(0)

    /** How many are still to be moved in. */
    val left: StateFlow<Int> = _left.asStateFlow()

    private val _done = MutableStateFlow(0)

    /** Changes when the list of recordings may have. */
    val done: StateFlow<Int> = _done.asStateFlow()

    /** What is moved or saved now would be cut off with the app. */
    @Volatile var isRunning = false
        private set

    private val monitor = Any()

    private fun <T> alone(work: () -> T): T = synchronized(monitor) {
        isRunning = true
        try { work() } finally {
            isRunning = false
            _done.value++
        }
    }

    private fun markOf(context: Context) = File(RecordingKeys.folder(context), MARK)

    /** While something is moved in, or if that was interrupted. */
    fun mayBeTwice(context: Context): Boolean = markOf(context).exists()

    // ===== In =====

    fun wasAsked(): Boolean = RadioDatabase.openOrNull()?.let { ASKED in LibraryRows.all(it.openHelper.readableDatabase, ASKED) } ?: true

    fun setAsked() = try {
        RadioDatabase.openOrNull()?.let { LibraryRows.put(it.openHelper.writableDatabase, mapOf(ASKED to "{}")) }
    } catch (e: IllegalStateException) {
        // Locked meanwhile. The next login asks again.
        null
    }

    /**
     * It goes on when the library is locked meanwhile, because only the public key is needed.
     * @return how many are still where they were
     */
    fun moveIn(context: Context, recordings: List<KeptRecording>): Int = alone {
        val key = try {
            RadioDatabase.openOrNull()?.let { library ->
                RecordingKeys.ensure(context, library, { RadioDatabase.isOpen(library) })?.public?.also {
                    // Without the mark every earlier move has ended
                    if (!mayBeTwice(context)) SealedRecordings.setMoved(library, SealedRecordings.list(context).recordings.mapNotNull { it.sealed }.filter { it.from != null }.map { it.file })
                    markOf(context).createNewFile()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Nothing can be moved: ${e.javaClass.simpleName}")
            null
        } ?: return@alone recordings.size
        val twins = twinsOf(context, recordings)
        var failed = 0
        try {
            syncFolder(RecordingKeys.folder(context))
            recordings.forEachIndexed { i, recording ->
                _left.value = recordings.size - i
                val isMoved = try {
                    val twin = twins[recording.uri]?.use(::digestOf)
                    if (twin != null && twin.contentEquals(digestOf(context, recording.uri))) SavedRecordings.delete(context, recording.uri)
                    else move(context, key, recording)
                } catch (e: Exception) {
                    Log.w(TAG, "One stays where it is: ${e.javaClass.simpleName}")
                    false
                }
                if (!isMoved) failed++
            }
            // Otherwise the next login looks after what could not be cleaned up
            if (failed == 0) markOf(context).delete()
        } finally {
            twins.values.forEach { it.close() }
            _left.value = 0
        }
        releaseFolders(context)
        failed
    }

    /** Whoever saved a recording as an ordinary file may want to be rid of that again. It must not be there twice then. */
    private fun twinsOf(context: Context, recordings: List<KeptRecording>): Map<Uri, SealedFile.Reader> {
        val sealed = SealedRecordings.list(context).recordings
        return recordings.mapNotNull { recording ->
            val twin = sealed.find { it.bytes == recording.bytes && it.fileName == recording.fileName } ?: return@mapNotNull null
            try { recording.uri to SealedRecordings.open(context, twin.sealed!!.file) } catch (_: IOException) { null }
        }.toMap()
    }

    private fun move(context: Context, key: PublicKey, recording: KeptRecording): Boolean {
        if (RecordingKeys.folder(context).usableSpace < recording.bytes + SPARE_BYTES) return false
        val input = context.contentResolver.openInputStream(recording.uri) ?: return false
        val ending = recording.fileName.substringAfterLast('.', "")
        val format = if (ending.isEmpty()) RecordingFormat.fromHead(headOf(context, recording.uri)) else RecordingFormat.fromEnding(ending) ?: ending.lowercase()
        val meta = SealedRecordings.metaOf(recording.title, "", format, format == "ts" || format == "mp4", recording.startMillis)
            .put("from", recording.uri.toString())
        val open = input.use {
            val open = SealedRecordings.begin(context, key, meta, isRecording = false)
            try {
                val written = copy(it) { data, count -> open.writer.write(data, 0, count) }
                open.writer.finish()
                val isSame = open.writer.reader().use { reader -> reader.isWhole && digestOf(reader).contentEquals(written) }
                // The source once more: it may have been changed meanwhile
                if (!isSame || !digestOf(context, recording.uri).contentEquals(written)) throw IOException("It is not the same")
            } catch (e: Throwable) {
                open.close(keeps = false)
                throw e
            }
            open
        }
        // The sealed one only goes if the other can still be read
        var isGone = true
        try {
            LibraryLock.afterStep("recording sealed")
            isGone = SavedRecordings.delete(context, recording.uri) || !isThere(context, recording.uri)
            LibraryLock.afterStep("recording moved")
        } finally {
            open.close(keeps = isGone)
        }
        // It was made when it was moved, and that says nothing about the recording
        if (isGone) try { RadioDatabase.openOrNull()?.let {
            SealedRecordings.setRenewed(it, open.file)
            // Before Android 10 a copy that the user saves gets the same address
            SealedRecordings.setMoved(it, listOf(open.file))
        } } catch (_: IllegalStateException) { }
        return isGone
    }

    /** After a login. The app may have been ended while something was moved. */
    fun goOn(context: Context, library: RadioDatabase) {
        if (markOf(context).exists()) alone {
            var isDone = true
            for (recording in SealedRecordings.list(context).recordings) try {
                val sealed = recording.sealed!!
                val from = sealed.from?.let(Uri::parse) ?: continue
                if (!isThere(context, from)) continue
                // Android can give the address of a file that is gone to a new one
                val isSame = sealed.isWhole && SealedRecordings.open(context, sealed.file).use(::digestOf).contentEquals(digestOf(context, from))
                if (!sealed.isWhole || isSame && !SavedRecordings.delete(context, from) && isThere(context, from)) SealedRecordings.delete(sealed.file)
            } catch (e: Exception) {
                isDone = false
                Log.w(TAG, "One is looked at again after the next login: ${e.javaClass.simpleName}")
            }
            if (isDone && RadioDatabase.isOpen(library)) markOf(context).delete()
        }
        if (RadioDatabase.isOpen(library)) releaseFolders(context)
    }

    /** Android has a list of the folders that the user has lent to the app. One without recordings is of no use any more. */
    private fun releaseFolders(context: Context) {
        // One that has just begun the old way may not have a file yet
        if (!SealedRecordings.areOn(context) || RecordingEngine.isRunning || ScheduledRecordingService.running.value.isNotEmpty()) return
        // Which folder was chosen can't be known while the library is locked. The next login does this.
        if (!HiddenSettings.read(context, HiddenGroup.FOLDER).isKnown) return
        val lent = context.contentResolver.persistedUriPermissions.filter { DocumentsContract.isTreeUri(it.uri) }
        val empty = lent.filter { SavedRecordings.isWithout(context, it.uri) }
        // First the choice: without the permission nothing could be recorded there, if the encryption is turned off
        if (empty.any { it.uri.toString() == PreferencesHelper.getRecordingDirectoryUri(context) } &&
            !HiddenSettings.edit(context, HiddenGroup.FOLDER, isNow = true) { clear() }) return
        for (it in empty) context.contentResolver.releasePersistableUriPermission(
            it.uri, (if (it.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or (if (it.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        )
    }

    // ===== Out =====

    /**
     * An ordinary copy in the usual folder. The sealed one stays.
     * @param reader is closed. With it this also works after the library was locked.
     * @return the folder, or null if that failed
     */
    fun saveAsFile(context: Context, recording: KeptRecording, reader: SealedFile.Reader): String? = alone {
        try {
            reader.use {
                val sealed = recording.sealed!!
                val name = recording.fileName.removeSuffix(".${sealed.format}")
                val file = RecordingStorage(context, isExport = true).create(name, sealed.format, sealed.isSegmented) as ExportFile
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    file.stream.use { out ->
                        reader.readAll { data, count ->
                            digest.update(data, 0, count)
                            out.write(data, 0, count)
                        }
                        // The user may delete the sealed one at once
                        out.flush()
                        (out as? FileOutputStream)?.fd?.sync()
                    }
                    if (!digestOf(context, file.uri).contentEquals(digest.digest())) throw IOException("It is not the same")
                    file.keep().substringBeforeLast('/')
                } catch (e: Throwable) {
                    file.discard()
                    throw e
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Not saved as a file: ${e.javaClass.simpleName}")
            null
        }
    }

    // ===== Comparing =====

    private fun copy(input: InputStream, onData: (ByteArray, Int) -> Unit = { _, _ -> }): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(SealedFile.DATA)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return digest.digest()
            digest.update(buffer, 0, count)
            onData(buffer, count)
        }
    }

    private fun digestOf(context: Context, uri: Uri): ByteArray =
        (context.contentResolver.openInputStream(uri) ?: throw IOException("It can't be read")).use { copy(it) }

    private fun digestOf(reader: SealedFile.Reader): ByteArray =
        MessageDigest.getInstance("SHA-256").also { reader.readAll { data, count -> it.update(data, 0, count) } }.digest()

    private fun headOf(context: Context, uri: Uri): ByteArray =
        (context.contentResolver.openInputStream(uri) ?: throw IOException("It can't be read")).use { input -> ByteArray(4).also { input.read(it) } }

    private fun isThere(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.openInputStream(uri)?.use { true } == true
    } catch (_: Exception) {
        false
    }
}
