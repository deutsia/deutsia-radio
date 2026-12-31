package com.opensource.i2pradio.ui.state

import androidx.compose.runtime.Immutable
import com.opensource.i2pradio.R
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.tor.TorManager.TorState

/** A button of the notification and of the media controls. */
enum class MediaButton { PREVIOUS, STOP, PLAY, NEXT, LIKE, UNLIKE, STOP_RECORDING, START_TOR, CLOSE }

/** What the notification and the media controls of the system say. The words are those of the mini player. */
@Immutable
data class MediaWords(
    val title: Say,
    val detail: Say?,
    /** In this order. The first three also show while the notification is folded. */
    val buttons: List<MediaButton>,
    /** The names are replaced, and the picture has to be as well. */
    val hidden: Boolean = false,
    /** The recording of the user is named beside the station. */
    val recording: RecordingUiState? = null
)

private fun plain(text: String) = Say(R.string.sheet_name, text)

/**
 * Null while no station is chosen.
 *
 * @param liked null if that is not known, for example while the library is locked
 * @param hidden the phone is locked and names may not be shown there. The state still is.
 */
fun mediaWords(
    playback: PlaybackUiState, route: RouteUiState, canSkip: Boolean, liked: Boolean?, hidden: Boolean,
    /** [hidden] also while the phone is unlocked. */
    isEncrypted: Boolean = false
): MediaWords? {
    val station = playback.station ?: return null
    val mini = miniPlayer(playback, route) ?: return null
    val name = plain(station.name)
    val song = (playback.title ?: playback.song)?.let(::plain)
    val playing = playback.phase == Phase.PLAYING
    val isState = !playing && mini.title != name
    val startsTor = mini.button == MiniButton.START_TOR
    val refusal = route.now?.takeIf { it.doing == Doing.REFUSED }?.refusal
    val waitsForTor = playback.phase == Phase.BLOCKED && refusal == BlockReason.TOR_NOT_CONNECTED && route.tor == TorState.STARTING

    val middle = if (playback.phase.active) MediaButton.STOP else MediaButton.PLAY
    val last = when {
        playback.recording != null -> MediaButton.STOP_RECORDING
        !playback.phase.active -> MediaButton.CLOSE
        hidden -> null
        liked != null -> if (liked) MediaButton.UNLIKE else MediaButton.LIKE
        else -> null
    }
    val buttons = when {
        startsTor -> listOf(MediaButton.START_TOR, MediaButton.CLOSE)
        // Playing now would only be refused again.
        waitsForTor -> listOf(MediaButton.CLOSE)
        else -> listOfNotNull(
            MediaButton.PREVIOUS.takeIf { canSkip }, middle, MediaButton.NEXT.takeIf { canSkip }, last
        )
    }
    val recording = playback.recording?.takeIf { it.phase != RecordingPhase.WAITING }
    if (hidden) return MediaWords(
        when {
            playing -> Say(R.string.media_hidden_playing)
            isState -> mini.title
            else -> Say(R.string.app_name)
        },
        Say(if (isEncrypted) R.string.media_hidden_encrypted else R.string.media_hidden), buttons, hidden = true, recording = recording
    )

    // "Through" only while the station really plays that way.
    val way = route.wayOf(station, current = true).let {
        when {
            !playback.phase.onAir -> it.willUse
            it == Way.TOR -> Say(R.string.sheet_through_tor)
            it == Way.I2P -> Say(R.string.sheet_through_i2p)
            it == Way.PROXY -> Say(R.string.sheet_through_proxy)
            else -> Say(R.string.way_direct)
        }
    }
    val detail = when {
        playing && song != null -> playback.artist?.takeIf { playback.title != null }
            ?.let { Say(R.string.media_three, it, station.name, way) } ?: Say(R.string.media_two, station.name, way)
        isState -> mini.detail
        else -> way
    }
    return MediaWords(if (playing) song ?: name else mini.title, detail, buttons, recording = recording)
}
