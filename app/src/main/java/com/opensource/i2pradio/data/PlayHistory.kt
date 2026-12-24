package com.opensource.i2pradio.data

import android.content.Context
import android.util.Log
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What the app remembers of playing and browsing, if the user wants that: the stations played from Browse, when each one
 * of the library was played, and the last lists of the directories. The station that waits in the player is not part of it.
 */
object PlayHistory {
    /** Two taps are two writers, and nothing may be written after it was deleted. */
    private val writing = Mutex()

    /** Does nothing if the user does not want it. */
    suspend fun write(context: Context, what: suspend () -> Unit) = withContext(Dispatchers.IO) {
        writing.withLock { if (PreferencesHelper.keepsHistory(context)) what() }
    }

    suspend fun delete(what: suspend () -> Unit) = withContext(Dispatchers.IO) { writing.withLock { what() } }

    /**
     * Whoever turns it off wants nothing to be left, also if it is turned on again at once. The setting comes first, so that
     * an interrupted deletion is made up for by [tidy].
     */
    suspend fun setKept(context: Context, kept: Boolean) = delete {
        PreferencesHelper.setKeepsHistory(context, kept)
        if (!kept) forget(context)
    }

    /**
     * Deletes what should not be there. Called whenever the library was opened.
     * @return false if that was not possible, because the library is locked or the storage is full. The app works all the same,
     *   and the next time tries again.
     */
    suspend fun tidy(context: Context): Boolean = try {
        // Most starts have nothing to wait for.
        if (!PreferencesHelper.keepsHistory(context)) delete { if (!PreferencesHelper.keepsHistory(context)) forget(context) }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("PlayHistory", "The history is still there: ${e.javaClass.simpleName}")
        false
    }

    private suspend fun forget(context: Context) {
        DirectoryCache.of(context).clear()
        RadioDatabase.getDatabase(context).radioDao().forgetPlayed()
    }
}
