package com.opensource.i2pradio.ui.shell

/** One of the places at the bottom of the screen, as the shell around it sees it. */
interface Place {
    /** How far the place is scrolled down, in pixels. The strip above folds with it. */
    val scrolledBy: Int

    fun scrollToTop()

    /** Whether [goBack] would do something. If not, back leads to the library. */
    val canGoBack: Boolean

    /** Leave what was opened on top of this place, such as results. False if there is nothing. */
    fun goBack(): Boolean

    /** While its own buttons need the lower edge of the screen. */
    val hidesDock: Boolean get() = false

    /** A password is typed there, so no picture of it may be made. */
    val isSecret: Boolean get() = false

    /** Search for these words. */
    fun find(words: String) = Unit
}
