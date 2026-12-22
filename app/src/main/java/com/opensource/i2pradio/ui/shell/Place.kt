package com.opensource.i2pradio.ui.shell

import android.view.View

/** One of the places of the bottom bar. It keeps the old fragments free of the shell around them. */
interface Place {
    /** What scrolls at the moment. The strip above folds with it. Null before there is a view. */
    val scroller: View?

    /** Leave what was opened on top of this place, such as results. False if there is nothing. */
    fun goBack(): Boolean = false
}
