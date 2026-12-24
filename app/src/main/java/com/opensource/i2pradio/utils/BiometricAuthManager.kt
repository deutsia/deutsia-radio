package com.opensource.i2pradio.utils

import android.content.Context
import androidx.annotation.StringRes
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.opensource.i2pradio.R
import javax.crypto.Cipher

/**
 * The question for a finger or a face. Without encryption it only guards the screen. With it, the phone lets [LibraryLock] use
 * the key of the library once.
 */
object BiometricAuthManager {
    private val CLOSED = setOf(
        BiometricPrompt.ERROR_NEGATIVE_BUTTON, BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_CANCELED
    )

    /**
     * Check if biometric authentication is available on the device
     */
    fun isBiometricAvailable(context: Context): Boolean {
        val biometricManager = BiometricManager.from(context)
        return when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> true
            else -> false
        }
    }

    /**
     * As [showBiometricPrompt], for a key that needs it. In the words of the app, because those of the phone say nothing of the password.
     * @param cipher works afterwards, but not this one if the screen was made anew: only the one that [onSuccess] gets does
     * @param onRefused why it can't be asked any more. A finger that was not recognized can be tried again.
     */
    fun askForKey(
        activity: FragmentActivity, @StringRes title: Int, @StringRes text: Int, @StringRes button: Int, cipher: Cipher,
        onSuccess: (Cipher) -> Unit, onRefused: (tooMany: Boolean) -> Unit, onClosed: () -> Unit
    ) {
        val answer = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = when (errorCode) {
                in CLOSED, BiometricPrompt.ERROR_TIMEOUT -> onClosed()
                else -> onRefused(errorCode == BiometricPrompt.ERROR_LOCKOUT || errorCode == BiometricPrompt.ERROR_LOCKOUT_PERMANENT)
            }

            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) =
                result.cryptoObject?.cipher?.let(onSuccess) ?: onRefused(false)
        }
        val question = BiometricPrompt.PromptInfo.Builder().setTitle(activity.getString(title)).setSubtitle(activity.getString(text))
            .setNegativeButtonText(activity.getString(button)).setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build()
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), answer).run {
            authenticate(question, BiometricPrompt.CryptoObject(cipher))
            endsWith(activity)
        }
    }

    /** Before Android 9 the sensor waits on after the app was left, and a finger would open it for whoever comes next. */
    private fun BiometricPrompt.endsWith(activity: FragmentActivity) = activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            owner.lifecycle.removeObserver(this)
            if (!activity.isChangingConfigurations) cancelAuthentication()
        }
    })

    /**
     * Show biometric authentication prompt
     *
     * @param onClosed the user or the system closed it, for example to type the password
     */
    fun showBiometricPrompt(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        negativeButtonText: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onClosed: () -> Unit,
        onFailed: () -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)

        val biometricPrompt = BiometricPrompt(activity, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    // The text of the first of these is that of the button.
                    if (errorCode in CLOSED) onClosed() else onError(errString.toString())
                }

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    onSuccess()
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    onFailed()
                }
            })

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(negativeButtonText)
            .build()

        biometricPrompt.authenticate(promptInfo)
        biometricPrompt.endsWith(activity)
    }
}
