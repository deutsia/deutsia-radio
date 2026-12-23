package com.opensource.i2pradio.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.opensource.i2pradio.ui.PreferencesHelper

/**
 * Utility class for managing biometric and password authentication.
 * Uses Android Jetpack Security library for secure password storage.
 *
 * SECURITY FIXES APPLIED:
 * ✓ Replaced weak SHA-256 with PBKDF2-HMAC-SHA256 (600,000 iterations)
 * ✓ Fixed timing attack with constant-time comparison
 * ✓ Memory wiping for sensitive data
 * ✓ Proper exception handling
 */
object BiometricAuthManager {
    private const val KEY_PASSWORD_HASH = "password_hash"

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    /**
     * Null if there never was a password. Opening them is slow, but only once.
     * @throws OldSettings.UnreadableException
     */
    private fun settings(context: Context): SharedPreferences? =
        cachedPrefs ?: OldSettings.open(context.applicationContext, OldSettings.PASSWORD)?.also { cachedPrefs = it }

    private fun settingsToWrite(context: Context): SharedPreferences =
        cachedPrefs ?: OldSettings.openOrCreate(context.applicationContext, OldSettings.PASSWORD).also { cachedPrefs = it }

    private fun storedHash(context: Context): String? = try {
        settings(context)?.getString(KEY_PASSWORD_HASH, null)
    } catch (e: SecurityException) {
        throw OldSettings.UnreadableException("The password hash is damaged", e)
    }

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
     * Check if biometric or device credentials are available
     */
    fun isBiometricOrCredentialsAvailable(context: Context): Boolean {
        val biometricManager = BiometricManager.from(context)
        return when (biometricManager.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )) {
            BiometricManager.BIOMETRIC_SUCCESS -> true
            else -> false
        }
    }

    /**
     * Show biometric authentication prompt
     */
    fun showBiometricPrompt(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        negativeButtonText: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onFailed: () -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)

        val biometricPrompt = BiometricPrompt(activity, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    onError(errString.toString())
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
    }

    // ===== Password Management =====

    /**
     * Set the app password (stores hashed password with salt)
     *
     * FIXED: Now uses PBKDF2 with 600,000 iterations instead of weak SHA-256
     *
     * Takes seconds on old phones, so not on the main thread.
     *
     * @return whether it is stored. Do not lock anything with it otherwise.
     */
    fun setPassword(context: Context, password: String): Boolean {
        // Use secure PBKDF2 hashing with automatic salt generation
        return storePasswordHash(context, PasswordHashUtil.hashPassword(password))
    }

    /** @return whether [hash], made by [PasswordHashUtil.hashPassword], is stored */
    fun storePasswordHash(context: Context, hash: String): Boolean =
        settingsToWrite(context).edit()
            .putString(KEY_PASSWORD_HASH, hash)
            .commit()

    /**
     * Verify if the provided password matches the stored hash
     *
     * FIXED: Now uses constant-time comparison to prevent timing attacks
     *
     * Slow, and waits if the Keystore does not answer. Not on the main thread.
     * @throws OldSettings.UnreadableException if nobody can tell. That is not a wrong password.
     */
    fun verifyPassword(context: Context, password: String): Boolean {
        val storedHash = patiently { storedHash(context) } ?: return false

        // Use constant-time comparison via PasswordHashUtil
        return PasswordHashUtil.verifyPassword(password, storedHash)
    }

    /**
     * Check if a password is set. If that can't be read, the locks of the app tell: they must not
     * open because of it.
     */
    fun hasPassword(context: Context): Boolean = try {
        storedHash(context) != null
    } catch (e: OldSettings.UnreadableException) {
        android.util.Log.e("BiometricAuthManager", "The password can't be read", e)
        PreferencesHelper.isAppLockEnabled(context) || DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context)
    }

    /** The Keystore can fail for a moment. */
    private fun <T> patiently(read: () -> T): T {
        for (pause in listOf(100L, 500L, 1500L)) {
            try {
                return read()
            } catch (e: OldSettings.UnreadableException) {
                Thread.sleep(pause)
            }
        }
        return read()
    }

    /**
     * Clear the stored password
     */
    fun clearPassword(context: Context) {
        settings(context)?.edit()
            ?.remove(KEY_PASSWORD_HASH)
            ?.apply()
    }

    /**
     * Change the password (requires old password verification).
     * If the database is encrypted, use [DatabaseEncryptionManager.convertDatabase] instead:
     * its key depends on the password.
     */
    fun changePassword(context: Context, oldPassword: String, newPassword: String): Boolean {
        if (!verifyPassword(context, oldPassword)) {
            return false
        }

        return setPassword(context, newPassword)
    }
}
