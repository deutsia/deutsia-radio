package com.opensource.i2pradio.ui.library

import android.content.Context
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.ui.PreferencesHelper

/**
 * What the library shows now, for the screen and for whoever skips through it. The words of a
 * search belong to it, but they are kept only as long as the app runs.
 */
object LibraryChoice {
    @Volatile private var query = ""

    fun get(context: Context): LibraryView = PreferencesHelper.getLibraryView(context).copy(query = query)

    fun forget() {
        query = ""
    }

    fun set(context: Context, view: LibraryView) {
        query = view.query
        if (view.copy(query = "") != PreferencesHelper.getLibraryView(context)) PreferencesHelper.setLibraryView(context, view)
    }
}
