package com.music.bitchord.recognition

import android.media.AudioDeviceInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the sheet asks where the music is, and when a recording of the phone holds nothing. */
class PlaybackCaptureTest {

    @Test
    fun `headphones of every kind keep the music from the microphone`() {
        val headphones = listOf(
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
        for (type in headphones) {
            // Listed beside the phone's own speaker, which is always there.
            assertTrue(
                "output type $type",
                PlaybackCapture.headphonesConnected(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, type)),
            )
        }
    }

    @Test
    fun `the phone on its own listens through the microphone without asking`() {
        assertFalse(
            PlaybackCapture.headphonesConnected(
                listOf(
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
                    AudioDeviceInfo.TYPE_TELEPHONY,
                ),
            ),
        )
        assertFalse(PlaybackCapture.headphonesConnected(emptyList()))
    }

    @Test
    fun `outputs the room can hear don't ask either`() {
        assertFalse(
            PlaybackCapture.headphonesConnected(
                listOf(
                    AudioDeviceInfo.TYPE_HDMI,
                    AudioDeviceInfo.TYPE_LINE_ANALOG,
                    AudioDeviceInfo.TYPE_LINE_DIGITAL,
                    AudioDeviceInfo.TYPE_DOCK,
                ),
            ),
        )
    }

    /** 16-bit little-endian, as the recorder hands it over. */
    private fun pcm(vararg samples: Int): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, sample ->
            bytes[2 * i] = sample.toByte()
            bytes[2 * i + 1] = (sample shr 8).toByte()
        }
        return bytes
    }

    @Test
    fun `digital silence, and no recording at all, hold nothing`() {
        assertTrue(PlaybackCapture.isSilent(pcm(0, 0, 0, 0)))
        assertTrue(PlaybackCapture.isSilent(ByteArray(0)))
        // A mixer's rounding, far below anything that can be heard.
        assertTrue(PlaybackCapture.isSilent(pcm(1, -1, 3, -2, 0, 15, -15)))
    }

    @Test
    fun `one quiet moment of music is enough to send`() {
        val second = IntArray(44_100)
        second[30_000] = 200
        assertFalse(PlaybackCapture.isSilent(pcm(*second)))
        assertFalse(PlaybackCapture.isSilent(pcm(0, PlaybackCapture.SILENCE_LEVEL, 0)))
        assertFalse(PlaybackCapture.isSilent(pcm(Short.MAX_VALUE.toInt())))
    }

    @Test
    fun `samples below zero are read with their sign`() {
        // Read unsigned, -1 would come out as 65535: a mixer's rounding would
        // pass for music, and an empty recording would go off to Shazam.
        assertTrue(PlaybackCapture.isSilent(pcm(-1, -(PlaybackCapture.SILENCE_LEVEL - 1))))
        assertFalse(PlaybackCapture.isSilent(pcm(0, -PlaybackCapture.SILENCE_LEVEL, 0)))
        assertFalse(PlaybackCapture.isSilent(pcm(Short.MIN_VALUE.toInt())))
    }

    @Test
    fun `a byte left over at the end is not read as a sample`() {
        assertTrue(PlaybackCapture.isSilent(pcm(0, 0) + byteArrayOf(0x7F)))
    }
}
