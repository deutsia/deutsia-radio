package com.opensource.i2pradio.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.Leftovers
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryNotice
import com.opensource.i2pradio.utils.OpenCopies
import com.opensource.i2pradio.utils.PasswordEncryptionUtil
import com.opensource.i2pradio.utils.RecoveryNews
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

    fun show() {
        if (shown?.isShowing == true) return
        when (LibraryLock.takeNotice()) {
            LibraryNotice.GONE -> tell(R.string.library_gone)
            LibraryNotice.GONE_WITH_COPY -> tell(R.string.library_gone_copy)
            LibraryNotice.NEW -> tell(R.string.library_new_done)
            null -> tellWhatMoved()
        }
    }

    private fun tell(text: Int, next: () -> Unit = ::tellOfCode) {
        shown = MaterialAlertDialogBuilder(activity)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { next() }
            .show()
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
        search = activity.lifecycleScope.launch {
            val hasLost = try {
                withContext(Dispatchers.IO) { hasLostLogins(app) }
            } catch (e: IllegalStateException) {
                // Locked meanwhile. The next login says it.
                return@launch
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
        search = activity.lifecycleScope.launch {
            // If one of them failed, its copy is found again
            answers.awaitAll()
            answers.clear()
            val found = try {
                withContext(Dispatchers.IO) { Leftovers.find(app) }
            } catch (e: IllegalStateException) {
                // Locked meanwhile. The next login asks.
                return@launch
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
                    android.util.Log.w("LibraryNotices", "The copy stays", e)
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
        search = activity.lifecycleScope.launch {
            // What was added or deleted just now is no copy any more
            val hasFailed = false in answers.awaitAll()
            answers.clear()
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (hasFailed) return@launch tell(R.string.library_found_failed) { askAboutOpenCopies() }
            val copies = withContext(Dispatchers.IO) { if (LibraryLock.isEncrypted(app)) OpenCopies.undecided(app, except = unanswered) else emptyList() }
            if (copies.isEmpty() || activity.isFinishing || activity.isDestroyed) return@launch
            shown = showChoices(activity, R.string.library_open_copy_title, activity.getString(R.string.library_open_copy_message), listOf(
                Choice(R.string.library_open_copy_delete) { it.dismiss(); appScope.launch(Dispatchers.IO) { OpenCopies.delete(app, copies) } },
                Choice(R.string.library_open_copy_keep) { it.dismiss(); OpenCopies.keep(app, copies) }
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

        /**
         * Copies that held something the library lacks when they were last looked at. If one is still there, the user has put it off
         * or it could not be added. Then nobody may offer to delete it as if it was only old.
         */
        var unanswered = emptyList<File>()
    }
}
