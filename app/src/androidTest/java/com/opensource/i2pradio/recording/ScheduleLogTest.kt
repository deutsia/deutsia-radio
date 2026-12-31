package com.opensource.i2pradio.recording

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.utils.withoutRoomForSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ScheduleLogTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val window = RecordingWindow(1000, 2000)

    @Before
    @After
    fun clean() {
        context.deleteSharedPreferences(FILE)
    }

    @Test
    fun keepsEverything() {
        val histories = mapOf(
            1L to ScheduleHistory(window, 7),
            2L to ScheduleHistory(null, 0, ScheduleRun(window)),
            3L to ScheduleHistory(
                window, 8, ScheduleRun(window, RunState.PARTLY, RunReason.BLOCKED, 900, listOf("Music/Ä \"1\".mp3", "b"))
            )
        )
        ScheduleLog(context, FILE).update { histories }
        assertEquals(histories, ScheduleLog(context, FILE).all())
        assertFalse(File(context.dataDir, "shared_prefs/$FILE.xml").readText().contains("Music"))
    }

    @Test
    fun aRunIsChangedAlone() {
        val log = ScheduleLog(context, FILE)
        log.update { mapOf(1L to ScheduleHistory(window, 7)) }
        log.updateRun(1) { ScheduleRun(window) }
        log.updateRun(1) { null }
        log.updateRun(2) { ScheduleRun(window) }
        assertEquals(setOf(1L), log.all().keys)
        log.updateRun(1) { it!!.copy(recordedMillis = 5) }
        assertEquals(ScheduleHistory(window, 7, ScheduleRun(window, recordedMillis = 5)), log.all()[1])
    }

    @Test
    fun aDamagedFileIsMadeAnew() {
        ScheduleLog(context, FILE).update { mapOf(1L to ScheduleHistory(window, 7)) }
        val raw = context.getSharedPreferences(FILE, 0)
        raw.edit().apply { raw.all.keys.forEach { putString(it, "00ff") } }.commit()
        val log = ScheduleLog(context, FILE)
        assertTrue(log.all().isEmpty())
        log.update { mapOf(2L to ScheduleHistory(window, 9)) }
        assertEquals(setOf(2L), ScheduleLog(context, FILE).all().keys)
    }

    @Test
    fun saysWhetherItIsOnTheDisk() {
        val log = ScheduleLog(context, FILE)
        assertEquals(true, log.update { mapOf(1L to ScheduleHistory(window, 7)) })
        withoutRoomForSettings(context) { assertEquals(false, log.update { mapOf(1L to ScheduleHistory(window, 8)) }) }
        assertEquals(true, log.update { mapOf(1L to ScheduleHistory(window, 9)) })
    }

    private companion object {
        const val FILE = "schedule_log_test"
    }
}
