package com.music.bitchord

import android.media.AudioDeviceInfo
import com.music.bitchord.playback.audio.LosslessOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The note in the audio pipeline for headphones that offer LDAC, or another
 * codec in its class, but connected on AAC or SBC. It is advice only: the
 * lossless gate stays open whatever the codec.
 */
class BluetoothCodecSuggestionTest {

    private val a2dp = setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)

    @Test
    fun `buds that chose aac while offering ldac get ldac suggested`() {
        val state = LosslessOutput.decide(a2dp, "AAC", 44_100, listOf("SBC", "AAC", "LDAC"))
        assertEquals("LDAC", state.betterBluetoothCodec)
        assertTrue(state.capable)
        assertEquals(LosslessOutput.Kind.BLUETOOTH, state.via)
    }

    @Test
    fun `nothing is suggested when the codec in use is already in ldac's class`() {
        val offered = listOf("SBC", "AAC", "LDAC", "LHDC V5", "aptX Lossless")
        for (codec in listOf("LDAC", "LHDC V5", "LHDC V3", "aptX Lossless", "SSC UHQ")) {
            assertNull(codec, LosslessOutput.betterBluetoothCodec(codec, 96_000, offered))
        }
    }

    @Test
    fun `nothing is suggested when the headphones offer nothing better`() {
        assertNull(LosslessOutput.betterBluetoothCodec("AAC", 44_100, listOf("SBC", "AAC", "aptX", "aptX HD", "aptX Adaptive")))
        assertNull(LosslessOutput.betterBluetoothCodec("AAC", 44_100, emptyList()))
        assertNull(LosslessOutput.betterBluetoothCodec("SBC", null, listOf("", "  ", "Unknown")))
    }

    @Test
    fun `aptx lossless comes first, then ldac, then lhdc`() {
        assertEquals("aptX Lossless", LosslessOutput.betterBluetoothCodec("SBC", null, listOf("LHDC V5", "LDAC", "aptX Lossless")))
        assertEquals("LDAC", LosslessOutput.betterBluetoothCodec("SBC", null, listOf("LHDC V5", "SBC", "LDAC")))
        assertEquals("LHDC V3", LosslessOutput.betterBluetoothCodec("AAC", null, listOf("aptX Adaptive", "LHDC V3")))
    }

    @Test
    fun `the name is matched without regard to case and kept as the phone gave it`() {
        assertEquals("ldac", LosslessOutput.betterBluetoothCodec("aac", 48_000, listOf("aac", "ldac")))
    }

    @Test
    fun `samsung's codec counts at a hi-res rate and not below it`() {
        assertNull(LosslessOutput.betterBluetoothCodec("SSC", 96_000, listOf("SSC", "LDAC")))
        assertEquals("LDAC", LosslessOutput.betterBluetoothCodec("SSC", 48_000, listOf("SSC", "LDAC")))
    }

    @Test
    fun `no suggestion on a cable, on the speaker or when the codec is unknown`() {
        val cabled = LosslessOutput.decide(
            setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            "AAC",
            44_100,
            listOf("LDAC"),
        )
        assertNull(cabled.betterBluetoothCodec)

        val unknown = LosslessOutput.decide(a2dp, null, null, listOf("LDAC"))
        assertNull(unknown.betterBluetoothCodec)
        assertTrue(unknown.bluetoothCodecUnknown)

        val speaker = LosslessOutput.decide(setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), null, null, listOf("LDAC"))
        assertNull(speaker.betterBluetoothCodec)
    }
}
