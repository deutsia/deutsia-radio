package com.opensource.i2pradio.utils

import android.content.Context
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.recording.SealedRecordings
import java.io.File
import java.io.IOException
import org.json.JSONObject

/**
 * Copies of the library on this phone that are not encrypted: one that was put aside with "Start a new library", or that an old
 * version has left. Turning encryption on does not touch them, so the user has to know of them. Only the user has one deleted.
 *
 * Reads whole files. Not on the main thread, except [mayExist].
 */
internal object OpenCopies {
    private const val PREFERENCES = "DeutsiaRadioPrefs"
    private const val KEY_KEPT = "open_copies_kept"
    private const val BLOCK = 64 * 1024

    private val JOURNAL = Regex("-(wal|shm|journal)$")

    /** Found in every library with stations, also in a damaged one. In an encrypted file they don't come up by chance. */
    private val TELLTALES = listOf("CREATE TABLE", "http://", "https://")

    private fun libraryOf(context: Context) = context.getDatabasePath(RadioDatabase.NAME)

    /** Encrypted ones too, and the journals of all. */
    private fun candidates(context: Context): List<File> {
        val library = libraryOf(context)
        val leftovers = Leftovers.namesOf(library)
        return library.parentFile!!.listFiles().orEmpty().filter { it.name.replace(JOURNAL, "") in leftovers } +
            LibraryLock.keptFolders(context).flatMap { it.listFiles().orEmpty().toList() }
                .filter { it.name.startsWith(library.name) && !it.name.endsWith(SealedFile.ENDING) && !it.name.endsWith(SealedFile.UNFINISHED) }
    }

    /** False if there is no copy of any kind, as for nearly everybody. */
    fun mayExist(context: Context): Boolean = candidates(context).isNotEmpty()

    fun find(context: Context): List<File> = candidates(context).filter {
        try {
            isOpen(it)
        } catch (e: IOException) {
            android.util.Log.w("OpenCopies", "${it.name} can't be read: ${e.javaClass.simpleName}")
            false
        }
    }

    /** Those the user has not decided to [keep]. @param except copies that something else is asked about */
    fun undecided(context: Context, except: List<File> = emptyList()): List<File> {
        val kept = preferences(context).getStringSet(KEY_KEPT, null).orEmpty()
        return find(context).filter { nameOf(it) !in kept && copyOf(it) !in except }
    }

    fun keep(context: Context, files: List<File>) {
        preferences(context).edit().putStringSet(KEY_KEPT, preferences(context).getStringSet(KEY_KEPT, null).orEmpty() + files.map(::nameOf)).apply()
    }

    /** The name of a copy has its date, which tells when the app was used with it. @return the rest */
    private fun forgetGone(context: Context): Set<String> {
        val kept = preferences(context).getStringSet(KEY_KEPT, null).orEmpty()
        val rest = kept intersect candidates(context).map(::nameOf).toSet()
        if (rest.isEmpty()) { if (kept.isNotEmpty()) preferences(context).edit().remove(KEY_KEPT).commit() }
        else if (rest != kept) preferences(context).edit().putStringSet(KEY_KEPT, rest).commit()
        return rest
    }

    // ===== Kept, but encrypted =====

    private fun sealedOnes(context: Context) = (listOf(libraryOf(context).parentFile!!) + LibraryLock.keptFolders(context))
        .flatMap { it.listFiles().orEmpty().toList() }.filter { it.name.startsWith(RadioDatabase.NAME) && it.name.endsWith(SealedFile.ENDING) }

    /** The ids of the keys that they are closed with. Null if nobody can tell now. */
    fun keysInUse(context: Context): Set<String>? = try {
        (listOf(libraryOf(context).parentFile!!) + LibraryLock.keptFolders(context)).flatMapTo(HashSet()) { folder ->
            (folder.listFiles() ?: throw IOException("It can't be read")).filter { it.name.endsWith(SealedFile.ENDING) }.mapNotNull(SealedFile::idOf)
        }
    } catch (e: IOException) {
        android.util.Log.w("OpenCopies", "All keys stay: ${e.javaClass.simpleName}")
        null
    }

