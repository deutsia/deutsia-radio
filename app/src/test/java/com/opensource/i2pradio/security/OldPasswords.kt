package com.opensource.i2pradio.security

import android.util.Base64
import com.opensource.i2pradio.utils.PasswordHashUtil

/**
 * What versions up to 1.8.1 also did with a password. The app itself only reads what they have left, so this is
 * here to make it.
 */
internal fun PasswordHashUtil.hashPassword(password: String): String {
    val salt = generateSalt()
    return listOf(salt, deriveKey(password, salt)).joinToString("$") { Base64.encodeToString(it, Base64.NO_WRAP) }
}

internal fun PasswordHashUtil.deriveKey(password: String, salt: ByteArray): ByteArray = deriveKey(password.toCharArray(), salt)

internal fun PasswordHashUtil.verifyPassword(password: String, storedHash: String): Boolean = verifyPassword(password.toCharArray(), storedHash)
