package com.opensource.i2pradio.utils

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import org.json.JSONException
import org.json.JSONObject
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64

/**
 * The key of the library, closed with a key of the Keystore. That one does nothing until the phone has recognized a finger or a
 * face, and then only one thing. It is gone for good once another finger is added to the phone.
 */
internal class FingerSlot(
    /** The name of the key in the Keystore. Never used twice. */
    val alias: String,
    val iv: ByteArray,
    /** The key of the library, encrypted. */
    val key: ByteArray
) {
    fun toJson(): JSONObject = JSONObject().put("alias", alias).put("iv", Base64.encode(iv)).put("key", Base64.encode(key))

    /** @param cipher from [FingerKeys.opener], after the finger was recognized. @throws RefusedException */
    fun open(cipher: Cipher): ByteArray = use { cipher.updateAAD(CONTEXT); cipher.doFinal(key) }

    companion object {
        private val CONTEXT = "deutsia-keys/1/biometric".toByteArray()

        /** @throws JSONException [KeyFile.DamagedException] [IllegalArgumentException] */
        fun parse(json: JSONObject) = FingerSlot(json.getString("alias"), json.bytes("iv", 12), json.bytes("key", 48))

        /** @param cipher from [FingerKeys.make], after the finger was recognized. @throws RefusedException */
        fun close(alias: String, cipher: Cipher, secret: ByteArray): FingerSlot = use {
            // Not before: until then the Keystore refuses this too
            cipher.updateAAD(CONTEXT)
            FingerSlot(alias, cipher.iv, cipher.doFinal(secret))
        }

        /** Whatever goes wrong in the Keystore, the password still opens the library. */
        private fun <T> use(work: () -> T): T = try { work() } catch (e: Exception) { throw RefusedException(Refusal.FINGER, e) }
    }
}

/** What becomes of the question for a finger. */
internal sealed interface FingerKey {
    /** [cipher] works once the finger was recognized. */
    class Ready(val cipher: Cipher) : FingerKey

    /** The fingers of the phone have changed, or its lock was taken away. Only the password can turn it on again. */
    data object Gone : FingerKey

    /** The Keystore does not answer now. */
    data object Silent : FingerKey
}

/** The keys behind a finger. They never leave the phone. Everything here can throw what the Keystore throws. */
internal interface FingerKeys {
    /** A new key, to close one secret with it. */
    fun make(alias: String): Cipher
    fun opener(slot: FingerSlot): Cipher
    fun delete(alias: String)
    fun aliases(): List<String>

    fun look(slot: FingerSlot): FingerKey {
        var isGone = false
        // Android also says that there is no key when it only has a problem for a moment
        for (wait in listOf(100L, 400L, 0L)) {
            try {
                return FingerKey.Ready(opener(slot))
            } catch (e: KeyPermanentlyInvalidatedException) {
                return FingerKey.Gone
            } catch (e: Exception) {
                isGone = e is UnrecoverableKeyException
                android.util.Log.w("Fingers", "The key does not open: ${e.javaClass.simpleName}")
            }
            Thread.sleep(wait)
        }
        return if (isGone) FingerKey.Gone else FingerKey.Silent
    }

    companion object {
        const val PREFIX = "deutsia_finger_"
    }
}

internal object PhoneFingers : FingerKeys {
    private const val AES = "AES/GCM/NoPadding"
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override fun make(alias: String): Cipher {
        val rules = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            // Every time anew: older versions do that if they are not told how long it lasts
            .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) rules.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(rules.build())
            generateKey()
        }
        return Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, key) }
    }

    override fun opener(slot: FingerSlot): Cipher {
        val key = store.getKey(slot.alias, null) as? SecretKey ?: throw UnrecoverableKeyException("There is no key ${slot.alias}")
        return Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, slot.iv)) }
    }

    override fun delete(alias: String) = store.deleteEntry(alias)
    override fun aliases(): List<String> = store.aliases().toList().filter { it.startsWith(FingerKeys.PREFIX) }
}
