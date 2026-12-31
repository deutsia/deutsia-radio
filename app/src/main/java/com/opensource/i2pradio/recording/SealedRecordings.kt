package com.opensource.i2pradio.recording

import android.content.Context
import android.net.Uri
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryRows
import com.opensource.i2pradio.utils.RecordingKeys
import com.opensource.i2pradio.utils.SealedFile
import com.opensource.i2pradio.utils.syncFolder
import com.opensource.i2pradio.utils.toHex
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import org.json.JSONObject

/**
 * Recordings of an encrypted library. Each is a [SealedFile] in a folder of the app, and all that is known about it is in there. Making
 * one needs no password, playing one needs the open library. They stay sealed when the encryption is turned off, and the library then
 * has their keys.
 */
internal object SealedRecordings {
    private val NAME = Regex("[0-9a-f]{32}")

    /** The names of those that this process is writing. */
    private val written = HashSet<String>()

    /**
     * Whether what is recorded now is sealed. After an update that begins with the first login: before it there is no key, and an
     * ordinary file is better than none.
     */
    fun areOn(context: Context): Boolean =
        LibraryLock.isEncrypted(context) && (RecordingKeys.hasFolder(context) || RadioDatabase.openOrNull() != null)

    private fun files(context: Context): List<File> = RecordingKeys.folder(context).listFiles().orEmpty().filter { it.isFile && NAME.matches(it.name) }

    private fun isWritten(file: File) = synchronized(written) { file.name in written }

    /** The ids of the keys that they are closed with. Null if nobody can tell now: a key that is needed must not go because of that. */
    fun keysInUse(context: Context): Set<String>? = synchronized(renewing) {
        val folder = RecordingKeys.folder(context)
        val files = folder.listFiles() ?: return@synchronized if (folder.exists()) null else emptySet()
        try {
            files.filter { NAME.matches(it.name) }.mapNotNullTo(HashSet(), SealedFile::idOf)
        } catch (e: IOException) {
            android.util.Log.w("SealedRecordings", "All keys stay: ${e.javaClass.simpleName}")
            null
        }
    }

    // ===== Writing =====

    /** To be followed by [close]. @throws IOException */
    fun begin(context: Context, key: PublicKey, meta: JSONObject, isRecording: Boolean): Open {
        val name = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHex()
        synchronized(written) { written += name }
        val file = File(RecordingKeys.folder(context), name)
        return try {
            Open(file, SealedFile.Writer(file, key, meta, isRecording))
        } catch (e: Throwable) {
            synchronized(written) { written -= name }
            throw e
        }
    }

    class Open(val file: File, val writer: SealedFile.Writer) {
        /** @param keeps false if it should be gone */
        fun close(keeps: Boolean) {
            writer.close()
            if (!keeps) delete(file)
            synchronized(written) { written -= file.name }
            // The file system notes when a date was set, too. If all are set together, that is not the end of this one alone.
            if (keeps) file.parentFile!!.listFiles().orEmpty().filter { NAME.matches(it.name) && !isWritten(it) }.forEach(SealedFile::hideDate)
        }
    }

    fun metaOf(station: String, url: String, format: String, isSegmented: Boolean, startMillis: Long): JSONObject =
        JSONObject().put("station", station).put("url", url).put("format", format).put("segmented", isSegmented).put("start", startMillis)

    fun delete(file: File): Boolean = synchronized(renewing) { file.delete() }.also { syncFolder(file.parentFile!!) }

    /** Once when the app starts. Recordings may begin meanwhile. */
    fun tidy(context: Context) {
        for (file in files(context)) synchronized(written) {
            // Its date would tell when the app died
            if (file.name !in written) if (SealedFile.hasBegun(file)) SealedFile.hideDate(file) else file.delete()
        }
        deleteUnfinished(context)
    }

    @Synchronized
    private fun deleteUnfinished(context: Context) =
        RecordingKeys.folder(context).listFiles().orEmpty().filter { it.name.endsWith(SealedFile.UNFINISHED) }.forEach { it.delete() }

    // ===== When they were made =====

    /** Held while a copy takes the place of a file, or one is deleted. */
    private val renewing = Any()
    /** In the library, by the name of the file. */
    private const val RENEWED = "recording_renewed/"
    /** The station of one that began without a name. It may be changed or deleted later. Empty if nobody knew it. */
    private const val NAMED = "recording_name/"
    /** The original is gone. What is at its address now is something else. */
    private const val MOVED = "recording_moved/"
    private const val SPARE_BYTES = 64L * 1024 * 1024

