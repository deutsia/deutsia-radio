package com.opensource.i2pradio.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingStateTest {

    private val recording = RecordingState(isRecording = true, startTimeMillis = 5, recordingId = 7)

    @Test
    fun `resets when this recording ended`() = assertEquals(RecordingState(), recording.afterEnd(7))

    @Test
    fun `an earlier recording that finishes late changes nothing`() = assertEquals(recording, recording.afterEnd(6))

    @Test
    fun `a refused start shows the recording that is running`() =
        assertEquals(RecordingState(true, 3, 4), recording.afterEnd(7, runningId = 4, runningSince = 3))

    @Test
    fun `a screen that opens during a recording shows it with its real start`() {
        assertEquals(RecordingState(true, 1000L, 7L), RecordingState().whileRunning(7L, 1000L))
        assertEquals(RecordingState(true, 1000L, 7L), RecordingState(true, 5L, 3L).whileRunning(7L, 1000L))
    }

    @Test
    fun `a recording the screen already shows keeps its clock`() {
        val shown = RecordingState(true, 990L, 7L)
        assertEquals(shown, shown.whileRunning(7L, 1000L))
    }
}
