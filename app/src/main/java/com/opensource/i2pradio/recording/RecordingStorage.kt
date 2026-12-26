package com.opensource.i2pradio.recording

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.PreferencesHelper
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Puts recordings into the folder the user chose, or into the shared Music or Download folder. */
class RecordingStorage(private val context: Context) : RecordingStore {

    // Read once, so that all files of a recording end up in the same place.
    private val customFolder: String? = PreferencesHelper.getRecordingDirectoryUri(context)

    override fun create(name: String, format: String, segmented: Boolean): RecordingFile = when {
        customFolder != null -> inCustomFolder(customFolder, name, format)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> inMediaStore(name, format, segmented)
        else -> inMusicFolder(name, format)
    }

    private fun inCustomFolder(folderUri: String, name: String, format: String): RecordingFile {
        try {
            val folder = DocumentFile.fromTreeUri(context, Uri.parse(folderUri))
            if (folder == null || !folder.canWrite()) throw failure(R.string.recording_error_cannot_write_directory)
            // The folder's provider adds the extension and avoids taken names.
            val document = folder.createFile(RecordingFormat.mimeType(format), name)
                ?: throw failure(R.string.recording_error_cannot_create_file)
            val raw = context.contentResolver.openOutputStream(document.uri) ?: run {
                document.delete()
                throw failure(R.string.recording_error_cannot_open_file)
            }
            UnfinishedRecordings.opened(context, document.uri)
            return object : RecordingFile {
                override val stream = raw
                override fun keep(): String {
                    UnfinishedRecordings.closed(context, document.uri)
                    return document.name ?: "$name.$format"
                }
                override fun discard() {
                    document.delete()
                    UnfinishedRecordings.closed(context, document.uri)
                }
            }
        } catch (e: RecordingWriteException) {
            throw e
        } catch (e: Exception) {
            throw RecordingWriteException(RecordingError(R.string.recording_error_directory_access, e.message ?: e.javaClass.simpleName), e)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun inMediaStore(name: String, format: String, segmented: Boolean): RecordingFile {
        // MediaStore.Audio refuses video types, which MPEG-TS and MP4 count as.
        val inDownloads = segmented || format == "ts" || format == "mp4"
        val collection = if (inDownloads) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val folder = if (inDownloads) DOWNLOAD_FOLDER else MUSIC_FOLDER
        val resolver = context.contentResolver
        val fileName = "$name.$format"
        val uri: Uri
        val raw: OutputStream
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, RecordingFormat.mimeType(format))
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            uri = UnfinishedRecordings.createMedia { resolver.insert(collection, values) } ?: throw failure(R.string.recording_error_cannot_create_file)
            raw = resolver.openOutputStream(uri) ?: run {
                resolver.delete(uri, null, null)
                throw failure(R.string.recording_error_cannot_open_file)
            }
        } catch (e: RecordingWriteException) {
            throw e
        } catch (e: Exception) {
            throw failure(R.string.recording_error_cannot_create_file, e)
        }
        return object : RecordingFile {
            override val stream = raw

            override fun keep(): String {
                try {
                    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Exception) {
                    throw failure(R.string.recording_error_cannot_create_file, e)
                }
                return "$folder/${displayName(uri) ?: fileName}"
            }

            override fun discard() {
                resolver.delete(uri, null, null)
            }
        }
    }

    /** The system changes the name if it was taken. */
    private fun displayName(uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun inMusicFolder(name: String, format: String): RecordingFile {
        val folder = usualFolder()
        if (!folder.isDirectory && !folder.mkdirs()) throw failure(R.string.recording_error_cannot_create_directory)
        val file: File
        val raw: OutputStream
        try {
            file = createUnique(folder, name, format)
            raw = file.outputStream()
        } catch (e: IOException) {
            throw failure(R.string.recording_error_cannot_create_file, e)
        }
        UnfinishedRecordings.opened(context, Uri.fromFile(file))
        return object : RecordingFile {
            override val stream = raw
            override fun keep(): String {
                UnfinishedRecordings.closed(context, Uri.fromFile(file))
                tellMusicApps(context, file)
                return file.absolutePath
            }
            override fun discard() {
                file.delete()
                UnfinishedRecordings.closed(context, Uri.fromFile(file))
            }
        }
    }

    private fun failure(messageId: Int, cause: Exception? = null) =
        RecordingWriteException(RecordingError(messageId), cause)

    companion object {
        internal const val MUSIC_FOLDER = "Music/deutsia radio"
        internal const val DOWNLOAD_FOLDER = "Download/deutsia_radio"

        /** Before Android 10. */
        @Suppress("DEPRECATION")
        internal fun usualFolder() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "deutsia radio")

        /** Before Android 10 they only learn by this that [file] is there now, or gone. */
        internal fun tellMusicApps(context: Context, file: File) =
            MediaScannerConnection.scanFile(context.applicationContext, arrayOf(file.absolutePath), null, null)

        /**
         * Before Android 10 the shared Music folder needs a permission that only a
         * screen can ask for. A folder the user chose does not.
         */
        fun lacksPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                PreferencesHelper.getRecordingDirectoryUri(context) == null &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED

        /** Two recordings can start in the same second, which is all their names tell. */
        internal fun createUnique(folder: File, name: String, format: String): File =
            generateSequence(1) { it + 1 }
                .map { File(folder, if (it == 1) "$name.$format" else "$name ($it).$format") }
                .first { it.createNewFile() }
    }
}
