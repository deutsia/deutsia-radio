package com.opensource.i2pradio.data

import androidx.annotation.StringRes
import com.opensource.i2pradio.R

/** Why the library can't be opened. Its file is kept as it is, whatever the reason. */
enum class LibraryTrouble(@StringRes val text: Int) {
    /** The key store of the phone does not answer, or no longer has the key. */
    KEY_STORE(R.string.library_trouble_key_store),
    /** The settings say encrypted and the file is not, or the other way round. */
    MISMATCH(R.string.library_trouble_mismatch),
    /** The key file is gone or damaged, see KeyFile. */
    LOCK_LOST(R.string.library_trouble_lock_lost),
    DAMAGED(R.string.library_trouble_damaged),
    /** A newer version of the app has changed it. */
    TOO_NEW(R.string.library_trouble_too_new),
    OTHER(R.string.library_trouble_other)
}

/** An [IllegalStateException], so that whoever can wait for the login can wait for this too. */
class LibraryException(val trouble: LibraryTrouble, cause: Throwable? = null) :
    IllegalStateException("The library can't be opened: $trouble", cause)

/** The library is encrypted and nobody has logged in. */
class LibraryLockedException : IllegalStateException("The library is encrypted and nobody has logged in")
