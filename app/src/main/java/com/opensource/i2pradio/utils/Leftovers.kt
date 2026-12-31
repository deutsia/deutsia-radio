package com.opensource.i2pradio.utils

import android.content.Context
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import java.io.File
import java.io.IOException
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

    fun namesOf(library: File): List<String> = listOf(DECRYPTED, ENCRYPTED, REKEYED).map { library.name + it }

    fun of(library: File): List<File> = namesOf(library).map { File(library.parentFile, it) }.filter { it.length() > 0 }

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

    /**
     * The library is decrypted, so nothing would open the copy any more. A plain one takes its place, under the same name:
     * under another one there may be a second copy.
     * @throws java.io.IOException or whatever else is wrong. The copy still needs its key then.
     */
    fun decrypt(library: File, leftover: LeftoverKey, libraryKey: ByteArray) {
        val file = File(library.parentFile, leftover.file)
        if (LibraryFile.kindOf(file) != LibraryFile.Kind.ENCRYPTED) return
        val key = open(leftover, libraryKey)
        val unfinished = LibraryFile.unfinished(library)
        try {
            CipherFile.copy(file, key, unfinished, null)
            // Written back already
            LibraryFile.deleteJournals(file)
            if (!unfinished.renameTo(file)) throw IOException("${file.name} can't be replaced")
            syncFolder(library.parentFile!!)
        } finally {
            key.fill(0)
            LibraryFile.deleteWithJournals(unfinished)
        }
    }

    /** A copy, and what the library lacks of it. */
    class Found(
        val file: File,
        /** It is not encrypted. */
        val isOpen: Boolean,
        val stations: List<RadioStation>,
        /** The library has these too, but without the proxy or the login that they have here. */
        val withSettings: List<RadioStation> = emptyList(),
        /** Stations of the library that are only liked here. */
        val liked: List<Long> = emptyList()
    )

    /**
     * Look into the copies that can be opened, and delete those that hold nothing new. The library must be open.
     * The order of the stations and the list of visited ones don't count as new: nobody could add them to another library.
     * One that can't be opened is kept, and nobody is asked about it.
     */
    suspend fun find(context: Context): List<Found> {
        val library = context.getDatabasePath(RadioDatabase.NAME)
        val files = of(library)
        if (files.isEmpty()) return emptyList()
        val known = RadioDatabase.getDatabase(context).radioDao().getAllStationsSync().groupBy { it.streamUrl to it.name }
        val leftover = LibraryLock.leftover(context)
        return files.mapNotNull { file ->
            try {
                val isOpen = LibraryFile.kindOf(file) == LibraryFile.Kind.PLAIN
                val stations = if (isOpen) stationsOf(context, file, null) else {
                    val wrapped = leftover?.takeIf { it.file == file.name } ?: return@mapNotNull null
                    val libraryKey = LibraryLock.keyFor(context) ?: return@mapNotNull null
                    val key = open(wrapped, libraryKey)
                    try { stationsOf(context, file, key) } finally { key.fill(0); libraryKey.fill(0) }
                }
                val missing = stations.filter { (it.streamUrl to it.name) !in known }
                val withSettings = stations.filter { station ->
                    hasSettings(station) && known[station.streamUrl to station.name]?.none { hasSameSettings(context, station, it) } == true
                }
                val liked = stations.filter { it.isLiked }.mapNotNull { station ->
                    known[station.streamUrl to station.name]?.takeIf { same -> same.none { it.isLiked } }?.first()?.id
                }
                if (missing.isEmpty() && withSettings.isEmpty() && liked.isEmpty()) {
                    delete(context, file)
                    null
                } else Found(file, isOpen, missing, withSettings, liked)
            } catch (e: Exception) {
                android.util.Log.w("Leftovers", "${file.name} can't be opened. It is kept.: ${e.javaClass.simpleName}")
                null
            }
        }
    }

    private fun hasSettings(station: RadioStation) = with(station) {
        useProxy || getProxyTypeEnum() != ProxyType.NONE || proxyHost.isNotEmpty() || proxyUsername.isNotEmpty() || proxyPassword.isNotEmpty()
    }

    private fun hasSameSettings(context: Context, one: RadioStation, other: RadioStation): Boolean {
        fun settingsOf(station: RadioStation) = with(station) {
            listOf(useProxy, proxyType, proxyHost, proxyPort, customProxyProtocol, proxyUsername, proxyAuthType,
                proxyDnsResolution, proxyConnectionTimeout, proxyBypassLocalAddresses)
        }
        // Each is encrypted in its own way. One that can't be read is not the same.
        fun passwordOf(station: RadioStation) = RadioStationPasswordHelper.getPasswordOrNull(context, station).orEmpty()
        return settingsOf(one) == settingsOf(other) &&
            (one.proxyPassword == other.proxyPassword || passwordOf(one).let { it.isNotEmpty() && it == passwordOf(other) })
    }

    /** Room brings the copy to the version of today, whichever it had. */
    private suspend fun stationsOf(context: Context, file: File, key: ByteArray?): List<RadioStation> {
        val database = RadioDatabase.openOther(context, file.name, key)
        return try { database.radioDao().getAllStationsSync() } finally { database.close() }
    }

    /**
     * All of them or none. Only then the copy is deleted. A station with other settings comes beside the one that is there:
     * only the user knows which is right.
     */
    suspend fun add(context: Context, found: Found) {
        val library = RadioDatabase.getDatabase(context).radioDao()
        found.liked.forEach { library.setLiked(it, true) }
        library.insertStations((found.stations + found.withSettings).map { it.copy(id = 0) })
        delete(context, found.file)
    }

    fun delete(context: Context, file: File) {
        LibraryFile.deleteWithJournals(file)
        LibraryLock.forgetLeftover(context, file.name)
    }
}
