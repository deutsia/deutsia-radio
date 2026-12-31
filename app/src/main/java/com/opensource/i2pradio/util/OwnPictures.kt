package com.opensource.i2pradio.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.sqlite.db.SupportSQLiteDatabase
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.Options
import coil.size.Precision
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.runBlocking
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The pictures that the user has chosen for stations. They are files, or parts of the library if that is encrypted. The address of
 * one in the library works nowhere else, and is never asked for in a network.
 */
internal object OwnPictures {
    private const val HIDDEN = "hidden:"
    private const val IN_LIBRARY = "hidden://picture/"
    private const val PART_BYTES = 512 * 1024
    private const val SMALLER_SIDE = 1024

    /** Saved since the app was started, or of a station that was deleted since. A form that is still open may have one that no station uses yet. */
    val fresh: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Chosen while the library was locked, as it is whenever the app was left for a picker. */
    private val pending = ConcurrentHashMap<String, ByteArray>()

    fun folder(context: Context) = File(context.filesDir, "imported_covers")

    fun isHidden(uri: String?) = uri?.startsWith(HIDDEN, ignoreCase = true) == true

    /** From this phone, and not an address that somebody would want to read. */
    fun isOwn(uri: String) = uri.startsWith("file:") || uri.startsWith("content:") || isHidden(uri)

