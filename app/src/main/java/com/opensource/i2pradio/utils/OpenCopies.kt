package com.opensource.i2pradio.utils

import android.content.Context
import com.opensource.i2pradio.data.RadioDatabase
import java.io.File
import java.io.IOException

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
            LibraryLock.keptFolders(context).flatMap { it.listFiles().orEmpty().toList() }.filter { it.name.startsWith(library.name) }
    }

    /** False if there is no copy of any kind, as for nearly everybody. */
    fun mayExist(context: Context): Boolean = candidates(context).isNotEmpty()

    fun find(context: Context): List<File> = candidates(context).filter {
        try {
            isOpen(it)
        } catch (e: IOException) {
            android.util.Log.w("OpenCopies", "${it.name} can't be read", e)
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
