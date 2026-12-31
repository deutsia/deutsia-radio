package com.opensource.i2pradio.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import com.opensource.i2pradio.data.LibraryException
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.ui.shell.LockQuestion
import com.opensource.i2pradio.ui.shell.NewPassword
import com.opensource.i2pradio.ui.shell.TypedCode
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.Refusal
import com.opensource.i2pradio.utils.RefusedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.crypto.Cipher

/** Tries passwords off the main thread. Turning the phone does not begin that anew, leaving the app does. */
internal class LoginModel(private val app: Application) : AndroidViewModel(app) {
    sealed interface Answer {
        class Right(val unlocked: LibraryLock.Unlocked) : Answer
        /** Right, but the library should be encrypted and is not. */
        class NotEncrypted(val unlocked: LibraryLock.Unlocked) : Answer
        class Refused(val why: Refusal) : Answer
        class Trouble(val trouble: LibraryTrouble) : Answer
    }

    /** Never saved: it must not outlive the screen, nor wait for whoever opens the app next. */
    var password by mutableStateOf("")

    /** The question over the lock, with what was typed in it. */
    var question by mutableStateOf<LockQuestion?>(null)
    val chosen = NewPassword()
    val code = TypedCode()

    /** Why the recovery code did not help, if that is not the fault of the code. */
    var failure by mutableStateOf<Int?>(null)

    /** The app is left. */
    fun forget() {
        password = ""
        closeQuestion()
    }

    fun closeQuestion() {
        chosen.clear()
        code.clear()
        failure = null
        // This one has no field. What becomes of it is decided when the screen comes back.
        if (question != LockQuestion.ENCRYPT_AGAIN) question = null
    }

    val busy = MutableLiveData(false)
    val answer = MutableLiveData<Answer?>()

    fun taken() {
        answer.value = null
    }

    fun unlock(password: CharArray) = run(password) { LibraryLock.unlock(app, password) }

    /** @param since [LibraryLock.moment] when the finger was asked for */
    fun unlock(cipher: Cipher, since: Int) = run(null) { LibraryLock.unlock(app, cipher, since) }
    fun startNew(password: CharArray?) = run(password) { LibraryLock.startNew(app, password) }
    fun recover() {
        failure = null
        val typed = code.text
        val password = chosen.take()
        run(password) {
            LibraryLock.recover(app, typed, password) { restart(app) }
            null
        }
    }

    /** Begins the app anew. Another one for the tests, which would end with it. */
    var restart: (Context) -> Unit = ::restartApp

    fun keepPlain(unlocked: LibraryLock.Unlocked) = run(null) { LibraryLock.keepPlain(app, unlocked) }
    fun encryptAgain(unlocked: LibraryLock.Unlocked) = run(null) {
        LibraryLock.encryptAgain(app, unlocked) { restartApp(app) }
        null
    }

    /** In the scope of the app: an upgrade that has begun is completed. */
    private fun run(password: CharArray?, work: () -> LibraryLock.Unlocked?) {
        if (busy.value == true) return
        busy.value = true
        appScope.launch(Dispatchers.Main) {
            val found = withContext(Dispatchers.Default) {
                try {
                    work()?.let { if (it.isUndecided) Answer.NotEncrypted(it) else Answer.Right(it) }
                } catch (e: RefusedException) {
                    Answer.Refused(e.why)
                } catch (e: LibraryException) {
                    Answer.Trouble(e.trouble)
                } catch (e: Exception) {
                    android.util.Log.e("LoginModel", "The login failed: ${e.javaClass.simpleName}")
                    Answer.Refused(Refusal.FAILED)
                } finally {
                    password?.fill('\u0000')
                }
            }
            busy.value = false
            answer.value = found
        }
    }

    /** The screen is gone for good, without a login. */
    override fun onCleared() {
        val left = when (val answer = answer.value) {
            is Answer.Right -> answer.unlocked
            is Answer.NotEncrypted -> answer.unlocked
            else -> null
        }
        if (left != null) LibraryLock.discard()
        forget()
    }
}

/** Begin anew with the library as it is now. Screens still hold the old one. Not on the main thread, which may wait for it. */
internal fun restartApp(app: Context) {
    val intent = app.packageManager.getLaunchIntentForPackage(app.packageName)
    intent?.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
    intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    intent?.let { app.startActivity(it) }
    android.os.Process.killProcess(android.os.Process.myPid())
}
