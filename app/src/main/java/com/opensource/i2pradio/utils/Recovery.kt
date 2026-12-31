package com.opensource.i2pradio.utils

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

/** The key of the library, closed with the recovery code alone: neither the password nor this phone is needed. */
internal class RecoverySlot(
    val salt: ByteArray,
    val iv: ByteArray,
    /** The key, encrypted. */
    val key: ByteArray,
    /** When the code was made. */
    val made: Long
) {
    fun toJson(): JSONObject = JSONObject().put("salt", Base64.encode(salt)).put("iv", Base64.encode(iv)).put("key", Base64.encode(key)).put("made", made)

    companion object {
        /** @throws JSONException [KeyFile.DamagedException] [IllegalArgumentException] */
        fun parse(json: JSONObject) = RecoverySlot(json.bytes("salt", 16), json.bytes("iv", 12), json.bytes("key", 48), json.getLong("made"))
    }
}

/** What the user is told at the next login: somebody else could have done it. */
internal class RecoveryNews(val what: What, val at: Long) {
    enum class What { MADE, REPLACED, USED }
}

/**
 * The code that opens an encrypted library if the password is forgotten or the phone has lost its key. It is random and has
 * 130 bits, so it needs no stretching. Nobody can guess it, but whoever has it and the files needs nothing else.
 */
internal object Recovery {
    /** Without I, L, O and U, which look like others when they are written by hand. */
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    const val LENGTH = 26

    private val CONTEXT = "deutsia-keys/1/recovery".toByteArray()

    fun newCode(): String {
        val random = SecureRandom()
        return String(CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })
    }

    /** What was typed as the app writes it: without gaps, in capitals, and with the digits that somebody took for letters. */
    fun clean(typed: String): String = buildString {
        for (char in typed) when (char) {
            'o', 'O' -> append('0')
            'i', 'I', 'l', 'L' -> append('1')
            in 'a'..'z' -> append(char - ('a' - 'A'))
            else -> if (!char.isWhitespace() && char !in "-\u2010\u2011\u2013") append(char)
        }
    }

    /** The first character of a [clean] text that no code has. */
    fun strangerIn(code: String): String? = code.indexOfFirst { it !in ALPHABET }.takeIf { it >= 0 }?.let { String(Character.toChars(code.codePointAt(it))) }

    fun close(code: String, secret: ByteArray): RecoverySlot {
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        return withKey(code, salt) { RecoverySlot(salt, iv, PasswordSlots.seal(Cipher.ENCRYPT_MODE, it, iv, secret, CONTEXT), System.currentTimeMillis()) }
    }

    /** @throws RefusedException if it is not the code of [slot] */
    fun open(slot: RecoverySlot, code: String): ByteArray = try {
        withKey(code, slot.salt) { PasswordSlots.seal(Cipher.DECRYPT_MODE, it, slot.iv, slot.key, CONTEXT) }
    } catch (e: AEADBadTagException) {
        throw RefusedException(Refusal.WRONG_CODE, e)
    }

    private fun <T> withKey(code: String, salt: ByteArray, use: (ByteArray) -> T): T {
        val bytes = code.toByteArray()
        val key = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(salt, "HmacSHA256"))
            doFinal(bytes)
        }
        try {
            return use(key)
        } finally {
            bytes.fill(0)
            key.fill(0)
        }
    }
}

/**
 * A copy of the [RecoverySlot] beside the library: a tool that restores the library does not bring the key file along, and that
 * is when the code is needed. As long as there is a valid key file, that one counts, and this one follows it.
 */
internal class RecoveryFile(private val library: File) {
    val file = File("${library.path}.recovery")

    /** For the library that begins with [head]. Null if there is none, or only one of an earlier library or a damaged one. */
    fun read(head: ByteArray?): RecoverySlot? = try {
        val json = JSONObject(String(file.readBytes()))
        if (json.getInt("v") != VERSION || head == null || !json.bytes("head", LibraryFile.HEAD).contentEquals(head)) null
        else RecoverySlot.parse(json.getJSONObject("recovery"))
    } catch (e: IOException) {
        null
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** Make it fit to what is valid now. If that fails, the next start tries again. */
    fun follow(now: LockState) {
        val slot = now.recovery
        if (slot == null || now.head == null) {
            if (file.exists() && file.delete()) syncFolder(library.parentFile!!)
            return
        }
        val bytes = JSONObject().put("v", VERSION).put("head", Base64.encode(now.head)).put("recovery", slot.toJson()).toString().toByteArray()
        val part = File(file.path + ".tmp")
        try {
            if (file.exists() && file.readBytes().contentEquals(bytes)) return
            FileOutputStream(part).use {
                it.write(bytes)
                it.fd.sync()
            }
            if (part.renameTo(file)) syncFolder(library.parentFile!!)
        } catch (e: IOException) {
            android.util.Log.w("RecoveryFile", "The copy of the recovery slot can't be written: ${e.javaClass.simpleName}")
        } finally {
            part.delete()
        }
    }

    private companion object {
        const val VERSION = 1
    }
}
