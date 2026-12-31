package com.opensource.i2pradio.ui

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.LostChange
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.recording.RecordingMove
import com.opensource.i2pradio.recording.SavedRecordings
import com.opensource.i2pradio.ui.settings.PrivacyModel
import com.opensource.i2pradio.ui.settings.ordinaryText
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.Leftovers
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryNotice
import com.opensource.i2pradio.utils.OpenCopies
import com.opensource.i2pradio.utils.PasswordEncryptionUtil
import com.opensource.i2pradio.utils.RecoveryNews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** What the user has to know or decide about the library once it is open. */
internal class LibraryNotices(private val activity: MainActivity) {
    private var shown: AlertDialog? = null

    private var search: Job? = null

    /** What is still being done after an answer: false if it failed. */
    private val answers = mutableListOf<Deferred<Boolean>>()

    /** Known before it runs: it can start the next one at once, and that has to be the one that [dismiss] ends. */
    private fun look(work: suspend CoroutineScope.() -> Unit) {
        val job = activity.lifecycleScope.launch(start = CoroutineStart.LAZY, block = work)
        search = job
        job.start()
    }

    fun show() {
        if (shown?.isShowing == true) return
        val notice = LibraryLock.takeNotice()
        // It was a change of the library before this one
        if (notice != null) LostChange.told(activity)
        when (notice) {
            LibraryNotice.GONE -> tell(R.string.library_gone)
            LibraryNotice.GONE_WITH_COPY -> tell(R.string.library_gone_copy)
            LibraryNotice.NEW -> tell(R.string.library_new_done)
            null -> tellLostChange()
        }
    }

    /** It waited for this login, and the app was ended before. */
    private fun tellLostChange() {
        val app = activity.applicationContext
        if (!LostChange.isLost(app)) return tellNotEncrypted()
        tell(R.string.library_change_lost) {
            LostChange.told(app)
            tellNotEncrypted()
        }
    }

    private fun tell(text: Int, next: () -> Unit = ::tellOfCode) {
        shown = MaterialAlertDialogBuilder(activity)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { next() }
            .show()
    }

    /** The app was ended while it encrypted the library. A login alone would look as if that was done. */
    private fun tellNotEncrypted() {
        val app = activity.applicationContext
        if (PrivacyModel.isEncrypting || !PreferencesHelper.isEncryptionAsked(app)) return tellWhatMoved()
        if (LibraryLock.isEncrypted(app)) {
            PreferencesHelper.setEncryptionAsked(app, false)
            return tellWhatMoved()
        }
        shown = showChoices(activity, R.string.enc_unfinished_title, activity.getString(R.string.enc_unfinished), listOf(
            Choice(R.string.enc_unfinished_now) { it.dismiss(); PreferencesHelper.setEncryptionAsked(app, false); activity.openEncryption() },
            Choice(R.string.sch_not_now) { it.dismiss(); PreferencesHelper.setEncryptionAsked(app, false); tellWhatMoved() }
        ), isCancelable = false)
    }

    /** Once after an update from a version that looked different. New users never see it. */
    private fun tellWhatMoved() {
        if (!PreferencesHelper.hasToTellWhatMoved(activity)) return tellOfCode()
        val text = activity.getString(R.string.moved_text, *listOf(R.string.player_sleep, R.string.player_sound, R.string.lib_show_sort, R.string.lib_your_order).map(activity::getString).toTypedArray())
        shown = showChoices(activity, R.string.moved_title, text, listOf(Choice(android.R.string.ok) {
            it.dismiss()
            PreferencesHelper.toldWhatMoved(activity)
            tellOfCode()
        }), isCancelable = false)
    }

    /** Somebody else could have made or used the recovery code, so the next login says it, once. */
    private fun tellOfCode() {
        val app = activity.applicationContext
        val news = LibraryLock.news(app) ?: return offerFinger()
        if (news.what != RecoveryNews.What.USED) return tellOfCode(news, false)
        if (search?.isActive == true) return
        look {
            val hasLost = try {
                withContext(Dispatchers.IO) { hasLostLogins(app) }
            } catch (e: IllegalStateException) {
                // Locked meanwhile. The next login says it.
                return@look
            }
            if (!activity.isFinishing && !activity.isDestroyed) tellOfCode(news, hasLost)
        }
    }

