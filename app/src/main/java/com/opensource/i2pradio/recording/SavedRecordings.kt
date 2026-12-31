package com.opensource.i2pradio.recording

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** A finished recording. */
internal data class KeptRecording(
    /** Another app can open it if it is given the right to. */
    val uri: Uri,
    val fileName: String, val mimeType: String, val bytes: Long, val changedMillis: Long,
    /** Null for an ordinary file. */
    val sealed: SealedRecordings.Sealed? = null
) {
    private val stamp = STAMP.find(fileName)

    /** The station, as far as the name of the file tells it. */
    val title: String = sealed?.station ?: stamp?.let { fileName.substring(0, it.range.first).replace('_', ' ').trim() }?.ifEmpty { null } ?: fileName

    /** When it began. Copying a file can change its own time, so its name counts first. */
    val startMillis: Long = sealed?.startMillis ?: stamp?.let {
        runCatching { SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).parse(it.groupValues[1])?.time }.getOrNull()
    } ?: changedMillis

    private companion object {
        /** Android and [RecordingStorage] add a number if a name is taken, and long recordings can have parts. */
        val STAMP = Regex("""_(\d{8}_\d{6})(?=\D|$)""")
    }
}

/** What was recorded and is still there: in the usual folders, in the one that is chosen now, and what is sealed in the app. */
internal object SavedRecordings {
    private const val TAG = "SavedRecordings"

    /** The newest first. Not for the main thread. */
    fun list(context: Context): List<KeptRecording> = find(context).recordings

    /** With what can't be opened. */
    fun find(context: Context): SealedRecordings.Found {
        val sealed = SealedRecordings.list(context)
        val ordinary = ordinary(context)
        // While one is moved, or after that was interrupted, it is there twice
        if (!RecordingMove.mayBeTwice(context)) return SealedRecordings.Found((sealed.recordings + ordinary).sortedByDescending { it.startMillis }, sealed.others)
        val uris = ordinary.map { it.uri.toString() }.toSet()
        val moved = sealed.recordings.mapNotNull { it.sealed!!.from?.takeIf { _ -> it.sealed.isWhole } }.toSet()
        val all = sealed.recordings.filterNot { !it.sealed!!.isWhole && it.sealed.from in uris } + ordinary.filterNot { it.uri.toString() in moved }
        return SealedRecordings.Found(all.sortedByDescending { it.startMillis }, sealed.others)
    }