    /**
     * The file system notes when a file was made, and nobody can change that. For a recording it is the second at which it began. So
     * after a login every new one is copied once, in any order, and the copy takes its place. One login after the other.
     *
     * Those with another key than that of now are closed anew: the old one was in a plain library, or in one with an old password, and
     * somebody may have a copy of that.
     */
    @Synchronized
    fun renew(context: Context, library: RadioDatabase) {
        try {
            deleteUnfinished(context)
            val db = library.openHelper.writableDatabase
            val done = LibraryRows.all(db, RENEWED).keys
            val files = files(context)
            val keys = Keys(library)
            val now = RecordingKeys.now(library)
            val id = now?.let { SealedFile.idOf(it.public) }
            fun isOld(file: File) = id != null && try { SealedFile.idOf(file)?.let { it != id && keys(it) != null } == true } catch (_: IOException) { false }
            forgetGone(library, files)
            keepNames(library, files, keys)
            var isAnyNew = false
            for (file in files.filter { RENEWED + it.name !in done || isOld(it) }.shuffled(SecureRandom())) {
                if (!RadioDatabase.isOpen(library)) break
                if (isWritten(file)) continue
                val isReplaced = isOld(file) && closeAnew(library, file, keys, now!!) || RENEWED + file.name !in done && copyInPlace(library, file)
                if (!isReplaced) continue
                isAnyNew = true
                setRenewed(library, file)
            }
            if (isAnyNew) files(context).filterNot(::isWritten).forEach(SealedFile::hideDate)
            if (RadioDatabase.isOpen(library) && !RecordingEngine.isRunning) RecordingKeys.forgetOld(context, library)
        } catch (e: Exception) {
            // The next login goes on
            android.util.Log.w("SealedRecordings", "Some keep the time at which they were made: ${e.javaClass.simpleName}")
        }
    }

    private fun forgetGone(library: RadioDatabase, files: List<File>) {
        val db = library.openHelper.writableDatabase
        for (about in listOf(RENEWED, NAMED, MOVED)) (LibraryRows.all(db, about).keys - files.map { about + it.name }.toSet()).forEach { LibraryRows.remove(db, it) }
    }

    private fun keepNames(library: RadioDatabase, files: List<File>, keys: Keys) {
        val db = library.openHelper.writableDatabase
        val known = LibraryRows.all(db, NAMED).keys
        LibraryRows.put(db, files.filter { NAMED + it.name !in known && !isWritten(it) }.mapNotNull { file ->
            try {
                val meta = SealedFile.Reader(file, keyOf = keys).use { it.meta }
                NAMED + file.name to if (meta.optString("station").isEmpty()) nameOf(library, meta.optString("url")).orEmpty() else ""
            } catch (_: IOException) {
                null
            }
        }.toMap())
    }

    fun setMoved(library: RadioDatabase, files: List<File>) = LibraryRows.put(library.openHelper.writableDatabase, files.associate { MOVED + it.name to "" })

    fun setRenewed(library: RadioDatabase, file: File) = LibraryRows.put(library.openHelper.writableDatabase, mapOf(RENEWED + file.name to ""))

    /** False if it is damaged, for example. It stays as it is then. */
    private fun closeAnew(library: RadioDatabase, file: File, keys: Keys, now: RecordingKeys.Pair): Boolean = try {
        replace(library, file) { copy -> SealedFile.closeAnew(file, copy, keys, now.public, now.private); true }
    } catch (e: IOException) {
        android.util.Log.w("SealedRecordings", "One keeps its old key: ${e.javaClass.simpleName}")
        false
    }

    private fun copyInPlace(library: RadioDatabase, file: File): Boolean = replace(library, file) { copy ->
        file.inputStream().use { input ->
            copy.outputStream().use { out ->
                input.copyTo(out, SealedFile.BLOCK)
                out.fd.sync()
            }
        }
        SealedFile.isSame(file, copy)
    }

    /**
     * Not after [library] was closed: what turns the encryption off then deletes the keys that no file needs, see [keysInUse].
     * @param write false if the copy is not good
     */
    private fun replace(library: RadioDatabase, file: File, write: (File) -> Boolean): Boolean {
        if (file.parentFile!!.usableSpace < file.length() + SPARE_BYTES) return false
        val copy = File(file.path + SealedFile.UNFINISHED)
        try {
            if (!write(copy)) return false
            SealedFile.hideDate(copy)
            LibraryLock.afterStep("recording copied")
            // Not if it was deleted meanwhile
            return synchronized(renewing) { RadioDatabase.isOpen(library) && file.exists() && copy.renameTo(file) }.also { syncFolder(file.parentFile!!) }
        } finally {
            copy.delete()
        }
    }

    /** The library is plain. */
    fun forgetRenewed(context: Context, library: RadioDatabase) {
        LibraryRows.delete(library.openHelper.writableDatabase, RENEWED)
        forgetGone(library, files(context))
    }

    // ===== Reading =====

    /** @property others how many can't be opened: they belong to another library, or are damaged */
    class Found(val recordings: List<KeptRecording>, val others: Int)

    /** What [KeptRecording] can't tell from the name of a file. */
    class Sealed(
        val file: File, val station: String, val startMillis: Long, val format: String, val isSegmented: Boolean,
        /** False if it was cut off with the app. */
        val isWhole: Boolean,
        /** How long it plays, 0 if nobody knows. */
        val millis: Long,
        /** Where it was before it was moved in. Null once it is certainly gone from there. */
        val from: String?
    )

