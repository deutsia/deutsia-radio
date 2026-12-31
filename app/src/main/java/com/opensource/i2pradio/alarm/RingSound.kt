package com.opensource.i2pradio.alarm

/** What should be heard. */
enum class Sound {
    NOTHING,
    STATION,
    /** The alarm sound of the phone. */
    PHONE,
    /** The same, but softly. */
    PHONE_QUIET
}

enum class StationSound {
    /** Nothing to wait for: there is no station or no way to it, or it does not answer. */
    MISSING,
    CONNECTING,
    /** The player runs, and there is sound in what it plays. */
    HEARD
}

/** Everything the choice depends on. Times are of a clock that goes on evenly. */
data class RingMoment(
    val now: Long,
    /** When the alarm is set to. */
    val ringAt: Long,
    val station: StationSound,
    /** Since when [station] is as it is. */
    val since: Long,
    /** When the app began to look for the station. */
    val beganAt: Long,
    val isInCall: Boolean = false,
    /** The app has died twice while ringing, and the station may be why. */
    val avoidsStation: Boolean = false,
    /** Of an app, which may have forgotten to end it, or the user has fallen asleep over it. */
    val isInternetCall: Boolean = false
)

/**
 * Decides whether the station or the phone sounds. The one rule: from [GRACE_MILLIS] after the
 * time of the alarm on, the answer is never [Sound.NOTHING]. Made anew for each ring.
 */
class RingSound {
    private var current = Sound.NOTHING
    private var losses = 0
    private var hadStation = false
    private var internetCallSince: Long? = null

    fun next(moment: RingMoment): Sound {
        if (moment.now < moment.ringAt) return Sound.NOTHING
        current = choose(moment)
        return current
    }

    private fun choose(moment: RingMoment): Sound {
        val hadStation = hadStation
        this.hadStation = false
        internetCallSince = if (moment.isInternetCall) internetCallSince ?: moment.now else null
        if (moment.isInCall || internetCallSince?.let { moment.now - it < SOFT_MILLIS } == true) return Sound.PHONE_QUIET
        if (moment.avoidsStation || losses >= MAX_LOSSES) return Sound.PHONE
        val lasted = moment.now - moment.since
        if (hadStation) {
            val stays = when (moment.station) {
                StationSound.HEARD -> true
                StationSound.CONNECTING -> lasted < GAP_MILLIS
                StationSound.MISSING -> false
            }
            this.hadStation = stays
            if (!stays) losses++
            return if (stays) Sound.STATION else Sound.PHONE
        }
        // Over the sound of the phone it has to prove itself.
        if (moment.station == StationSound.HEARD && (current == Sound.NOTHING || lasted >= PROOF_MILLIS)) {
            this.hadStation = true
            return Sound.STATION
        }
        val waits = current == Sound.NOTHING && moment.station == StationSound.CONNECTING &&
            moment.now < minOf(moment.beganAt, moment.ringAt) + GRACE_MILLIS
        return if (waits) Sound.NOTHING else Sound.PHONE
    }

    companion object {
        /** How long a station may take that is asked only when the alarm should ring already. */
        const val GRACE_MILLIS = 20_000L
        /** A gap in the station that is not filled. */
        const val GAP_MILLIS = 8_000L
        const val PROOF_MILLIS = 3_000L
        /** How long it is soft in an internet call. */
        const val SOFT_MILLIS = 60_000L
        /** After that it stays with the phone, so that it doesn't go back and forth. */
        const val MAX_LOSSES = 3
    }
}

/** How loud the station and the phone are, from 0 to 1. One is turned down while the other is turned up. */
class RingVolume {
    var station = 0f
        private set
    var phone = 0f
        private set
    private var soundsSince: Long? = null
    private var last = 0L

    fun step(sound: Sound, now: Long) {
        val passed = now - last
        last = now
        if (sound == Sound.NOTHING) {
            station = 0f
            phone = 0f
            return
        }
        val begin = soundsSince ?: now.also { soundsSince = it }
        val loud = (START + (1 - START) * (now - begin) / RISE_MILLIS).coerceAtMost(1f)
        val isFirst = begin == now
        // The first one does not have to replace anything.
        val change = if (isFirst) 1f else passed.toFloat() / FADE_MILLIS
        station = towards(station, if (sound == Sound.STATION) loud else 0f, change)
        phone = towards(phone, if (sound == Sound.PHONE) loud else if (sound == Sound.PHONE_QUIET) QUIET else 0f, change)
    }

    private fun towards(from: Float, to: Float, change: Float) =
        if (from < to) (from + change).coerceAtMost(to) else (from - change).coerceAtLeast(to)

    companion object {
        const val START = 0.2f
        const val RISE_MILLIS = 15_000L
        const val FADE_MILLIS = 2_000L
        const val QUIET = 1 / 8f
    }
}
