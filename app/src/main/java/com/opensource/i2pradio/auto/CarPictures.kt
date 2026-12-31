package com.opensource.i2pradio.auto

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.playback.StationPictures
import com.opensource.i2pradio.util.FirstLogos
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/**
 * The pictures of the stations for the car: the drawn plate, or the logo on its tile.
 *
 * The car app and the media session load what they are given themselves, past Tor and every proxy
 * of this app. So they never get the address of a logo, only one that leads here, and this app
 * loads the logo over the route that it has in the app.
 */
class CarPictures : ContentProvider() {

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context!!
        val caller = Binder.getCallingUid()
        if (caller != Process.myUid() && caller !in guests) throw SecurityException("Only for a connected car app")
        if (mode != "r") throw SecurityException("Read only")
        val station = uri.lastPathSegment?.toLongOrNull()?.let(CarNumbers::stationOf)?.let { station(context, it) }
        if (station == null || !AndroidAutoProxyHttp.isAllowed(context, station)) throw FileNotFoundException("No picture")
        val picture = runBlocking {
            station.coverArtUri?.takeIf { it.isNotBlank() }?.let { logo ->
                withTimeoutOrNull(LOGO_TIMEOUT_MS) { StationPictures.logo(context, logo, station.logoOwner()) }
            }
        } ?: StationPictures.plate(context, station)
        return if (LibraryLock.isEncrypted(context)) pipe(uri, picture) else file(context, picture)
    }

    /** Nothing of the picture is ever on the disk. */
    private fun pipe(uri: Uri, picture: Bitmap): ParcelFileDescriptor = openPipeHelper(uri, "image/png", null, picture) { out, _, _, _, it ->
        // Ends with an error if the car has read enough
        ParcelFileDescriptor.AutoCloseOutputStream(out).use { stream -> it!!.compress(Bitmap.CompressFormat.PNG, 100, stream) }
    }

    /** The file has no name any more when it is handed over, so nothing of it stays behind. */
    private fun file(context: Context, picture: Bitmap): ParcelFileDescriptor {
        val file = File.createTempFile("car", null, context.cacheDir)
        try {
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            file.delete()
        }
    }

    /** Null also while an encrypted library is locked. */
    private fun station(context: Context, id: Long): RadioStation? = try {
        runBlocking { RadioDatabase.getDatabase(context).radioDao().getStationById(id) }
    } catch (e: IllegalStateException) {
        null
    }

    override fun getType(uri: Uri) = "image/png"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        /** The car waits for it, and it must not wait long. */
        private const val LOGO_TIMEOUT_MS = 5_000L

        /** The apps that are connected to [DeutsiaMediaLibraryService]. */
        internal val guests: MutableSet<Int> = ConcurrentHashMap.newKeySet()

        /** The address changes with the picture, because the car app keeps what it has loaded. */
        fun uriOf(context: Context, station: RadioStation): Uri = Uri.Builder()
            .scheme("content").authority("${context.packageName}.carpictures")
            .appendPath("station").appendPath(CarNumbers.of(context, station.id).toString())
            .appendQueryParameter("v", Integer.toHexString(31 * StationPictures.plateKey(context, station).hashCode() + station.coverArtUri.hashCode() + FirstLogos.wait(context, station.coverArtUri).hashCode()))
            .build()
    }
}
