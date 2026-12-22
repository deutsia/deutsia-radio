package com.opensource.i2pradio.ui.shell

import android.view.View
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView

/** One of the places of the bottom bar. It keeps the old fragments free of the shell around them. */
interface Place {
    /** What scrolls at the moment, if that is a view. Null before there is one. */
    val scroller: View? get() = null

    /** How far the place is scrolled down, in pixels. The strip above folds with it. */
    val scrolledBy: Int
        get() = scroller.let { if (it is RecyclerView) it.computeVerticalScrollOffset() else it?.scrollY ?: 0 }

    fun scrollToTop() {
        when (val list = scroller) {
            is RecyclerView -> list.scrollToPosition(0)
            is NestedScrollView -> list.smoothScrollTo(0, 0)
            is ScrollView -> list.smoothScrollTo(0, 0)
        }
    }

    /** Whether [goBack] would do something. Only the library has to say so: from the others back leads there. */
    val canGoBack: Boolean get() = false

    /** Leave what was opened on top of this place, such as results. False if there is nothing. */
    fun goBack(): Boolean = false

    /** While its own buttons need the lower edge of the screen. */
    val hidesDock: Boolean get() = false

    /** Search for these words. */
    fun find(words: String) = Unit
}
