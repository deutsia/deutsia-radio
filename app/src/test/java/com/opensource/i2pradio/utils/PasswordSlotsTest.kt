package com.opensource.i2pradio.utils

import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import java.util.Random
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class PasswordSlotsTest {

    /** As the Keystore, but it can fail. */
    private class FakePhone : PhoneKeys {
        val keys = mutableMapOf<String, ByteArray>()
        val broken = mutableSetOf<String>()
        var failures = 0

        override fun make(alias: String) {
            fail()
            assertFalse("A key was made anew under its name", alias in keys)
            keys[alias] = newSecret()
        }

        override fun hmac(alias: String, data: ByteArray): ByteArray {
            fail()
            if (alias in broken) throw GeneralSecurityException("Broken")
            val key = keys[alias] ?: throw GeneralSecurityException("There is no key")
            return Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
        }

        private fun fail() {
            if (failures > 0) { failures--; throw GeneralSecurityException("For a moment") }
        }
    }

    private val phone = FakePhone()
    private val waits = mutableListOf<Long>()
    private var maxMemory = Int.MAX_VALUE
    private val costs = mutableListOf<Cost>()

    private val argon2 = Stretcher { password, salt, cost ->
        costs += cost
        if (cost.memoryKib > maxMemory) throw OutOfMemoryError("For the test")
        ByteArray(32).also {
            Argon2BytesGenerator().apply {
                init(Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withSalt(salt).withMemoryAsKB(cost.memoryKib).withIterations(cost.passes).withParallelism(cost.lanes).build())
            }.generateBytes(password, it)
        }
    }

    private fun slots(isLowRam: Boolean = false) = PasswordSlots(argon2, phone, isLowRam) { waits += it }
    private val secret = newSecret()
    private fun chars(text: String) = text.toCharArray()
    private fun refusal(work: () -> Unit) = assertThrows(RefusedException::class.java) { work() }.why

    @Test
    fun onlyThePasswordOpensIt() {
        val slots = slots()
        for (password in listOf("nur ein Test", "Zwölf Boxkämpfer 🥊", " 密码 ", "x")) {
            val made = slots.create(chars(password), secret.copyOf())
            assertArrayEquals(secret, slots.open(made.slot!!, chars(password)).secret)
            assertEquals(Refusal.WRONG_PASSWORD, refusal { slots.open(made.slot, chars("$password ")) })
            assertEquals(Refusal.WRONG_PASSWORD, refusal { slots.open(made.slot, chars("")) })
        }
        assertEquals(emptyList<Long>(), waits)
    }

    /** The file alone must not be enough to guess the password. */
    @Test
    fun anotherPhoneDoesNotOpenIt() {
        val slots = slots()
        val made = slots.create(chars("a"), secret).slot!!
        phone.keys[made.alias] = newSecret()
        costs.clear()
        assertEquals(Refusal.KEY_STORE, refusal { slots.open(made, chars("a")) })
        assertEquals("Known before the slow part", emptyList<Cost>(), costs)
        phone.keys.clear()
        assertEquals(Refusal.KEY_STORE, refusal { slots.open(made, chars("a")) })
        assertEquals(listOf(100L, 500L, 1500L), waits)
        assertTrue("None is made while opening", phone.keys.isEmpty())
    }

    @Test
    fun aProblemOfAMomentIsWaitedFor() {
        val slots = slots()
        phone.failures = 2
        val made = slots.create(chars("a"), secret).slot!!
        phone.failures = 1
        assertArrayEquals(secret, slots.open(made, chars("a")).secret)
        phone.failures = 3
        assertArrayEquals(secret, slots.open(made, chars("a")).secret)
    }

    @Test
    fun aWorkingKeyIsUsedAgainAndABrokenOneLeftAlone() {
        val slots = slots()
        val first = slots.create(chars("a"), secret)
        val second = slots.create(chars("b"), secret, first.slot)
        assertEquals(first.slot!!.alias, second.slot!!.alias)
        assertFalse(first.slot.salt.contentEquals(second.slot.salt))
        phone.broken += first.slot.alias
        val third = slots.create(chars("c"), secret, second.slot)
        assertNotEquals(first.slot.alias, third.slot!!.alias)
        assertTrue(first.slot.alias in phone.keys)
        assertArrayEquals(secret, slots.open(third.slot, chars("c")).secret)
        phone.failures = Int.MAX_VALUE
        assertEquals(Refusal.KEY_STORE, refusal { slots.create(chars("d"), secret, third.slot) })
    }

    @Test
    fun anotherSecretNeedsNoSecondRun() {
        val slots = slots()
        val made = slots.create(chars("a"), secret)
        costs.clear()
        val other = newSecret()
        val again = slots.rewrap(made, other)
        assertEquals(0, costs.size)
        assertFalse(made.slot!!.iv.contentEquals(again.slot!!.iv))
        assertArrayEquals(other, slots.open(again.slot, chars("a")).secret)
        assertArrayEquals(secret, slots.open(made.slot, chars("a")).secret)
    }

    @Test
    fun aShortMemoryIsNoWrongPassword() {
        val slots = slots()
        val strong = slots.create(chars("a"), secret).slot!!
        assertEquals(PasswordSlots.STRONG, strong.cost)
        assertFalse(slots.isWeak(strong))

        maxMemory = PasswordSlots.WEAK.memoryKib
        val weak = slots.create(chars("a"), secret).slot!!
        assertEquals(PasswordSlots.WEAK, weak.cost)
        assertArrayEquals(secret, slots.open(weak, chars("a")).secret)
        assertTrue(slots.isWeak(weak))
        assertFalse("This phone can't do better", slots(isLowRam = true).isWeak(weak))
        var asked = 0
        slots.makeRoom = { asked++ }
        assertEquals(Refusal.NO_MEMORY, refusal { slots.open(strong, chars("a")) })
        assertEquals(1, asked)
        slots.makeRoom = { maxMemory = Int.MAX_VALUE }
        assertArrayEquals(secret, slots.open(strong, chars("a")).secret)

        maxMemory = 0
        slots.makeRoom = {}
        assertEquals(Refusal.NO_MEMORY, refusal { slots.create(chars("a"), secret) })
        maxMemory = Int.MAX_VALUE
        assertEquals(PasswordSlots.WEAK, slots(isLowRam = true).create(chars("a"), secret).slot!!.cost)
    }

    /** The numbers are part of what the key is made of. */
    @Test
    fun aChangedSlotOpensNothing() {
        val slots = slots()
        val made = slots.create(chars("a"), secret).slot!!
        fun changed(cost: Cost = made.cost, key: ByteArray = made.key) = PasswordSlot(cost, made.salt, made.alias, made.check, made.iv, key)
        assertEquals(Refusal.WRONG_PASSWORD, refusal { slots.open(changed(key = made.key.copyOf().also { it[3]++ }), chars("a")) })
        assertEquals(Refusal.WRONG_PASSWORD, refusal { slots.open(changed(Cost(8192, 1, 1)), chars("a")) })
    }

    @Test
    fun pbkdf2IsTheSameAsThatOfBouncyCastle() {
        val random = Random(5)
        repeat(1_000) { run ->
            val key = ByteArray(32).also(random::nextBytes)
            if (run % 4 == 0) key[31] = 0
            if (run % 5 == 0) key[0] = 0
            val salt = ByteArray(16).also(random::nextBytes)
            val rounds = 1 + random.nextInt(20)
            val expected = PKCS5S2ParametersGenerator(SHA512Digest()).run {
                init(key, salt, rounds)
                (generateDerivedMacParameters(256) as KeyParameter).key
            }
            assertArrayEquals(expected, PasswordHashUtil.pbkdf2HmacSha512(key, salt, rounds))
        }
    }
}
