package com.opensource.i2pradio.recording

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File

/**
 * Files of recordings that ended together with the app: a crash, a force stop, an empty
 * battery. What they hold is good up to there. In the shared folders of Android 10 and
 * later they stay hidden, and the system deletes them after a week, unless [finishAll]
 * makes them visible. A file with next to nothing in it is deleted.
 */
object UnfinishedRecordings {
    private const val TAG = "UnfinishedRecordings"
    private const val PREFS = "unfinished_recordings"
    private const val KEY_FILES = "files"

    /** Media files this process has created. They are none of [finishAll]'s business. */
    private val ownMedia = mutableSetOf<Long>()
    /** The same for files elsewhere, which MediaStore can't list and which are noted in [PREFS]. */
    private val ownFiles = mutableSetOf<String>()

    /** [insert] adds a pending file. Not at the same time as [finishAll] looks for such files. */
    @Synchronized
    fun createMedia(insert: () -> Uri?): Uri? = insert()?.also { ownMedia += ContentUris.parseId(it) }

    /** A file outside MediaStore was created. To be followed by [closed]. */
    @Synchronized
    fun opened(context: Context, file: Uri) {
        ownFiles += file.toString()
        save(context, noted(context) + file.toString())
    }

    /** The file is finished or deleted. */
    @Synchronized
    fun closed(context: Context, file: Uri) = save(context, noted(context) - file.toString())

    /** Files outside MediaStore that are still written. */
    @Synchronized
    fun running(context: Context): Set<String> = noted(context)

    /** Call once when the app starts, off the main thread. Recordings may begin meanwhile. */
    fun finishAll(context: Context) {
        val (media, files) = synchronized(this) {
            val media = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) pendingMedia(context) else emptyList()
            media to (noted(context) - ownFiles).map(Uri::parse)
        }
        for (uri in media) finish(uri) {
            if (isWorthKeeping(context, uri)) {
                context.contentResolver.update(
                    uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null
                )
            } else {
                context.contentResolver.delete(uri, null, null)
            }
        }
        for (uri in files) {
            finish(uri) {
                if (!isWorthKeeping(context, uri)) delete(context, uri)
                else if (uri.scheme == "file") uri.path?.let { RecordingStorage.tellMusicApps(context, File(it)) }
            }
            // Also if that failed: the user may have deleted the file or taken back the folder.
            closed(context, uri)
        }
    }

    private inline fun finish(uri: Uri, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            // No name: it says which station was recorded.
            Log.w(TAG, "Could not finish a recording in ${uri.authority ?: uri.scheme}: ${e.javaClass.simpleName}")
        }
    }

    /** Reads the file, because a folder's provider need not know the size. */
    private fun isWorthKeeping(context: Context, uri: Uri): Boolean {
        val stream = context.contentResolver.openInputStream(uri) ?: return true
        return stream.use {
            var left = RecordingOutput.MIN_BYTES
            val buffer = ByteArray(RecordingOutput.MIN_BYTES.toInt())
            while (left > 0) {
                val count = it.read(buffer)
                if (count < 0) break
                left -= count
            }
            left <= 0
        }
    }

    private fun delete(context: Context, uri: Uri) {
        if (uri.scheme == "file") {
            File(uri.path ?: return).delete()
        } else {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun pendingMedia(context: Context): List<Uri> {
        val found = mutableMapOf<Long, Uri>()
        for (collection in listOf(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, MediaStore.Downloads.EXTERNAL_CONTENT_URI)) {
            try {
                @Suppress("DEPRECATION") // Its replacement needs Android 11.
                val withPending = MediaStore.setIncludePending(collection)
                context.contentResolver.query(
                    withPending,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.IS_PENDING} = 1 AND " +
                        "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND " +
                        "${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?)",
                    // MediaStore adds the slash.
                    arrayOf(context.packageName, "${RecordingStorage.MUSIC_FOLDER}/", "${RecordingStorage.DOWNLOAD_FOLDER}/"),
                    null
                )?.use {
                    while (it.moveToNext()) {
                        val id = it.getLong(0)
                        if (id !in ownMedia) found[id] = ContentUris.withAppendedId(collection, id)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not look for unfinished recordings: ${e.javaClass.simpleName}")
            }
        }
        return found.values.toList()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun noted(context: Context): Set<String> = prefs(context).getStringSet(KEY_FILES, null).orEmpty()

    /** Written at once: the app may be killed the next moment. */
    private fun save(context: Context, files: Set<String>) {
        prefs(context).edit().putStringSet(KEY_FILES, files).commit()
    }
}
