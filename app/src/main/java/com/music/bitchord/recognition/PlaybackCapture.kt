package com.music.bitchord.recognition

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import kotlin.math.abs

/**
 * Song recognition for music the microphone can't hear: what this phone is
 * playing into headphones, from Plonker itself or from another app.
 *
 * Android lets an app record other apps' sound only through the consent it
 * asks for screen recording, and only while a foreground service of the
 * mediaProjection type is running ([PlaybackCaptureService]). The consent
 * goes to an audio recorder and nothing else: no picture of the screen is
 * ever taken.
 *
 * Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
 */
object PlaybackCapture {

    /**
     * Outputs that keep the sound away from the phone's own microphone. A
     * Bluetooth speaker can't be told apart from headphones; there, asking
     * where the music is costs one tap, so it counts too.
     *
     * TYPE_BLE_BROADCAST is newer than the oldest Android Plonker runs on. It
     * is a constant, and no older phone reports it.
     */
    @SuppressLint("InlinedApi")
    private val PRIVATE_OUTPUTS = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST,
    )

    /** True when headphones, or anything else the microphone can't hear, are connected. */
    fun headphonesConnected(context: Context): Boolean {
        val manager = context.getSystemService(AudioManager::class.java) ?: return false
        return headphonesConnected(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type })
    }

    internal fun headphonesConnected(outputTypes: Iterable<Int>): Boolean =
        outputTypes.any { it in PRIVATE_OUTPUTS }

    /**
     * Android's consent screen, or null where the phone has none. From
     * Android 14 that screen can offer a single app instead of the whole
     * screen, which would send the listener off to pick one; only the whole
     * screen is offered here, since nothing of it is recorded anyway.
     */
    fun consentIntent(context: Context): Intent? {
        val manager = context.getSystemService(MediaProjectionManager::class.java) ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
    }

    /**
     * The level no sample of an empty recording reaches. Nothing playing, and
     * an app that doesn't allow its sound to be recorded, both come through as
     * digital silence: zeros, where a microphone would always pick up a little
     * noise. Music, even at its quietest, goes well past this.
     */
    internal const val SILENCE_LEVEL = 16

    /** True when [pcm], 16-bit little-endian as the recorder gives it, holds nothing to hear. */
    internal fun isSilent(pcm: ByteArray, level: Int = SILENCE_LEVEL): Boolean {
        var i = 0
        while (i + 1 < pcm.size) {
            // The high byte carries the sign: as a signed Byte widened to Int.
            val sample = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
            if (abs(sample) >= level) return false
            i += 2
        }
        return true
    }
}
