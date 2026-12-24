package com.opensource.i2pradio.utils

import java.security.UnrecoverableKeyException
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** As the Keystore, but every finger is recognized at once. For phones without a sensor. */
internal class FakeFingers : FingerKeys {
    val keys = ConcurrentHashMap<String, SecretKey>()

    /** What the Keystore answers instead of a key. */
    @Volatile
    var trouble: Exception? = null

    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    override fun make(alias: String): Cipher {
        check(!keys.containsKey(alias)) { "A name was used twice" }
        trouble?.let { throw it }
        keys[alias] = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return cipher().apply { init(Cipher.ENCRYPT_MODE, keys[alias]) }
    }

    override fun opener(slot: FingerSlot): Cipher {
        trouble?.let { throw it }
        val key = keys[slot.alias] ?: throw UnrecoverableKeyException("There is no key")
        return cipher().apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, slot.iv)) }
    }

    override fun delete(alias: String) {
        keys.remove(alias)
    }

    override fun aliases() = keys.keys.toList()
}