    /** Those that are ordinary files. An encrypted library looks through all folders that the user has ever lent, because none of them should be left. */
    fun ordinary(context: Context): List<KeptRecording> {
        val usual = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) inMediaStore(context) else inMusicFolder(context)
        val lent = if (!LibraryLock.isEncrypted(context)) emptyList() else
            context.contentResolver.persistedUriPermissions.map { it.uri }.filter(DocumentsContract::isTreeUri).map { it.toString() }
        val folders = (listOfNotNull(PreferencesHelper.getRecordingDirectoryUri(context)) + lent).distinct()
        val busy = UnfinishedRecordings.running(context)
        return folders.fold(usual) { found, folder -> joined(found, inFolder(context, Uri.parse(folder)), busy) }
    }

    /**
     * The folder that was chosen can be a usual one, and then has the same files under other
     * addresses. [busy] has only one of them for a file that is still written.
     */
    internal fun joined(usual: List<KeptRecording>, chosen: List<KeptRecording>, busy: Set<String>): List<KeptRecording> {
        val (running, finished) = chosen.partition { it.uri.toString() in busy }
        val runningNames = running.map { it.fileName }.toSet()
        val kept = usual.filter { it.fileName !in runningNames }
        val known = kept.map { it.fileName to it.bytes }.toSet()
        return kept + finished.filter { (it.fileName to it.bytes) !in known }
    }

    /** Whether it is gone afterwards. */
    fun delete(context: Context, recording: KeptRecording): Boolean =
        recording.sealed?.let { SealedRecordings.delete(it.file) } ?: delete(context, recording.uri)

    fun delete(context: Context, uri: Uri): Boolean = quietly(false) {
        if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.deleteDocument(context.contentResolver, uri)
        // Also deletes the file of a FileProvider.
        else (context.contentResolver.delete(uri, null, null) > 0).also {
            if (it && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) RecordingStorage.tellMusicApps(context, File(RecordingStorage.usualFolder(), uri.lastPathSegment.orEmpty().substringAfterLast('/')))
        }
    }

    /** Whether the folder of [tree] certainly has no recording. One on a card that is not there now says nothing. */
    fun isWithout(context: Context, tree: Uri): Boolean = quietly(false) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            val isWhole = cursor.extras?.run { getBoolean(DocumentsContract.EXTRA_LOADING) || containsKey(DocumentsContract.EXTRA_ERROR) } != true
            isWhole && generateSequence { if (cursor.moveToNext()) cursor.getString(0).orEmpty() else null }.none(::canBeOurs)
        } ?: false
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun inMediaStore(context: Context): List<KeptRecording> = listOf(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to RecordingStorage.MUSIC_FOLDER,
        MediaStore.Downloads.EXTERNAL_CONTENT_URI to RecordingStorage.DOWNLOAD_FOLDER
    ).flatMap { (collection, folder) ->
        quietly(emptyList()) {
            val columns = arrayOf(
                MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED
            )
            context.contentResolver.query(
                collection, columns,
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0", arrayOf("$folder/"), null
            )?.use {
                buildList {
                    while (it.moveToNext()) add(
                        KeptRecording(
                            ContentUris.withAppendedId(collection, it.getLong(0)), it.getString(1).orEmpty(), it.getString(2) ?: ANY_AUDIO,
                            it.getLong(3), it.getLong(4) * 1000
                        )
                    )
                }
            }.orEmpty()
        }
    }

    private fun inMusicFolder(context: Context): List<KeptRecording> = quietly(emptyList()) {
        // Without the permission there is no list, and nothing could have been recorded there.
        // Noted under this address and not under the one for other apps.
        val busy = UnfinishedRecordings.running(context)
        // What else somebody has put there is not moved
        val all = !LibraryLock.isEncrypted(context)
        RecordingStorage.usualFolder().listFiles().orEmpty().filter {
            it.isFile && it.length() > 0 && Uri.fromFile(it).toString() !in busy && (all || RecordingFormat.fromEnding(it.extension) != null)
        }.map {
            KeptRecording(shareable(context, it), it.name, typeOf(it.name), it.length(), it.lastModified())
        }
    }

    internal fun shareable(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.recordings", file)

    /** The folder can hold other things too, so only what this app names is listed. */
    private fun inFolder(context: Context, tree: Uri): List<KeptRecording> = quietly(emptyList()) {
        val isEncrypted = LibraryLock.isEncrypted(context)
        DocumentFile.fromTreeUri(context, tree)?.listFiles().orEmpty().mapNotNull {
            val name = it.name ?: return@mapNotNull null
            // Older versions gave Opus and WebM no ending
            val hasEnding = '.' in name
            if (!it.isFile || !(if (isEncrypted || !hasEnding) canBeOurs(name) else OURS.containsMatchIn(name))) null
            else KeptRecording(it.uri, name, if (hasEnding) it.type ?: typeOf(name) else typeOf(context, it.uri), it.length(), it.lastModified())
        }
    }

    private fun typeOf(context: Context, uri: Uri) = quietly(ANY_AUDIO) {
        val head = ByteArray(4)
        context.contentResolver.openInputStream(uri)!!.use { it.read(head) }
        RecordingFormat.mimeType(RecordingFormat.fromHead(head))
    }

    private fun typeOf(name: String) = RecordingFormat.mimeType(name.substringAfterLast('.', "mp3").lowercase(Locale.ROOT))

    private inline fun <T> quietly(otherwise: T, block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        // No name: it says which station was recorded.
        Log.w(TAG, "Recordings could not be read or deleted: ${e.javaClass.simpleName}")
        otherwise
    }

    private const val ANY_AUDIO = "audio/*"
    private val OURS = Regex("""_\d{8}_\d{6}\D*.*\.[a-z0-9]{2,4}$""")

    /** The whole name, as [RecordingOutput] and [RecordingStorage] make it, with the number of whoever avoids taken names. */
    private val WHOLE = Regex("""(.*)_\d{8}_\d{6}(?:_part\d+)?(?: ?\(\d+\))?(?:\.([A-Za-z0-9]+))?""")

    /** Cameras, and what records voices or the screen, name their files like a station that is called so. */
    private val OTHERS = setOf(
        "img", "vid", "pxl", "mvimg", "mov", "aud", "rec", "video", "audio", "voice", "recording", "voice_recording", "sound_recording", "call_recording",
        "screen_recording", "screenrecording", "screenrecord", "screenrecorder", "screen_recorder", "screenshot"
    )

    /**
     * Stricter than [OURS], because an encrypted library moves these files and deletes them where they were. In a folder that was lent
     * there can also be photos, videos and memos of the user.
     */
    internal fun canBeOurs(name: String): Boolean {
        val (station, ending) = WHOLE.matchEntire(name)?.destructured ?: return false
        return station.lowercase(Locale.ROOT) !in OTHERS && (ending.isEmpty() || RecordingFormat.fromEnding(ending) != null)
    }
}
