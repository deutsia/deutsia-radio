package com.opensource.i2pradio.recording

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry

/** A folder that the user has chosen for recordings. */
class LentFolder(private val context: Context) : AutoCloseable {
    val uri: Uri = Uri.parse("content://$AUTHORITY/tree/secret")

    init {
        InstrumentationRegistry.getInstrumentation().context.grantUriPermission(context.packageName, uri, FLAGS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        context.contentResolver.takePersistableUriPermission(uri, FLAGS)
        fill("Eins_20261229_101112.mp3")
    }

    /** What is in it, with commas. */
    fun fill(names: String) {
        context.contentResolver.call(Uri.parse("content://$AUTHORITY"), "names", names, null)
    }

    fun names(): List<String> = context.contentResolver.call(Uri.parse("content://$AUTHORITY"), "list", null, null)!!.getString("names")!!.split(",")

    val isLent get() = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }

    override fun close() {
        if (isLent) context.contentResolver.releasePersistableUriPermission(uri, FLAGS)
        fill("Eins_20261229_101112.mp3")
    }

    private companion object {
        const val AUTHORITY = "com.opensource.i2pradio.test.folder"
        const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