    /** [uri] from a file with stations, if it is one that the user has chosen on this phone. That of an encrypted library is in no file. */
    fun chosenOrNull(context: Context, uri: String): String? = when {
        isHidden(uri) -> null
        uri.startsWith("content:") -> uri.takeIf { context.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri.toString() == uri } }
        else -> nameOf(uri)?.let { Uri.fromFile(File(folder(context), it)).toString() }
    }

    fun hiddenUri(id: String) = IN_LIBRARY + id

    /** Not on the main thread. If an encrypted library is locked, it is written after the login. @return its address */
    fun save(context: Context, bytes: ByteArray, type: String): String {
        val id = "${UUID.randomUUID()}.$type"
        fresh += id
        if (LibraryLock.isEncrypted(context)) {
            pending[id] = bytes
            if (!writePending() && pending.remove(id) != null) throw IOException("The picture can't be written")
            return hiddenUri(id)
        }
        val file = File(folder(context).apply { mkdirs() }, id)
        file.writeBytes(bytes)
        return Uri.fromFile(file).toString()
    }

    /** What fails waits for the next try. @return false if one can't be written, although the library is open */
    fun writePending(): Boolean {
        var isWritten = true
        for ((id, bytes) in pending) {
            val library = RadioDatabase.openOrNull() ?: return true
            try {
                write(library.openHelper.writableDatabase, id, bytes.inputStream())
            } catch (e: Exception) {
                if (!RadioDatabase.isOpen(library)) return true
                android.util.Log.w("OwnPictures", "A picture can't be written: ${e.javaClass.simpleName}")
                isWritten = false
                continue
            }
            if (!RadioDatabase.isOpen(library)) return true
            pending.remove(id)
        }
        return isWritten
    }

    /** Before a station gets [uri]. False if the picture could not be stored. Then it is given up, and the user has to be told. */
    fun isStored(context: Context, uri: String?): Boolean {
        val id = uri?.takeIf(::isHidden)?.let(::nameOf) ?: return true
        writePending()
        // While it is locked no station can be changed either
        val library = RadioDatabase.openOrNull() ?: return true
        // It is a file if the encryption was turned off meanwhile
        val isThere = File(folder(context), id).exists() || library.openHelper.writableDatabase.query("SELECT EXISTS (SELECT 1 FROM pictures WHERE id = ?)", arrayOf(id)).use { it.moveToFirst() && it.getInt(0) != 0 }
        if (!isThere && RadioDatabase.isOpen(library)) pending.remove(id)
        return isThere
    }

    /** The station of [uri] was deleted, and can be taken back while this process lives. */
    fun keep(uri: String?) {
        uri?.let(::nameOf)?.let { fresh += it }
    }

    /** Another library, or for the tests another process. */
    fun forget() {
        pending.clear()
        fresh.clear()
    }

    /**
     * Not on the main thread. Null if there is none, also while the library is locked.
     * @throws Exception if it can't be read
     */
    fun open(context: Context, uri: String): InputStream? {
        val name = nameOf(uri)
        if (name != null) {
            // Also one that was a file until it was moved
            if (!isHidden(uri)) File(folder(context), name).let { if (it.exists()) return it.inputStream() }
            pending[name]?.let { return it.inputStream() }
            val library = RadioDatabase.openOrNull() ?: return null
            val db = library.openHelper.writableDatabase
            val parts = db.query("SELECT count(*) FROM pictures WHERE id = ?", arrayOf(name)).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            val picture = Buffer()
            var found = 0
            read(db, name) { part ->
                picture.write(part)
                found++
            }
            if (found > 0 && found == parts) return picture.inputStream()
            // The encryption was turned off, and it became a file while it was read
            return File(folder(context), name).takeIf { it.exists() }?.inputStream()
        }
        return if (isHidden(uri)) null else context.contentResolver.openInputStream(Uri.parse(uri))
    }

    /** For a file that can't take the whole picture. Not on the main thread. @return a WebP picture, or null if it can't be read */
    fun smaller(context: Context, uri: String): ByteArray? = try {
        val request = ImageRequest.Builder(context).data(uri).size(SMALLER_SIDE).precision(Precision.EXACT)
            .allowHardware(false).memoryCachePolicy(CachePolicy.DISABLED).build()
        val picture = runBlocking { SecureImageLoader.execute(context, request, LogoOwner(isHidden = true)) }.drawable as? BitmapDrawable
        picture?.bitmap?.let { bitmap ->
            @Suppress("DEPRECATION") // The new names need Android 11
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.WEBP, 90, it) }.toByteArray().takeIf { it.isNotEmpty() }
        }
    } catch (e: Exception) {
        null
    }

    /** How it is called in the library, and in [folder]. Null for anything else. */
    fun nameOf(uri: String): String? = when {
        uri.startsWith(IN_LIBRARY) -> uri.removePrefix(IN_LIBRARY)
        uri.startsWith("file:") && "/imported_covers/" in uri -> Uri.decode(uri.substringAfterLast('/'))
        else -> null
    }?.takeIf { it.isNotEmpty() && '/' !in it && it != "." && it != ".." }

    // ===== In the library =====

    /** All of it or nothing. */
    fun write(db: SupportSQLiteDatabase, id: String, from: InputStream) {
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM pictures WHERE id = ?", arrayOf(id))
            parts(from).forEachIndexed { part, bytes -> db.execSQL("INSERT INTO pictures (id, part, bytes) VALUES (?, ?, ?)", arrayOf<Any>(id, part, bytes)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** One part at a time, because Android reads several rows at once. @return false if there is none */
    fun read(db: SupportSQLiteDatabase, id: String, take: (ByteArray) -> Unit): Boolean {
        var part = 0
        while (true) {
            val bytes = db.query("SELECT bytes FROM pictures WHERE id = ? AND part = ?", arrayOf<Any>(id, part)).use { if (it.moveToFirst()) it.getBlob(0) else null }
                ?: return part > 0
            take(bytes)
            part++
        }
    }

    fun isSame(db: SupportSQLiteDatabase, id: String, file: File): Boolean = file.inputStream().use { input ->
        val parts = parts(input).iterator()
        var isSame = true
        val isThere = read(db, id) { isSame = isSame && parts.hasNext() && parts.next().contentEquals(it) }
        isThere && isSame && !parts.hasNext()
    }

    fun ids(db: SupportSQLiteDatabase): Set<String> =
        db.query("SELECT DISTINCT id FROM pictures").use { buildSet { while (it.moveToNext()) add(it.getString(0)) } }

    /** At least one, or an empty file would leave no trace. */
    private fun parts(from: InputStream): Sequence<ByteArray> = sequence {
        var isFirst = true
        while (true) {
            val part = ByteArray(PART_BYTES)
            var size = 0
            while (size < part.size) {
                val count = from.read(part, size, part.size - size)
                if (count < 0) break
                size += count
            }
            if (size > 0 || isFirst) yield(part.copyOf(size))
            if (size < part.size) return@sequence
            isFirst = false
        }
    }

    /** For the loaders of the app. */
    object Fetchers : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val uri = data.toString()
            if (nameOf(uri) == null) return null
            return Fetcher {
                val picture = open(options.context, uri) ?: throw IOException("No picture")
                SourceResult(ImageSource(picture.use { Buffer().readFrom(it) }, options.context), null, DataSource.DISK)
            }
        }
    }
}
