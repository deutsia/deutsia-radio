package com.opensource.i2pradio.utils

import androidx.compose.ui.text.AnnotatedString
import com.opensource.i2pradio.ui.parts.inGroups
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class RecoveryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val secret = ByteArray(32) { (it * 11 + 1).toByte() }
    private val head = ByteArray(16) { (it + 100).toByte() }
    private val library by lazy { File(folder.root, "radio_database") }
    private val copy by lazy { RecoveryFile(library) }
    private fun slot(salt: ByteArray = ByteArray(16)) = PasswordSlot(Cost(65536, 3, 1), salt, "deutsia_lock_ab", ByteArray(16), ByteArray(12), ByteArray(48))
    private fun state(code: RecoverySlot?, head: ByteArray? = this.head) = LockState(true, head, slot(), recovery = code)

    private fun refuses(slot: RecoverySlot, code: String) =
        assertEquals(code, Refusal.WRONG_CODE, assertThrows(RefusedException::class.java) { Recovery.open(slot, code) }.why)

    @Test
    fun aCodeHas130RandomBitsAndNothingThatLooksLikeSomethingElse() {
        val codes = List(2000) { Recovery.newCode() }
        assertEquals(codes.size, codes.toSet().size)
        assertTrue(codes.all { it.length == 26 && Recovery.strangerIn(it) == null && Recovery.clean(it) == it })
        val used = codes.joinToString("").groupingBy { it }.eachCount()
        assertEquals("0123456789ABCDEFGHJKMNPQRSTVWXYZ".toSet(), used.keys)
        // 1625 of each are expected, and 200 away from that is five times as far as chance usually goes
        assertTrue("$used", used.values.all { it in 1425..1825 })
    }

    @Test
    fun onlyTheWholeCodeOpensTheKey() {
        val code = Recovery.newCode()
        val slot = Recovery.close(code, secret)
        assertArrayEquals(secret, Recovery.open(slot, code))
        for (i in code.indices) refuses(slot, code.replaceRange(i, i + 1, if (code[i] == '7') "8" else "7"))
        listOf("", code.dropLast(1), code + "0", code.reversed(), code.lowercase(), Recovery.newCode()).forEach { refuses(slot, it) }
        // The same code never gives the same slot
        assertNotEquals(slot.key.toList(), Recovery.close(code, secret).key.toList())
        refuses(RecoverySlot(slot.salt, slot.iv, slot.key.copyOf().also { it[5]++ }, slot.made), code)
        refuses(RecoverySlot(slot.salt.copyOf().also { it[5]++ }, slot.iv, slot.key, slot.made), code)
    }

    /** What a later version must still be able to read. */
    @Test
    fun theKeyIsClosedAsThePlanSays() {
        val code = "0123456789ABCDEFGHJKMNPQRS"
        val salt = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12) { (it * 3).toByte() }
        val key = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(salt, "HmacSHA256")); doFinal(code.toByteArray()) }
        val closed = PasswordSlots.seal(Cipher.ENCRYPT_MODE, key, iv, secret, "deutsia-keys/1/recovery".toByteArray())
        assertArrayEquals(secret, Recovery.open(RecoverySlot(salt, iv, closed, 0), code))
    }

    @Test
    fun aCodeIsReadAsItWasMeant() {
        assertEquals("0123456789ABCDEFGHJKMNPQRS", Recovery.clean(" o123-4567 89ab\ncdef\tghjk mnpq\u2013rs"))
        assertEquals("1100", Recovery.clean("iLoO"))
        assertNull(Recovery.strangerIn(Recovery.clean("il oa z9")))
        assertEquals("U", Recovery.strangerIn(Recovery.clean("ab u")))
        assertEquals("ü", Recovery.strangerIn(Recovery.clean("abü!")))
        assertEquals("\uD83D\uDE00", Recovery.strangerIn(Recovery.clean("a\uD83D\uDE00")))
    }

    @Test
    fun theGroupsKeepTheCursorInItsPlace() {
        for ((typed, shown) in mapOf("" to "", "ABCD" to "ABCD", "ABCDE" to "ABCD E", "0123456789" to "0123 4567 89")) {
            val text = inGroups(AnnotatedString(typed))
            assertEquals(shown, text.text.text)
            val map = text.offsetMapping
            for (i in 0..typed.length) {
                val at = map.originalToTransformed(i)
                assertEquals(typed.take(i), shown.take(at).replace(" ", ""))
                assertEquals(i, map.transformedToOriginal(at))
            }
            for (i in 0..shown.length) assertEquals(shown.take(i).replace(" ", "").length, map.transformedToOriginal(i))
        }
    }

    @Test
    fun theKeyFileKeepsTheCodeAndTheNews() {
        val code = Recovery.close(Recovery.newCode(), secret)
        val news = RecoveryNews(RecoveryNews.What.USED, 5)
        val file = KeyFile(1, LockState(true, head, slot(), recovery = code, news = news), state(code))
        val read = KeyFile.parse(file.toBytes())
        assertArrayEquals(file.toBytes(), read.toBytes())
        assertArrayEquals(code.key, read.now.recovery!!.key)
        assertEquals(code.made, read.now.recovery.made)
        assertEquals(RecoveryNews.What.USED to 5L, read.now.news!!.run { what to at })
        assertNull(read.next!!.news)
        val changed = read.now.copy(password = slot(ByteArray(16) { 1 }))
        assertEquals("Another way to the same key leaves the code", code.made, changed.recovery!!.made)
        assertNull(read.now.copy(recovery = null, news = null).run { this.recovery ?: this.news })
        fun isDamaged(change: JSONObject.() -> Unit) = assertThrows(KeyFile.DamagedException::class.java) {
            KeyFile.parse(JSONObject(String(file.toBytes())).apply { getJSONObject("now").change() }.toString().toByteArray())
        }
        isDamaged { getJSONObject("recovery").put("key", "AAAA") }
        isDamaged { getJSONObject("recovery").remove("made") }
        isDamaged { getJSONObject("news").put("what", "something") }
    }

    // ===== The file beside the library =====

    @Test
    fun theCopyFollowsWhatIsValid() {
        val first = Recovery.close(Recovery.newCode(), secret)
        copy.follow(state(null))
        assertFalse(copy.file.exists())
        copy.follow(state(first))
        assertEquals("radio_database.recovery", copy.file.name)
        assertArrayEquals(first.key, copy.read(head)!!.key)
        val second = Recovery.close(Recovery.newCode(), secret)
        copy.follow(state(second))
        assertArrayEquals(second.key, copy.read(head)!!.key)
        copy.follow(state(second, head = null))
        assertFalse("Nobody could tell what it belongs to", copy.file.exists())
        copy.follow(state(second))
        copy.follow(LockState(false, null, null))
        assertFalse(copy.file.exists())
        assertEquals(emptyList<String>(), folder.root.list()!!.toList())
    }

    @Test
    fun anOldOrDamagedCopyIsNone() {
        val code = Recovery.close(Recovery.newCode(), secret)
        assertNull("There is none", copy.read(head))
        copy.follow(state(code))
        val whole = copy.file.readBytes()
        assertNull("The library is another one", copy.read(ByteArray(16)))
        assertNull(copy.read(null))
        for (length in listOf(0, 1, whole.size / 2, whole.size - 1)) {
            copy.file.writeBytes(whole.copyOf(length))
            assertNull(copy.read(head))
        }
        fun edited(change: JSONObject.() -> Unit) = copy.file.writeBytes(JSONObject(String(whole)).apply(change).toString().toByteArray())
        for (change in listOf<JSONObject.() -> Unit>(
            { put("v", 2) }, { remove("v") }, { put("head", "not Base64!") }, { remove("recovery") }, { getJSONObject("recovery").put("salt", "AAAA") }
        )) {
            edited(change)
            assertNull(copy.read(head))
        }
        // It is written again
        copy.follow(state(code))
        assertArrayEquals(whole, copy.file.readBytes())
    }

    @Test
    fun withoutRoomTheOldCopyStaysAndNothingFails() {
        val first = Recovery.close(Recovery.newCode(), secret)
        copy.follow(state(first))
        val part = File(folder.root, "radio_database.recovery.tmp")
        assertTrue(File(part, "in the way").mkdirs())
        copy.follow(state(Recovery.close(Recovery.newCode(), secret)))
        assertArrayEquals(first.key, copy.read(head)!!.key)
    }
}
