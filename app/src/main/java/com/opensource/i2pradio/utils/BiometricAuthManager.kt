package com.opensource.i2pradio.utils

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.GeneralSecurityException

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
    private const val ENCRYPTED_PREFS_NAME = "encrypted_auth"
    private const val KEY_PASSWORD_HASH = "password_hash"
    private val CLOSED = setOf(
        BiometricPrompt.ERROR_NEGATIVE_BUTTON, BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_CANCELED
    )

    // Cache EncryptedSharedPreferences to avoid repeated slow initialization
    // MasterKey creation and EncryptedSharedPreferences.create() are expensive operations
    @Volatile
    private var cachedPrefs: android.content.SharedPreferences? = null
    private val prefsLock = Any()

    /**
     * Get or create the master key for encryption
     */
    private fun getMasterKey(context: Context): MasterKey {
        return MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
    }

    /**
     * Get EncryptedSharedPreferences instance for storing auth data
     * Cached to avoid repeated slow initialization (MasterKey + crypto setup)
     */
    private fun getEncryptedPreferences(context: Context): android.content.SharedPreferences {
        // Fast path - return cached instance
        cachedPrefs?.let { return it }

        // Slow path - create and cache
        synchronized(prefsLock) {
            // Double-check after acquiring lock
            cachedPrefs?.let { return it }

            return try {
                EncryptedSharedPreferences.create(
                    context.applicationContext,  // Use app context to avoid leaks
                    ENCRYPTED_PREFS_NAME,
                    getMasterKey(context.applicationContext),
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                ).also { cachedPrefs = it }
            } catch (e: GeneralSecurityException) {
                throw RuntimeException("Failed to create EncryptedSharedPreferences", e)
            }
        }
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
        getEncryptedPreferences(context).edit()
            .putString(KEY_PASSWORD_HASH, hash)
            .commit()

    /**
     * Verify if the provided password matches the stored hash
     *
     * FIXED: Now uses constant-time comparison to prevent timing attacks
     */
    fun verifyPassword(context: Context, password: String): Boolean {
        val prefs = getEncryptedPreferences(context)
        val storedHash = prefs.getString(KEY_PASSWORD_HASH, null) ?: return false

        // Use constant-time comparison via PasswordHashUtil
        return PasswordHashUtil.verifyPassword(password, storedHash)
    }

    /**
     * Check if a password is set
     */
    fun hasPassword(context: Context): Boolean {
        val prefs = getEncryptedPreferences(context)
        return prefs.getString(KEY_PASSWORD_HASH, null) != null
    }

    /**
     * Clear the stored password
     */
    fun clearPassword(context: Context) {
        val prefs = getEncryptedPreferences(context)
        prefs.edit()
            .remove(KEY_PASSWORD_HASH)
            .apply()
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
