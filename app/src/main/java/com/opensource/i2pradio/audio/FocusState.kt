package com.opensource.i2pradio.audio

/** What the system answered when we asked for audio focus. */
enum class FocusResult { GRANTED, DELAYED, FAILED }

sealed interface FocusEvent {
    /** We asked for focus, because the user pressed play or a dropped stream is retried. */
    data class Requested(val result: FocusResult, val reconnecting: Boolean) : FocusEvent
    data object Gained : FocusEvent
    /** E.g. a phone call. [active] if we were playing or on the way to it. */
    data class LostTransiently(val active: Boolean) : FocusEvent
    data object LostForGood : FocusEvent
    /** Another station was chosen while we may still hold focus or wait for it. */
    data object StationChosen : FocusEvent
    /** Playback was stopped or paused, by the user or because it failed. */
    data object Released : FocusEvent
}

enum class FocusAction {
    NONE,
    /** Focus is ours: play. */
    START,
    /** Someone else has the audio, e.g. a call. Stay silent; [FocusEvent.Gained] will follow. */
    WAIT,
    /** No focus now, but the stream is being recovered anyway: use the next retry. */
    RETRY_LATER,
    /** Playback was waiting or interrupted, and the audio is ours again. */
    RESUME,
    /** Fall silent and show paused until the user presses play. */
    PAUSE
}

/**
 * Whether we own the audio and whether an interruption ends in playing again.
 * Holds no Android types, so that every case can be tested.
 */
data class FocusState(val focus: Focus = Focus.NONE, val resumeOnGain: Boolean = false) {

    enum class Focus {
        /** Not asked for, given back, refused, or taken for good. */
        NONE,
        /** Our request is registered, but someone else has the audio for now. */
        WAITING,
        HELD
    }

    fun after(event: FocusEvent): Pair<FocusState, FocusAction> = when (event) {
        is FocusEvent.Requested -> when (event.result) {
            FocusResult.GRANTED -> FocusState(Focus.HELD) to FocusAction.START
            FocusResult.DELAYED -> FocusState(Focus.WAITING, resumeOnGain = true) to FocusAction.WAIT
            FocusResult.FAILED ->
                FocusState() to if (event.reconnecting) FocusAction.RETRY_LATER else FocusAction.PAUSE
        }
        FocusEvent.Gained -> when {
            // A message that was already on its way when we gave the request back.
            focus == Focus.NONE -> this to FocusAction.NONE
            else -> FocusState(Focus.HELD) to if (resumeOnGain) FocusAction.RESUME else FocusAction.NONE
        }
        is FocusEvent.LostTransiently -> when (focus) {
            Focus.HELD -> FocusState(Focus.WAITING, resumeOnGain = event.active) to
                if (event.active) FocusAction.WAIT else FocusAction.NONE
            else -> this to FocusAction.NONE
        }
        FocusEvent.LostForGood ->
            FocusState() to if (focus == Focus.NONE) FocusAction.NONE else FocusAction.PAUSE
        FocusEvent.StationChosen -> copy(resumeOnGain = false) to FocusAction.NONE
        FocusEvent.Released -> FocusState() to FocusAction.NONE
    }
}

/** How to go on with the station that is loaded, when play is pressed or an interruption ends. */
enum class ResumeWay {
    /** It plays or loads already. */
    NOTHING,
    /** Go on where it was paused. */
    CONTINUE,
    /** Connect again, which also checks anew whether the route is allowed. */
    RECONNECT;

    companion object {
        /**
         * @param loaded the player holds the stream: neither missing, failed nor at its end
         * @param playing the player is not paused
         * @param live there is no position to go back to, only an old buffer
         * @param sameRoute the settings and Tor would still give the route the player uses
         */
        fun of(loaded: Boolean, playing: Boolean, live: Boolean, sameRoute: Boolean): ResumeWay = when {
            loaded && playing -> NOTHING
            loaded && !live && sameRoute -> CONTINUE
            else -> RECONNECT
        }
    }
}
