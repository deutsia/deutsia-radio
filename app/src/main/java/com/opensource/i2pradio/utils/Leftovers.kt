package com.opensource.i2pradio.utils

import android.content.Context
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import java.io.File
import javax.crypto.Cipher

/**
 * Copies of the library that versions up to 1.8.1 have left when they were ended while they encrypted it, decrypted it or
 * changed its password. If the app was opened again after that, it made an empty library beside it, and the copy
 * holds everything. So none is deleted before its stations are in the library or the user says so.
 */
internal object Leftovers {
    private const val DECRYPTED = ".decrypted"
    private const val ENCRYPTED = ".encrypted"
    const val REKEYED = ".rekeyed"

    private val CONTEXT = "deutsia-keys/1/leftover".toByteArray()

    fun of(library: File): List<File> =
        listOf(DECRYPTED, ENCRYPTED, REKEYED).map { File(library.path + it) }.filter { it.length() > 0 }

    /** Keep [key] of [file] in the key file, closed with the key of the library. */
    fun close(file: File, key: ByteArray, libraryKey: ByteArray): LeftoverKey {
        val iv = newSecret().copyOf(12)
        return LeftoverKey(file.name, iv, PasswordSlots.seal(Cipher.ENCRYPT_MODE, libraryKey, iv, key, CONTEXT))
    }

    private fun open(leftover: LeftoverKey, libraryKey: ByteArray): ByteArray =
        PasswordSlots.seal(Cipher.DECRYPT_MODE, libraryKey, leftover.iv, leftover.key, CONTEXT)

    /** The library gets another key. */
    fun rewrap(library: File, leftover: LeftoverKey, from: ByteArray, to: ByteArray): LeftoverKey {
        val key = open(leftover, from)
        return try { close(File(library.parentFile, leftover.file), key, to) } finally { key.fill(0) }
    }

    /** The library is decrypted, so nothing would open the copy any more. A plain one takes its place. */
    fun decrypt(library: File, leftover: LeftoverKey, libraryKey: ByteArray) {
        val file = File(library.parentFile, leftover.file)
        val plain = File(library.path + DECRYPTED)
        if (!file.exists() || plain.exists()) return
        val key = open(leftover, libraryKey)
        val unfinished = LibraryFile.unfinished(library)
        try {
            CipherFile.copy(file, key, unfinished, null)
            if (unfinished.renameTo(plain)) LibraryFile.deleteWithJournals(file)
        } finally {
            key.fill(0)
            LibraryFile.deleteWithJournals(unfinished)
        }
    }

    /** A copy, and what the library lacks of it. */
    class Found(val file: File, val stations: List<RadioStation>)

    /**
     * Look into the copies that can be opened, and delete those that hold nothing new. The library must be open.
     * One that can't be opened is kept, and nobody is asked about it.
     */
    suspend fun find(context: Context): List<Found> {
        val library = context.getDatabasePath(RadioDatabase.NAME)
        val files = of(library)
        if (files.isEmpty()) return emptyList()
        val known = RadioDatabase.getDatabase(context).radioDao().getAllStationsSync().map { it.streamUrl to it.name }.toSet()
        val leftover = LibraryLock.leftover(context)
        return files.mapNotNull { file ->
            try {
                val stations = if (LibraryFile.kindOf(file) == LibraryFile.Kind.PLAIN) stationsOf(context, file, null) else {
                    val wrapped = leftover?.takeIf { it.file == file.name } ?: return@mapNotNull null
                    val libraryKey = LibraryLock.keyFor(context) ?: return@mapNotNull null
                    val key = open(wrapped, libraryKey)
                    try { stationsOf(context, file, key) } finally { key.fill(0); libraryKey.fill(0) }
                }
                val missing = stations.filter { (it.streamUrl to it.name) !in known }
                if (missing.isEmpty()) {
                    delete(context, file)
                    null
                } else Found(file, missing)
            } catch (e: Exception) {
                android.util.Log.w("Leftovers", "${file.name} can't be opened. It is kept.", e)
                null
            }
        }
    }

    /** Room brings the copy to the version of today, whichever it had. */
    private suspend fun stationsOf(context: Context, file: File, key: ByteArray?): List<RadioStation> {
        val database = RadioDatabase.openOther(context, file.name, key)
        return try { database.radioDao().getAllStationsSync() } finally { database.close() }
    }

    /** All of them or none. Only then the copy is deleted. */
    suspend fun add(context: Context, found: Found) {
        RadioDatabase.getDatabase(context).radioDao().insertStations(found.stations.map { it.copy(id = 0) })
        delete(context, found.file)
    }

    fun delete(context: Context, file: File) {
        LibraryFile.deleteWithJournals(file)
        LibraryLock.forgetLeftover(context, file.name)
    }
}