    /** Remembers the keys, because all files usually have the same. */
    private class Keys(private val library: RadioDatabase) : (String) -> PrivateKey? {
        private val known = HashMap<String, PrivateKey?>()
        override fun invoke(id: String) = known.getOrPut(id) { RecordingKeys.keyOf(library, id) }
    }

    private fun library(context: Context): RadioDatabase? = try {
        RadioDatabase.getDatabase(context)
    } catch (_: IllegalStateException) {
        null
    }

    /** @throws IOException if it can't be opened, or the library is locked */
    fun open(context: Context, file: File): SealedFile.Reader = SealedFile.Reader(file, keyOf = Keys(library(context) ?: throw IOException("The library is locked")))

    /** Without those that are being written. Nothing while the library is locked. Not for the main thread. */
    fun list(context: Context): Found {
        val files = files(context)
        val library = (if (files.isEmpty()) null else library(context)) ?: return Found(emptyList(), 0)
        val keys = Keys(library)
        val names = rows(library, NAMED)
        val moved = rows(library, MOVED).keys
        var others = 0
        val recordings = files.mapNotNull { file ->
            if (isWritten(file)) null else try {
                SealedFile.Reader(file, keyOf = keys).use { reader ->
                    // It ended before anything was on the disk
                    if (reader.size == 0L && !reader.isWhole) null.also { delete(file) } else recordingOf(library, file, reader, names[NAMED + file.name], MOVED + file.name in moved)
                }
            } catch (_: Exception) {
                // Not if it was deleted, or the library was closed meanwhile
                if (file.exists() && library.isOpen) others++
                null
            }
        }
        return Found(recordings, others)
    }

    /** Nothing if the library was closed meanwhile. */
    private fun rows(library: RadioDatabase, about: String): Map<String, String> = try {
        LibraryRows.all(library.openHelper.readableDatabase, about)
    } catch (_: Exception) {
        emptyMap()
    }

    private fun recordingOf(library: RadioDatabase, file: File, reader: SealedFile.Reader, name: String?, isMoved: Boolean): KeptRecording {
        val meta = reader.meta
        val url = meta.optString("url")
        val format = meta.optString("format", "mp3")
        // One that began while the library was locked knows only the address
        val station = meta.optString("station").ifEmpty { name?.ifEmpty { null } ?: nameOf(library, url) ?: Uri.parse(url).host.orEmpty() }
        val start = meta.optLong("start")
        return KeptRecording(
            Uri.fromFile(file), "${RecordingEngine.nameOf(station, start)}.$format", RecordingFormat.mimeType(format), reader.size, start,
            Sealed(file, station, start, format, meta.optBoolean("segmented"), reader.isWhole, reader.millis, meta.optString("from").takeUnless { it.isEmpty() || isMoved })
        )
    }

    /** Empty if the library is locked, or does not know it. */
    fun nameNow(url: String): String = try {
        RadioDatabase.openOrNull()?.let { nameOf(it, url) }.orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun nameOf(library: RadioDatabase, url: String): String? =
        library.openHelper.readableDatabase.query("SELECT name FROM radio_stations WHERE streamUrl = ? LIMIT 1", arrayOf(url))
            .use { if (it.moveToFirst()) it.getString(0) else null }
}

/** Puts recordings into [SealedRecordings]. Needs neither a permission nor the open library. */
internal class SealedStore(private val context: Context, private val session: RecordingSession) : RecordingStore {
    private var isFirst = true

    override fun create(name: String, format: String, segmented: Boolean): RecordingFile {
        val key = RecordingKeys.toSeal(context) ?: throw failure()
        val start = if (isFirst) session.startedAtMillis else System.currentTimeMillis()
        val lengthBefore = session.recordedMillis()
        // A scheduled one never gets the name, because its copy is outside of the library
        val station = session.stationName.ifEmpty { SealedRecordings.nameNow(session.source.station.url) }
        val open = try {
            SealedRecordings.begin(
                context, key, SealedRecordings.metaOf(station, session.source.station.url, format, segmented, start), isRecording = true
            )
        } catch (e: IOException) {
            throw failure(e)
        }
        isFirst = false
        return object : RecordingFile {
            override val isBuffered = true
            override val stream = object : OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) = open.writer.write(b, off, len)
                override fun close() = open.writer.finish(session.recordedMillis() - lengthBefore)
            }

            override fun sizeOf(written: Long) = open.writer.bytes

            /** Its name says nothing, and whoever sees it can't do anything with it. */
            override fun keep(): String {
                open.close(keeps = true)
                return ""
            }

            override fun discard() = open.close(keeps = false)
        }
    }

    private fun failure(cause: Exception? = null) = RecordingWriteException(RecordingError(R.string.recording_error_cannot_create_file), cause)
}
