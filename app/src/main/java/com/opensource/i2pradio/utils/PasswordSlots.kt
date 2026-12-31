package com.opensource.i2pradio.utils

import android.app.ActivityManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.StringRes
import com.lambdapioneer.argon2kt.Argon2Exception
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import com.lambdapioneer.argon2kt.Argon2Version
import com.opensource.i2pradio.R
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Why a password did not open anything. Nothing has changed then. */
internal enum class Refusal(@StringRes val text: Int) {
    WRONG_PASSWORD(R.string.auth_error_wrong_password),
    /** It is the one of the app, but the library has the one before, or a key that an old version has lost. */
    EARLIER_PASSWORD(R.string.lock_earlier_password),
    KEY_STORE(R.string.library_trouble_key_store),
    WRONG_CODE(R.string.rcv_wrong),
    /** The key behind a finger did not open. */
    FINGER(R.string.fin_failed),
    NO_MEMORY(R.string.lock_no_memory),
    /** For an encrypted library. */
    TOO_SHORT(R.string.auth_error_password_too_short_encrypted),
    /** A change would cut it off. */
    RECORDING(R.string.change_recording),
    MOVING(R.string.change_moving),
    FAILED(R.string.library_trouble_other)
}

internal class RefusedException(val why: Refusal, cause: Throwable? = null) : Exception("Refused: $why", cause)

/** How often something slow was done, for the tests. */
internal object StretchCount {
    /** PBKDF2 for the password, up to 1.8.1. */
    val password = AtomicInteger()
    /** PBKDF2 for SQLCipher, up to 1.8.1. */
    val cipher = AtomicInteger()
    val argon2 = AtomicInteger()
}

/** Keys that never leave the phone. */
internal interface PhoneKeys {
    /** @throws GeneralSecurityException */
    fun make(alias: String)

    /** @throws GeneralSecurityException also if there is no such key, or Android only thinks so */
    fun hmac(alias: String, data: ByteArray): ByteArray
}

internal fun interface Stretcher {
    /** @return 32 bytes. @throws OutOfMemoryError */
    fun stretch(password: ByteArray, salt: ByteArray, cost: Cost): ByteArray
}

/**
 * Closes a secret with the password. Every guess costs one run of Argon2id and one operation of the
 * Keystore, so a copy of the files alone is worth nothing.
 *
 * A key of the Keystore is never made under a name that was used before, and none is ever deleted:
 * Android also says that there is no key when it only has a problem for a moment.
 */
