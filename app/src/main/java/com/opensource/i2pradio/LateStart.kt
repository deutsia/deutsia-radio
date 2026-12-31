package com.opensource.i2pradio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.opensource.i2pradio.alarm.AlarmService

/**
 * A start that has to wait, for Tor or for a playlist. Nothing holds the audio until then, so Android does not
 * say that other music has begun meanwhile, nor that the headphones are gone. Made when the user asks for it.
 */
class LateStart internal constructor(private val musicPlays: () -> Boolean, private val headphones: () -> Set<Int>) {
    constructor(context: Context) : this(context.getSystemService(AudioManager::class.java))
    private constructor(audio: AudioManager) : this(
        { audio.isMusicActive && audio.playsMedia() || AlarmService.state.value?.isRinging == true },
        { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapTo(HashSet()) { it.type }.apply { retainAll(HEADPHONES) } }
    )

    private val musicBefore = musicPlays()
    private val headphonesBefore = headphones()

    /** Not for music that already played: the user wanted the station instead of it. */
    fun otherMusicBegan() = !musicBefore && musicPlays()

    /** The sound would come out of the speaker. */
    fun headphonesGone() = !headphones().containsAll(headphonesBefore)

    private companion object {
        /** For Android a spoken direction and the sound of a game are music too, but they are soon over. */
        fun AudioManager.playsMedia() = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activePlaybackConfigurations.any {
            it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA || it.audioAttributes.usage == AudioAttributes.USAGE_UNKNOWN
        }

        /** Everything outside the phone: a car and a speaker count as well. Many adapters are only a USB device. */
        val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID
        )
    }
}
