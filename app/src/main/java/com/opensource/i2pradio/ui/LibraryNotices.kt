package com.opensource.i2pradio.ui

import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.opensource.i2pradio.R
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.Leftovers
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

/** What the user has to know or decide about the library once it is open. */
internal class LibraryNotices(private val activity: AppCompatActivity) {
    private var shown: AlertDialog? = null

    private var search: Job? = null

    fun show() {
        if (shown?.isShowing == true) return
        when (LibraryLock.takeNotice()) {
            LibraryNotice.GONE -> tell(R.string.library_gone)
            LibraryNotice.GONE_WITH_COPY -> tell(R.string.library_gone_copy)
            LibraryNotice.NEW -> tell(R.string.library_new_done)
            null -> askAboutLeftovers()
        }
    }

    private fun tell(text: Int) {
        shown = MaterialAlertDialogBuilder(activity)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { askAboutLeftovers() }
            .show()
    }

    private fun askAboutLeftovers() {
        if (isAsked || search?.isActive == true) return
        val app = activity.applicationContext
        search = activity.lifecycleScope.launch {
            val found = try {
                withContext(Dispatchers.IO) { Leftovers.find(app) }
            } catch (e: IllegalStateException) {
                // Locked meanwhile. The next login asks.
                return@launch
            }
            if (!activity.isFinishing && !activity.isDestroyed) ask(found)
        }
    }

    private fun ask(found: List<Leftovers.Found>) {
        val first = found.firstOrNull() ?: return
        val app = activity.applicationContext
        fun answer(work: suspend () -> Unit) {
            appScope.launch(Dispatchers.IO) {
                try {
                    work()
                } catch (e: Exception) {
                    android.util.Log.w("LibraryNotices", "The copy stays", e)
                }
            }
            ask(found.drop(1))
        }
        val count = first.stations.size
        val text = listOfNotNull(
            activity.resources.getQuantityString(R.plurals.library_found, count, NumberFormat.getInstance().format(count)).takeIf { count > 0 },
            activity.getString(R.string.library_found_settings).takeIf { first.withSettings.isNotEmpty() || first.liked.isNotEmpty() }
        )
        shown = showChoices(activity, null, text.joinToString("\n\n"), listOf(
            Choice(R.string.library_found_add) { it.dismiss(); answer { Leftovers.add(app, first) } },
            Choice(R.string.library_found_delete) { it.dismiss(); answer { Leftovers.delete(app, first.file) } },
            Choice(R.string.library_found_later) { it.dismiss(); isAsked = true }
        ), isCancelable = false)
    }

    /** The library is locked, or the screen goes. What is not answered is asked again. */
    fun dismiss() {
        search?.cancel()
        shown?.setOnDismissListener(null)
        shown?.dismiss()
        shown = null
    }

    private companion object {
        /** "Later" is the next start of the app. */
        var isAsked = false
    }
}
