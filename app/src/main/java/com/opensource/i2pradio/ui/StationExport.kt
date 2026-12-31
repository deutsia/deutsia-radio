package com.opensource.i2pradio.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.util.StationImportExport
import com.opensource.i2pradio.util.StationImportExport.FileFormat
import com.opensource.i2pradio.util.appScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Write the library to a file. It must not be locked. Goes on if the screen goes. */
internal fun exportStations(screen: Context, uri: Uri, format: FileFormat) {
    val app = screen.applicationContext
    // The app's context does not have the language chosen in the app.
    val texts = screen.resources
    appScope.launch(Dispatchers.IO) {
        try {
            // An import gives the stations the order they have in the file.
            val stations = RadioRepository(app).getStationsByCustomOrderSync()
            if (stations.isEmpty()) {
                showToast(app, texts.getString(R.string.no_stations_to_export), isFailure = true)
                return@launch
            }

            val output = openEmpty(app, uri) ?: throw IOException("No access to the file")
            val missing = output.use {
                when (format) {
                    FileFormat.CSV -> StationImportExport.exportToCsv(app, stations, it)
                    FileFormat.JSON -> StationImportExport.exportToJson(app, stations, it)
                    FileFormat.M3U -> StationImportExport.exportToM3u(app, stations, it)
                    FileFormat.PLS -> StationImportExport.exportToPls(app, stations, it)
                }
            }
            val done = texts.getString(R.string.exported_stations_success, stations.size, format.displayName)
            if (missing == 0) showToast(app, done)
            else showToast(app, done + "\n" + texts.getQuantityString(R.plurals.exported_pictures_missing, missing, missing), Toast.LENGTH_LONG, isFailure = true)
        } catch (e: Throwable) {
            if (e !is Exception && e !is OutOfMemoryError) throw e
            // A library that was closed meanwhile also throws a CancellationException. Nobody may
            // believe then that there is a backup.
            currentCoroutineContext().ensureActive()
            Log.e("StationExport", "Export failed: ${e.javaClass.simpleName}")
            showToast(app, texts.getString(R.string.export_error_message, e.message), Toast.LENGTH_LONG, isFailure = true)
        }
    }
}

/** With "w" alone, the end of a longer file that is replaced can stay in it. */
private fun openEmpty(app: Context, uri: Uri) = try {
    app.contentResolver.openOutputStream(uri, "wt")
} catch (e: Exception) {
    // Not every app that keeps files knows this mode.
    app.contentResolver.openOutputStream(uri, "w")
}

/** Also after a screen is gone, so not with its context. What went wrong is told even if the user wants no short messages. */
internal suspend fun showToast(app: Context, message: String, duration: Int = Toast.LENGTH_SHORT, isFailure: Boolean = false) {
    if (!isFailure && PreferencesHelper.isToastMessagesDisabled(app)) return
    withContext(Dispatchers.Main) { Toast.makeText(app, message, duration).show() }
}
