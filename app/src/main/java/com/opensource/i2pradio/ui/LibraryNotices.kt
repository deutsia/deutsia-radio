package com.opensource.i2pradio.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.opensource.i2pradio.R
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.Leftovers
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryNotice
import com.opensource.i2pradio.utils.OpenCopies
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

/** What the user has to know or decide about the library once it is open. */
internal class LibraryNotices(private val activity: AppCompatActivity) {
    private var shown: AlertDialog? = null

    private var search: Job? = null

    /** What is still being done after an answer. */
    private val answers = mutableListOf<Job>()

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
        if (search?.isActive == true) return
        if (isAsked) return askAboutOpenCopies()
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
        val first = found.firstOrNull() ?: return askAboutOpenCopies()
        val app = activity.applicationContext
        fun answer(work: suspend () -> Unit) {
            answers += appScope.launch(Dispatchers.IO) {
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
            Choice(R.string.library_found_later) { it.dismiss(); isAsked = true; askAboutOpenCopies() }
        ), isCancelable = false)
    }

    /** The library is encrypted, but something else on this phone is not. */
    private fun askAboutOpenCopies() {
        val app = activity.applicationContext
        search = activity.lifecycleScope.launch {
            // What was added or deleted just now is no copy any more
            answers.joinAll()
            answers.clear()
            val copies = withContext(Dispatchers.IO) { if (LibraryLock.isEncrypted(app)) OpenCopies.undecided(app) else emptyList() }
            if (copies.isEmpty() || activity.isFinishing || activity.isDestroyed) return@launch
            shown = showOpenCopies(
                activity, onDelete = { appScope.launch(Dispatchers.IO) { OpenCopies.delete(app, copies) } }, onKeep = { OpenCopies.keep(app, copies) }
            )
        }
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

/** @param onCancel null if there is nothing to cancel */
internal fun showOpenCopies(context: Context, onDelete: () -> Unit, onKeep: () -> Unit, onCancel: (() -> Unit)? = null): AlertDialog = showChoices(
    context, R.string.library_open_copy_title, context.getString(R.string.library_open_copy_message), listOfNotNull(
        Choice(R.string.library_open_copy_delete) { it.dismiss(); onDelete() },
        Choice(R.string.library_open_copy_keep) { it.dismiss(); onKeep() },
        onCancel?.let { Choice(android.R.string.cancel) { dialog -> dialog.cancel() } }
    ), isCancelable = onCancel != null
).apply { if (onCancel != null) setOnCancelListener { onCancel() } }
