package com.opensource.i2pradio.utils

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.net.Socket

/**
 * The fingerprint sensor of an emulator, and the lock of its screen. Fingers are numbers. They are laid on it through the console
 * of the emulator, which needs its port and the content of ~/.emulator_console_auth_token:
 * am instrument -e console 5584 -e token ... Without them the tests that use it are skipped.
 */
internal class Sensor {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val port = InstrumentationRegistry.getArguments().getString("console")?.toInt()
    private val token = InstrumentationRegistry.getArguments().getString("token")

    fun isNeeded() = assumeTrue("Needs the console of an emulator", port != null && token != null)

    private fun shell(command: String): String = test.uiAutomation.executeShellCommand(command).use {
        java.io.FileInputStream(it.fileDescriptor).bufferedReader().readText()
    }

    private fun console(vararg commands: String) = Socket("10.0.2.2", port!!).use { socket ->
        val answers = socket.getInputStream().bufferedReader()
        fun answer(): Unit = generateSequence { answers.readLine() ?: error("The console was closed") }.first { it.startsWith("OK") || it.startsWith("KO") }
            .let { assertTrue(it, it.startsWith("OK")) }
        answer()
        for (command in listOf("auth $token") + commands) {
            socket.getOutputStream().write("$command\n".toByteArray())
            answer()
            Thread.sleep(300)
        }
    }

    fun touch(finger: Int) {
        console("finger touch $finger", "finger remove")
        Thread.sleep(500)
    }

    fun lockPhone() {
        shell("svc power stayon true")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("locksettings set-pin $PIN")
    }

    /**
     * The fingers go with the lock of the phone. Take them away with [forget] first where it doesn't matter: with the lock
     * alone, the sensor of the emulator forgets them and the settings of the phone sometimes don't, and then nobody can remove them.
     */
    fun unlockPhone() {
        shell("locksettings clear --old $PIN")
        shell("svc power stayon false")
    }

    /** What is on the screen, whoever it belongs to. */
    private fun nodes(): List<AccessibilityNodeInfo> {
        fun all(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> = listOf(node) + (0 until node.childCount).mapNotNull(node::getChild).flatMap(::all)
        return test.uiAutomation.rootInActiveWindow?.let(::all).orEmpty()
    }

    fun texts() = nodes().mapNotNull { it.text?.toString() }

    fun isShown(text: String) = nodes().any { it.text?.toString().equals(text, ignoreCase = true) }

    fun press(text: String) = nodes().first { it.text?.toString().equals(text, ignoreCase = true) }.let {
        assertTrue((generateSequence(it) { node -> node.parent }.first { node -> node.isClickable }).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun settings(): List<AccessibilityNodeInfo> = nodes().filter { it.packageName?.toString() == "com.android.settings" }
    private fun List<AccessibilityNodeInfo>.button(vararg words: String) = firstOrNull { it.isClickable && it.text?.toString()?.lowercase() in words }

    /** @return whether the settings ask for the lock of the phone. Nothing is typed before their field has the focus. */
    private fun answers(shown: List<AccessibilityNodeInfo>): Boolean {
        val pin = shown.firstOrNull { it.viewIdResourceName?.endsWith("password_entry") == true } ?: return false
        if (pin.isFocused) {
            shell("input text $PIN")
            shell("input keyevent KEYCODE_ENTER")
            Thread.sleep(1_000)
        } else pin.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return true
    }

    /** Through the settings of the phone, as the user does it. [step] is done with what they show, until it says that it is over. */
    private fun inSettings(action: String, step: (List<AccessibilityNodeInfo>) -> Boolean) {
        shell("am start -W -a $action -f 0x10008000")
        val end = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < end) {
            Thread.sleep(500)
            val shown = settings()
            if (shown.isEmpty() || answers(shown)) continue
            if (step(shown)) return Thread.sleep(1_000)
        }
        throw AssertionError("The settings of the phone show something else: ${texts()}")
    }

    /** The words are those of the images for API 24 to 34, in English. */
    fun enrol(finger: Int) {
        // The page of API 30 sometimes never turns the sensor on. Only opening it again helps.
        for (attempt in 1..4) {
            var touches = 0
            var isDone = false
            inSettings("android.settings.FINGERPRINT_ENROLL") { shown ->
                val done = shown.button("done")
                val next = shown.button("more", "i agree", "agree", "next", "start", "continue")
                if (done == null && next == null) {
                    touch(finger)
                    touches++
                } else (done ?: next)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                isDone = done != null
                isDone || touches == 15
            }
            if (isDone) return
        }
        throw AssertionError("The finger was not taken: ${texts()}")
    }

    /** Takes the first [count] fingers away from the phone, or all of them. */
    fun forget(count: Int = Int.MAX_VALUE) {
        var left = count
        val isOld = Build.VERSION.SDK_INT < Build.VERSION_CODES.S
        inSettings(if (isOld) "android.settings.SECURITY_SETTINGS" else "android.settings.FINGERPRINT_SETTINGS") { shown ->
            val sure = shown.button("delete", "yes, remove")
            val delete = shown.firstOrNull { it.viewIdResourceName?.endsWith("delete_button") == true }
            val isList = shown.any { it.text?.toString()?.lowercase() == "add fingerprint" }
            when {
                sure != null -> {
                    sure.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    left--
                    Thread.sleep(1_000)
                }
                isList && (delete == null || left == 0) -> return@inSettings true
                delete != null -> delete.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                isOld -> shown.firstOrNull { it.text?.toString() in listOf("Fingerprint", "Pixel Imprint") }
                    ?.let { generateSequence(it) { node -> node.parent }.firstOrNull { node -> node.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            }
            false
        }
    }

    private companion object {
        const val PIN = "1357"
    }
}
