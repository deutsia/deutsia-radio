package com.opensource.i2pradio.utils

import android.util.Base64
import java.nio.CharBuffer
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password hashing with PBKDF2 and SHA-256, as all versions up to 1.8.1 did it. Only needed to
 * open what they have left, see [LegacyLock]. New passwords are kept by [PasswordSlots].
 *
 * This implementation follows OWASP 2023 recommendations:
 * - PBKDF2-HMAC-SHA256 with 600,000 iterations
 * - 32-byte (256-bit) random salt
 * - 32-byte (256-bit) derived key
 * - Constant-time comparison to prevent timing attacks
 */
object PasswordHashUtil {
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val ITERATIONS = 600_000 // OWASP 2023 recommendation
    private const val SALT_LENGTH = 32 // 256 bits
    private const val HASH_LENGTH = 32 // 256 bits

    /**
     * Generate a cryptographically secure random salt
     * Used for both password hashing and database encryption
     */
    fun generateSalt(): ByteArray {
        val salt = ByteArray(SALT_LENGTH)
        SecureRandom().nextBytes(salt)
        return salt
    }

    /**
     * Hash a password using PBKDF2-HMAC-SHA256
     *
     * @param password The password to hash
     * @param salt The salt to use
     * @return The derived hash
     */
    private fun hashPassword(password: CharArray, salt: ByteArray): ByteArray {
        StretchCount.password.incrementAndGet()
        val factory = try {
            SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
        } catch (e: NoSuchAlgorithmException) {
            // Android 7 does not have it
            return pbkdf2HmacSha256(password, salt, ITERATIONS)
        }
        val spec = PBEKeySpec(password, salt, ITERATIONS, HASH_LENGTH * 8)

        return try {
            factory.generateSecret(spec).encoded
        } finally {
            // Clear sensitive data from memory
            spec.clearPassword()
        }
    }

    /**
     * The same as PBKDF2WithHmacSHA256 (RFC 8018) for a 32-byte key, which is exactly
     * one block. An update to Android 8 or later must not change the result.
     */
    internal fun pbkdf2HmacSha256(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val encoded = Charsets.UTF_8.encode(CharBuffer.wrap(password))
        // SecretKeySpec refuses an empty key. HMAC pads keys with zeros, so one zero is the same.
        val key = ByteArray(maxOf(1, encoded.remaining()))
        encoded.get(key, 0, encoded.remaining())
        encoded.array().fill(0)
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            mac.update(salt)
            val block = mac.doFinal(byteArrayOf(0, 0, 0, 1))
            val result = block.copyOf()
            repeat(iterations - 1) {
                mac.update(block)
                mac.doFinal(block, 0)
                for (i in result.indices) result[i] = (result[i].toInt() xor block[i].toInt()).toByte()
            }
            block.fill(0)
            return result
        } finally {
            key.fill(0)
        }
    }

    /** The first 32 bytes of PBKDF2 with SHA-512, which is what SQLCipher makes of a password. */
    internal fun pbkdf2HmacSha512(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA512")
        mac.init(SecretKeySpec(password, "HmacSHA512"))
        mac.update(salt)
        val block = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val result = block.copyOf(HASH_LENGTH)
        repeat(iterations - 1) {
            mac.update(block)
            mac.doFinal(block, 0)
            for (i in result.indices) result[i] = (result[i].toInt() xor block[i].toInt()).toByte()
        }
        block.fill(0)
        return result
    }

    /**
     * Hash a password and return the result with salt for storage
     *
     * @param password The password to hash
     * @return Base64-encoded string in format: salt$hash
     */
    fun hashPassword(password: String): String {
        val passwordChars = password.toCharArray()
        return try {
            val salt = generateSalt()
            val hash = hashPassword(passwordChars, salt)

            // Format: salt$hash (both Base64-encoded)
            val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
            val hashB64 = Base64.encodeToString(hash, Base64.NO_WRAP)

            // Wipe sensitive data
            hash.fill(0)

            "$saltB64\$$hashB64"
        } finally {
            // Clear password from memory
            passwordChars.fill('\u0000')
        }
    }

    /**
     * Derive a cryptographic key from a password and salt
     * This is used for database encryption key derivation
     *
     * @param password The password to derive from
     * @param salt The salt (must be 32 bytes)
     * @return 32-byte derived key suitable for AES-256 encryption
     */
    fun deriveKey(password: String, salt: ByteArray): ByteArray {
        val passwordChars = password.toCharArray()
        return try {
            deriveKey(passwordChars, salt)
        } finally {
            // Clear password from memory
            passwordChars.fill('\u0000')
        }
    }

    /** As above. Whoever calls it clears [password]. */
    fun deriveKey(password: CharArray, salt: ByteArray): ByteArray {
        require(salt.size == SALT_LENGTH) { "Salt must be $SALT_LENGTH bytes" }
        return hashPassword(password, salt)
    }

    /**
     * Verify a password against a stored hash using constant-time comparison
     *
     * @param password The password to verify
     * @param storedHash The stored hash in format: salt$hash
     * @return True if password matches, false otherwise
     */
    fun verifyPassword(password: String, storedHash: String): Boolean {
        val passwordChars = password.toCharArray()
        return try {
            verifyPassword(passwordChars, storedHash)
        } finally {
            // Clear password from memory
            passwordChars.fill('\u0000')
        }
    }

    /** As above. Whoever calls it clears [password]. */
    fun verifyPassword(password: CharArray, storedHash: String): Boolean {
        return try {
            // Parse stored hash
            val parts = storedHash.split("$")
            if (parts.size != 2) {
                return false
            }

            val salt = Base64.decode(parts[0], Base64.NO_WRAP)
            val expectedHash = Base64.decode(parts[1], Base64.NO_WRAP)

            // Hash the provided password with the same salt
            val actualHash = hashPassword(password, salt)

            // Constant-time comparison to prevent timing attacks
            val result = MessageDigest.isEqual(expectedHash, actualHash)

            // Wipe sensitive data
            actualHash.fill(0)

            result
        } catch (e: Exception) {
            android.util.Log.e("PasswordHashUtil", "Error verifying password", e)
            false
        }
    }
}