internal class PasswordSlots(
    private val stretcher: Stretcher,
    private val phone: PhoneKeys,
    private val isLowRam: Boolean = false,
    private val pause: (Long) -> Unit = Thread::sleep
) {
    private val random = SecureRandom()

    /** What an open slot knows. The stretched password closes another secret without a second run. */
    class Opened(
        /** Null if none could be made, although the password was right. */
        val slot: PasswordSlot?,
        val secret: ByteArray,
        val stretched: ByteArray
    ) {
        fun wipe() {
            secret.fill(0)
            stretched.fill(0)
        }
    }

    /** Whether this phone can do better than [slot]. */
    fun isWeak(slot: PasswordSlot): Boolean = !isLowRam && slot.cost != STRONG

    /**
     * @param current its key is used again if it still works
     * @throws RefusedException
     */
    fun create(password: CharArray, secret: ByteArray, current: PasswordSlot? = null): Opened {
        val alias = current?.alias?.takeIf { isAlive(current) } ?: makeKey()
        val salt = ByteArray(16).also(random::nextBytes)
        var cost = if (isLowRam) WEAK else STRONG
        val stretched = try {
            stretch(password, salt, cost)
        } catch (e: OutOfMemoryError) {
            if (cost == WEAK) throw RefusedException(Refusal.NO_MEMORY, e)
            cost = WEAK
            stretchOrRefuse(password, salt, cost)
        }
        val empty = PasswordSlot(cost, salt, alias, checkOf(alias), ByteArray(12), ByteArray(48))
        return Opened(close(empty, stretched, secret), secret, stretched)
    }

    /** The same password for another [secret]. */
    fun rewrap(opened: Opened, secret: ByteArray): Opened =
        Opened(close(opened.slot!!, opened.stretched, secret), secret, opened.stretched.copyOf())

    /** @throws RefusedException */
    fun open(slot: PasswordSlot, password: CharArray): Opened {
        // Before the slow part, so that a problem of the Keystore shows at once
        if (!MessageDigest.isEqual(checkOf(slot.alias), slot.check)) throw RefusedException(Refusal.KEY_STORE)
        val stretched = stretchOrRefuse(password, slot.salt, slot.cost)
        return try {
            Opened(slot, unwrap(slot, stretched), stretched)
        } catch (e: RefusedException) {
            stretched.fill(0)
            throw e
        }
    }

    /** @throws RefusedException */
    fun unwrap(slot: PasswordSlot, stretched: ByteArray): ByteArray = try {
        withKey(slot, stretched) { seal(Cipher.DECRYPT_MODE, it, slot.iv, slot.key, context(slot.cost)) }
    } catch (e: AEADBadTagException) {
        throw RefusedException(Refusal.WRONG_PASSWORD, e)
    }

    private fun close(slot: PasswordSlot, stretched: ByteArray, secret: ByteArray): PasswordSlot {
        val iv = ByteArray(12).also(random::nextBytes)
        val key = withKey(slot, stretched) { seal(Cipher.ENCRYPT_MODE, it, iv, secret, context(slot.cost)) }
        return PasswordSlot(slot.cost, slot.salt, slot.alias, slot.check, iv, key)
    }

    private fun <T> withKey(slot: PasswordSlot, stretched: ByteArray, use: (ByteArray) -> T): T {
        val message = BIND + stretched
        val bound = patiently { phone.hmac(slot.alias, message) }
        val both = stretched + bound
        val key = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(both, "HmacSHA256"))
            doFinal(context(slot.cost))
        }
        try {
            return use(key)
        } finally {
            listOf(message, bound, both, key).forEach { it.fill(0) }
        }
    }

    private fun context(cost: Cost) = "deutsia-keys/1/password/argon2id/19/${cost.memoryKib}/${cost.passes}/${cost.lanes}".toByteArray()

    private fun checkOf(alias: String) = patiently { phone.hmac(alias, CHECK) }.copyOf(16)

    private fun isAlive(slot: PasswordSlot): Boolean = try {
        checkOf(slot.alias).contentEquals(slot.check)
    } catch (e: RefusedException) {
        false
    }

    private fun makeKey(): String {
        val alias = "deutsia_lock_" + ByteArray(8).also(random::nextBytes).toHex()
        patiently { phone.make(alias) }
        return alias
    }

    private fun stretchOrRefuse(password: CharArray, salt: ByteArray, cost: Cost): ByteArray = try {
        stretch(password, salt, cost)
    } catch (e: OutOfMemoryError) {
        // The pictures of the stations are the only big thing the app can let go of
        makeRoom()
        try {
            stretch(password, salt, cost)
        } catch (e: OutOfMemoryError) {
            throw RefusedException(Refusal.NO_MEMORY, e)
        }
    }

    /** Called before the last try when the memory was too short. */
    var makeRoom: () -> Unit = {}

    private fun stretch(password: CharArray, salt: ByteArray, cost: Cost): ByteArray {
        val encoded = Charsets.UTF_8.encode(CharBuffer.wrap(password))
        val bytes = ByteArray(encoded.remaining()).also(encoded::get)
        encoded.array().fill(0)
        StretchCount.argon2.incrementAndGet()
        try {
            return stretcher.stretch(bytes, salt, cost)
        } finally {
            bytes.fill(0)
        }
    }

    /** The Keystore can fail for a moment. */
    private fun <T> patiently(ask: () -> T): T {
        for (wait in listOf(100L, 500L, 1500L)) {
            try {
                return ask()
            } catch (e: Exception) {
                pause(wait)
            }
        }
        try {
            return ask()
        } catch (e: Exception) {
            throw RefusedException(Refusal.KEY_STORE, e)
        }
    }

    companion object {
        /** Both are above what OWASP asks for: 19 MiB and two passes. */
        val STRONG = Cost(64 * 1024, 3, 1)
        val WEAK = Cost(19 * 1024, 4, 1)

        private val BIND = "deutsia-keys/1/bind".toByteArray()
        private val CHECK = "deutsia-keys/1/check".toByteArray()

        fun of(context: Context) = PasswordSlots(
            Argon2, Keystore, (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice
        )

        /** AES-256-GCM. @throws AEADBadTagException if [key] or [context] is another one */
        fun seal(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray, context: ByteArray): ByteArray =
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                updateAAD(context)
                doFinal(data)
            }
    }
}

internal object Argon2 : Stretcher {
    private val argon2 by lazy { Argon2Kt() }

    override fun stretch(password: ByteArray, salt: ByteArray, cost: Cost): ByteArray {
        val secret = direct(password)
        try {
            val result = argon2.hash(
                Argon2Mode.ARGON2_ID, secret, direct(salt), cost.passes, cost.memoryKib, cost.lanes, 32, Argon2Version.V13
            )
            return result.rawHashAsByteArray().also {
                wipe(result.rawHash)
                wipe(result.encodedOutput)
            }
        } catch (e: Argon2Exception) {
            // With these numbers only the memory can be wrong
            throw OutOfMemoryError("Argon2: ${e.message}")
        } finally {
            wipe(secret)
        }
    }

    private fun direct(bytes: ByteArray) = ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }
    private fun wipe(buffer: ByteBuffer) = with(buffer) { for (i in 0 until capacity()) put(i, 0) }
}

private object Keystore : PhoneKeys {
    private const val NAME = "AndroidKeyStore"
    private const val HMAC = "HmacSHA256"

    override fun make(alias: String) {
        KeyGenerator.getInstance(HMAC, NAME).run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).setDigests(KeyProperties.DIGEST_SHA256).build())
            generateKey()
        }
    }

    override fun hmac(alias: String, data: ByteArray): ByteArray {
        val store = KeyStore.getInstance(NAME).apply { load(null) }
        val key = store.getKey(alias, null) as? SecretKey ?: throw GeneralSecurityException("There is no key $alias")
        return Mac.getInstance(HMAC).run {
            init(key)
            doFinal(data)
        }
    }
}

internal fun newSecret() = ByteArray(32).also(SecureRandom()::nextBytes)

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

internal fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "Not hexadecimal" }
    return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
