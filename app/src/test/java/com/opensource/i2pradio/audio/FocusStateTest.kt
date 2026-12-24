package com.opensource.i2pradio.audio

import com.opensource.i2pradio.audio.FocusState.Focus
import org.junit.Assert.assertEquals
import org.junit.Test

class FocusStateTest {

    private var state = FocusState()

    private fun on(event: FocusEvent): FocusAction {
        val (next, action) = state.after(event)
        state = next
        return action
    }

    private fun request(result: FocusResult, reconnecting: Boolean = false) =
        on(FocusEvent.Requested(result, reconnecting))

    @Test
    fun `granted focus starts playback`() {
        assertEquals(FocusAction.START, request(FocusResult.GRANTED))
        assertEquals(FocusState(Focus.HELD), state)
    }

    @Test
    fun `delayed focus waits and then plays`() {
        assertEquals(FocusAction.WAIT, request(FocusResult.DELAYED))
        assertEquals(FocusAction.RESUME, on(FocusEvent.Gained))
        assertEquals(FocusState(Focus.HELD), state)
    }

    @Test
    fun `failed focus pauses`() {
        assertEquals(FocusAction.PAUSE, request(FocusResult.FAILED))
        assertEquals(FocusState(), state)
    }

    @Test
    fun `failed focus during a reconnect waits for the next retry`() {
        assertEquals(FocusAction.RETRY_LATER, request(FocusResult.FAILED, reconnecting = true))
        assertEquals(FocusState(), state)
    }

    @Test
    fun `a call pauses and its end resumes once`() {
        request(FocusResult.GRANTED)
        assertEquals(FocusAction.WAIT, on(FocusEvent.LostTransiently(active = true)))
        assertEquals(FocusAction.NONE, on(FocusEvent.LostTransiently(active = false)))
        assertEquals(FocusAction.RESUME, on(FocusEvent.Gained))
        assertEquals(FocusAction.NONE, on(FocusEvent.Gained))
    }

    @Test
    fun `a call during a reconnect resumes afterwards`() {
        request(FocusResult.GRANTED)
        assertEquals(FocusAction.WAIT, on(FocusEvent.LostTransiently(active = true)))
        // A retry that still slipped through is told to wait as well.
        assertEquals(FocusAction.WAIT, request(FocusResult.DELAYED, reconnecting = true))
        assertEquals(FocusAction.RESUME, on(FocusEvent.Gained))
    }

    @Test
    fun `nothing resumes after a call if nothing was playing`() {
        request(FocusResult.GRANTED)
        assertEquals(FocusAction.NONE, on(FocusEvent.LostTransiently(active = false)))
        assertEquals(FocusAction.NONE, on(FocusEvent.Gained))
    }

    @Test
    fun `stop or pause during a call wins over the end of the call`() {
        request(FocusResult.GRANTED)
        on(FocusEvent.LostTransiently(active = true))
        on(FocusEvent.Released)
        assertEquals(FocusAction.NONE, on(FocusEvent.Gained))
        assertEquals(FocusState(), state)
    }

    @Test
    fun `stop while waiting for delayed focus wins`() {
        request(FocusResult.DELAYED)
        on(FocusEvent.Released)
        assertEquals(FocusAction.NONE, on(FocusEvent.Gained))
    }

    @Test
    fun `permanent loss pauses and never resumes`() {
        request(FocusResult.GRANTED)
        assertEquals(FocusAction.PAUSE, on(FocusEvent.LostForGood))
        assertEquals(FocusAction.NONE, on(FocusEvent.Gained))
        assertEquals(FocusState(), state)
    }

    @Test
    fun `permanent loss during a call ends the wait`() {
        request(FocusResult.GRANTED)
        on(FocusEvent.LostTransiently(active = true))
        assertEquals(FocusAction.PAUSE, on(FocusEvent.LostForGood))
        assertEquals(FocusAction.NONE, on(FocusEvent.Gained))
    }

    @Test
    fun `a late loss after a stop changes nothing`() {
        request(FocusResult.GRANTED)
        on(FocusEvent.Released)
        assertEquals(FocusAction.NONE, on(FocusEvent.LostForGood))
        assertEquals(FocusAction.NONE, on(FocusEvent.LostTransiently(active = true)))
        assertEquals(FocusState(), state)
    }

    @Test
    fun `another station keeps the focus`() {
        request(FocusResult.GRANTED)
        on(FocusEvent.StationChosen)
        assertEquals(FocusState(Focus.HELD), state)
    }

    @Test
    fun `another station chosen during a call does not resume the old one`() {
        request(FocusResult.GRANTED)
        on(FocusEvent.LostTransiently(active = true))
        on(FocusEvent.StationChosen)
        assertEquals(FocusAction.NONE, on(FocusEvent.Gained))
        assertEquals(FocusState(Focus.HELD), state)
    }

    private fun way(loaded: Boolean = true, playing: Boolean = false, live: Boolean = false, sameRoute: Boolean = true) =
        ResumeWay.of(loaded, playing, live, sameRoute)

    @Test
    fun `play continues a stream with a position but reconnects a live one`() {
        assertEquals(ResumeWay.CONTINUE, way())
        assertEquals(ResumeWay.RECONNECT, way(live = true))
    }

    @Test
    fun `play does nothing while it already plays or loads`() {
        assertEquals(ResumeWay.NOTHING, way(playing = true))
        assertEquals(ResumeWay.NOTHING, way(playing = true, live = true))
    }

    @Test
    fun `play connects again without a usable player`() {
        assertEquals(ResumeWay.RECONNECT, way(loaded = false))
        assertEquals(ResumeWay.RECONNECT, way(loaded = false, playing = true))
    }

    @Test
    fun `a changed route is never continued`() {
        assertEquals(ResumeWay.RECONNECT, way(sameRoute = false))
    }
}