    /** The code opens the library. The key of the logins for the proxies is only on the phone that has encrypted them. */
    private suspend fun hasLostLogins(app: Context): Boolean {
        PasswordEncryptionUtil.lookAgain(app)
        return PreferencesHelper.getCustomProxyPasswordOrNull(app) == null || RadioDatabase.getDatabase(app).radioDao().getAllStationsSync()
            .any { it.proxyPassword.isNotEmpty() && RadioStationPasswordHelper.getPasswordOrNull(app, it) == null }
    }

    private fun tellOfCode(news: RecoveryNews, hasLostLogins: Boolean) {
        val app = activity.applicationContext
        fun known() {
            appScope.launch(Dispatchers.IO) { LibraryLock.forgetNews(app, news) }
        }
        val locale = activity.resources.configuration.locales[0]
        val at = DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, locale).format(Date(news.at))
        val text = activity.getString(
            when (news.what) {
                RecoveryNews.What.MADE -> R.string.rcv_told_made
                RecoveryNews.What.REPLACED -> R.string.rcv_told_replaced
                RecoveryNews.What.USED -> R.string.rcv_told_used
            }, at
        ) + if (hasLostLogins) "\n\n" + activity.getString(R.string.rcv_told_logins) else ""
        val choices = if (news.what == RecoveryNews.What.USED) listOf(
            Choice(R.string.rcv_replace) { it.dismiss(); known(); activity.openRecovery() },
            Choice(R.string.library_found_later) { it.dismiss(); known(); offerFinger() }
        ) else listOf(Choice(android.R.string.ok) { it.dismiss(); known(); offerFinger() })
        shown = showChoices(activity, R.string.rcv_title, text, choices, isCancelable = false)
    }

    /** A new key of the library ends what a finger opened. It is only turned on again by the user, with the password. */
    private fun offerFinger() {
        val app = activity.applicationContext
        if (!LibraryLock.offersFinger(app) || !BiometricAuthManager.isBiometricAvailable(app)) return askAboutLeftovers()
        fun answered() {
            appScope.launch(Dispatchers.IO) { LibraryLock.forgetOffer(app) }
        }
        shown = showChoices(activity, R.string.fin_offer_title, activity.getString(R.string.fin_offer), listOf(
            Choice(R.string.fin_button) { it.dismiss(); answered(); activity.openFinger() },
            Choice(R.string.sch_not_now) { it.dismiss(); answered(); askAboutLeftovers() }
        ), isCancelable = false)
    }

    private fun askAboutLeftovers() {
        if (search?.isActive == true) return
        if (isAsked) return askAboutOpenCopies()
        val app = activity.applicationContext
        look {
            // If one of them failed, its copy is found again
            answers.awaitAll()
            answers.clear()
            val found = try {
                withContext(Dispatchers.IO) { Leftovers.find(app) }
            } catch (e: IllegalStateException) {
                // Locked meanwhile. The next login asks.
                return@look
            }
            unanswered = found.map { it.file }
            if (!activity.isFinishing && !activity.isDestroyed) ask(found)
        }
    }

    private fun ask(found: List<Leftovers.Found>) {
        val first = found.firstOrNull() ?: return askAboutOpenCopies()
        val app = activity.applicationContext
        fun answer(work: suspend () -> Unit) {
            answers += appScope.async(Dispatchers.IO) {
                try {
                    work()
                    true
                } catch (e: Exception) {
                    android.util.Log.w("LibraryNotices", "The copy stays: ${e.javaClass.simpleName}")
                    false
                }
            }
            ask(found.drop(1))
        }
        val count = first.stations.size
        val text = listOfNotNull(
            activity.resources.getQuantityString(R.plurals.library_found, count, NumberFormat.getInstance().format(count)).takeIf { count > 0 },
            activity.getString(R.string.library_found_settings).takeIf { first.withSettings.isNotEmpty() || first.liked.isNotEmpty() }
        )
        // Its own question does not come as long as this one has no answer
        val title = R.string.library_open_copy_title.takeIf { first.isOpen && LibraryLock.isEncrypted(app) }
        shown = showChoices(activity, title, text.joinToString("\n\n"), listOf(
            Choice(R.string.library_found_add) { it.dismiss(); answer { Leftovers.add(app, first) } },
            Choice(R.string.library_found_delete) { it.dismiss(); answer { Leftovers.delete(app, first.file) } },
            Choice(R.string.library_found_later) { it.dismiss(); isAsked = true; askAboutOpenCopies() }
        ), isCancelable = false)
    }

    /** The library is encrypted, but something else on this phone is not. */
    private fun askAboutOpenCopies() {
        val app = activity.applicationContext
        look {
            // What was added or deleted just now is no copy any more
            val hasFailed = false in answers.awaitAll()
            answers.clear()
            if (activity.isFinishing || activity.isDestroyed) return@look
            if (hasFailed) return@look tell(R.string.library_found_failed) { askAboutOpenCopies() }
            val copies = withContext(Dispatchers.IO) { if (LibraryLock.isEncrypted(app)) OpenCopies.undecided(app, except = unanswered) else emptyList() }
            // Those that were kept before
            appScope.launch(Dispatchers.IO) { OpenCopies.seal(app, except = unanswered) }
            if (activity.isFinishing || activity.isDestroyed) return@look
            if (copies.isEmpty()) return@look askAboutOldLocks()
            val others = withContext(Dispatchers.IO) { OpenCopies.takeKeys(app, copies) }
            val text = listOfNotNull(R.string.library_open_copy_message, R.string.library_open_copy_recordings.takeIf { others > 0 }).joinToString("\n\n", transform = activity::getString)
            shown = showChoices(activity, R.string.library_open_copy_title, text, listOf(
                Choice(R.string.library_open_copy_delete) { it.dismiss(); appScope.launch(Dispatchers.IO) { OpenCopies.delete(app, copies) }; askAboutOldLocks() },
                Choice(R.string.library_open_copy_keep) {
                    it.dismiss()
                    appScope.launch(Dispatchers.IO) { OpenCopies.keep(app, copies); OpenCopies.seal(app, except = unanswered) }
                    askAboutOldLocks()
                }
            ), isCancelable = false)
        }
    }

    /** A library that was put aside, with a lock that is easier to break than that of now. Once. */
    private fun askAboutOldLocks() {
        val app = activity.applicationContext
        look {
            val folders = withContext(Dispatchers.IO) { if (LibraryLock.isEncrypted(app)) LibraryLock.weakFolders(app) else emptyList() }
            if (activity.isFinishing || activity.isDestroyed) return@look
            if (folders.isEmpty()) return@look askAboutRecordings()
            fun answer(deletes: Boolean) {
                appScope.launch(Dispatchers.IO) { LibraryLock.answerWeak(folders, deletes) }
                askAboutRecordings()
            }
            shown = showChoices(activity, R.string.library_weak_title, activity.getString(R.string.library_weak_message), listOf(
                Choice(R.string.library_weak_keep) { it.dismiss(); answer(false) },
                Choice(R.string.library_weak_delete) { it.dismiss(); answer(true) }
            ), isCancelable = false)
        }
    }

    /** Once. Later they can be moved on the page about recordings. */
    private fun askAboutRecordings() {
        if (areRecordingsAsked) return
        val app = activity.applicationContext
        look {
            val found = try {
                withContext(Dispatchers.IO) {
                    if (!LibraryLock.isEncrypted(app) || RecordingMove.isRunning || RecordingMove.wasAsked()) emptyList() else SavedRecordings.find(app).recordings.filter { it.sealed == null }
                }
            } catch (e: IllegalStateException) {
                // Locked meanwhile. The next login asks.
                return@look
            }
            if (found.isEmpty() || activity.isFinishing || activity.isDestroyed) return@look
            // All names: there can be a file among them that is no recording
            val text = ordinaryText(activity, found) + " " + activity.getString(R.string.rec_move_text) + "\n\n" + found.joinToString("\n") { it.fileName }
            fun answer(moves: Boolean) {
                // Before it is stored: the notices can be looked at again at any moment
                areRecordingsAsked = true
                appScope.launch(Dispatchers.IO) {
                    RecordingMove.setAsked()
                    val failed = if (moves) RecordingMove.moveIn(app, found) else 0
                    if (failed > 0) showToast(app, LocaleHelper.applyLanguage(app).resources.getQuantityString(R.plurals.rec_move_failed, failed, failed.toString()), Toast.LENGTH_LONG, isFailure = true)
                }
            }
            shown = showChoices(activity, null, text, listOf(
                Choice(R.string.rec_move) { it.dismiss(); answer(true) },
                Choice(R.string.rec_leave) { it.dismiss(); answer(false) }
            ), isCancelable = false)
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

        var areRecordingsAsked = false

        /**
         * Copies that held something the library lacks when they were last looked at. If one is still there, the user has put it off
         * or it could not be added. Then nobody may offer to delete it as if it was only old.
         */
        var unanswered = emptyList<File>()
    }
}
