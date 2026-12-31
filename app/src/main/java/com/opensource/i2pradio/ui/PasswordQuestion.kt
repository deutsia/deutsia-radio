package com.opensource.i2pradio.ui

import android.app.Activity
import android.content.Context
import android.util.Log
import android.widget.Toast
import com.opensource.i2pradio.R
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.PasswordEncryptionUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The saved passwords of the proxies can't be read any more, for example because the phone has lost their key. Then no new
 * one can be saved either, until the user decides to leave the old ones behind.
 */
internal object PasswordQuestion {
    /** Saves the password that waits for the answer, and says whether that worked. */
    private val waiting = MutableStateFlow<(suspend () -> Boolean)?>(null)

    /**
     * A new password could not be saved. The Keystore gets some time before the user is asked. If the old passwords are not
     * the reason, the user is only told.
     */
    suspend fun notSaved(context: Context, save: suspend () -> Boolean) {
        val app = context.applicationContext
        when (withContext(Dispatchers.IO) { PasswordEncryptionUtil.lookAgain(app) }) {
            PasswordEncryptionUtil.Look.READABLE -> tell(app)
            PasswordEncryptionUtil.Look.READABLE_AGAIN -> saveOrTell(app, save)
            PasswordEncryptionUtil.Look.UNREADABLE -> waiting.value = save
        }
    }

    /** Asks for as long as the caller is not cancelled. Without an answer the next one asks. */
    suspend fun askIn(activity: Activity): Unit = waiting.collectLatest { save ->
        if (save == null) return@collectLatest
        val app = activity.applicationContext
        fun answer(replace: Boolean) {
            waiting.compareAndSet(save, null)
            appScope.launch {
                if (replace && withContext(Dispatchers.IO) { PasswordEncryptionUtil.replaceUnreadable(app) }) saveOrTell(app, save) else tell(app)
            }
        }
        val dialog = showChoices(activity, R.string.proxy_passwords_replace_title, activity.getString(R.string.proxy_passwords_replace_message), listOf(
            Choice(R.string.proxy_passwords_replace) { it.dismiss(); answer(true) },
            Choice(android.R.string.cancel) { it.cancel() }
        )).apply { setOnCancelListener { answer(false) } }
        try {
            awaitCancellation()
        } finally {
            dialog.dismiss()
        }
    }

    private suspend fun saveOrTell(app: Context, save: suspend () -> Boolean) {
        val isSaved = try {
            save()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Such as a library that was locked meanwhile
            Log.e("PasswordQuestion", "The password can't be saved: ${e.javaClass.simpleName}")
            false
        }
        if (!isSaved) tell(app)
    }

    private suspend fun tell(app: Context) = showToast(app, LocaleHelper.applyLanguage(app).getString(R.string.auth_error_password_not_saved), Toast.LENGTH_LONG, isFailure = true)
}