    /**
     * Those that the user wants to [keep], also from before there was this. A copy goes together with its journals, which can have its
     * newest stations. What fails stays as it is, and the next login tries again.
     *
     * One at a time, or one could give its name to a file that the other has only begun. Neither [unseal] nor [delete] may wait for this:
     * they can hold the file of the library, and there is nothing to seal without an open one.
     *
     * @param except copies that something else is asked about
     */
    @Synchronized
    fun seal(context: Context, except: List<File>) {
        val library = RadioDatabase.openOrNull() ?: return
        if (!LibraryLock.isEncrypted(context)) return
        val kept = forgetGone(context)
        val copies = find(context).filter { nameOf(it) in kept }.map(::copyOf).distinct() - except.toSet()
        for (copy in copies) try {
            val key = RecordingKeys.ensure(context, library, { RadioDatabase.isOpen(library) }) ?: return
            val files = listOf(copy, File("${copy.path}-wal"), File("${copy.path}-journal")).filter { it.exists() }
            for (file in files) SealedFile.seal(file, File(file.path + SealedFile.ENDING), key.public, key.private, JSONObject().put("name", file.name))
            if (!RadioDatabase.isOpen(library)) return
            LibraryLock.afterStep("copies sealed")
            files.forEach { it.delete() }
            File("${copy.path}-shm").delete()
            LibraryLock.afterStep("open copies gone")
            forgetGone(context)
        } catch (e: Exception) {
            android.util.Log.w("OpenCopies", "A copy stays as it is: ${e.javaClass.simpleName}")
        }
    }

    /**
     * [library] is plain now, so they can be as well.
     * @return false if one is left that a key of [library] opens
     */
    fun unseal(context: Context, library: RadioDatabase): Boolean {
        var isDone = true
        for (sealed in sealedOnes(context)) try {
            val file = File(sealed.path.removeSuffix(SealedFile.ENDING))
            SealedFile.unseal(sealed, file) { RecordingKeys.keyOf(library, it) }
            keep(context, listOf(file))
            sealed.delete()
        } catch (_: SealedFile.NoKeyException) {
            // Of a library that was put aside
        } catch (e: Exception) {
            isDone = false
            android.util.Log.w("OpenCopies", "A copy stays sealed: ${e.javaClass.simpleName}")
        }
        return isDone
    }

    /**
     * A library that was put aside can have the only keys of recordings. They are of no use to anybody who can't read it already, so
     * the open library gets them before anybody is asked whether the copy should go.
     * @return how many recordings can't be opened all the same
     */
    fun takeKeys(context: Context, files: List<File>): Int {
        val library = RadioDatabase.openOrNull()
        if (library != null) for (copy in files.map(::copyOf).distinct()) try {
            if (LibraryFile.kindOf(copy) == LibraryFile.Kind.PLAIN) RecordingKeys.take(library, CipherFile.rowsOf(copy, RecordingKeys.KEY))
        } catch (e: Exception) {
            android.util.Log.w("OpenCopies", "No keys in ${copy.name}: ${e.javaClass.simpleName}")
        }
        return SealedRecordings.list(context).others
    }

    fun delete(context: Context, files: List<File>) {
        val folder = libraryOf(context).parentFile!!
        for (file in files) {
            val copy = copyOf(file)
            if (copy.parentFile == folder) Leftovers.delete(context, copy) else LibraryFile.deleteWithJournals(copy)
        }
        // The copies of the settings are of no use without a library
        files.mapNotNull { it.parentFile }.distinct().filter { it != folder }.forEach { kept ->
            if (kept.listFiles().orEmpty().none { it.name.startsWith(RadioDatabase.NAME) }) kept.deleteRecursively()
        }
        forgetGone(context)
    }

    private fun preferences(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /** What a journal belongs to, or the copy itself. */
    private fun copyOf(file: File) = File(file.parentFile, file.name.replace(JOURNAL, ""))

    /** Another copy can get the name of one that was kept. */
    private fun nameOf(file: File) = "${file.parentFile?.name}/${file.name}/${file.lastModified()}"

    /** A damaged library no longer has to begin like one, and one that was half written has no end. */
    private fun isOpen(file: File): Boolean {
        if (LibraryFile.kindOf(file) == LibraryFile.Kind.PLAIN) return true
        val overlap = TELLTALES.maxOf { it.length } - 1
        val buffer = ByteArray(overlap + BLOCK)
        var kept = 0
        file.inputStream().use {
            while (true) {
                val count = it.read(buffer, kept, BLOCK)
                if (count < 0) return false
                val text = String(buffer, 0, kept + count, Charsets.ISO_8859_1)
                if (TELLTALES.any(text::contains)) return true
                val end = kept + count
                kept = minOf(overlap, end)
                buffer.copyInto(buffer, 0, end - kept, end)
            }
        }
    }
}
