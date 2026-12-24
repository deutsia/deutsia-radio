package com.opensource.i2pradio.data

import android.content.Context
import com.opensource.i2pradio.ui.PreferencesHelper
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

    /** Whoever turns it off wants nothing to be left. The setting comes first, so that an interrupted deletion is made up for by [tidy]. */
    suspend fun setKept(context: Context, kept: Boolean) {
        PreferencesHelper.setKeepsHistory(context, kept)
        if (!kept) tidy(context)
    }

    /**
     * Deletes what should not be there. Called whenever the library was opened.
     * @throws IllegalStateException if it is locked
     */
    suspend fun tidy(context: Context) {
        if (PreferencesHelper.keepsHistory(context)) return
        DirectoryCache.of(context).clear()
        delete { if (!PreferencesHelper.keepsHistory(context)) RadioDatabase.getDatabase(context).radioDao().forgetPlayed() }
    }
}
