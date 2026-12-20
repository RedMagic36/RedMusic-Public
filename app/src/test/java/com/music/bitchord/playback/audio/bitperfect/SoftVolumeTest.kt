package com.music.bitchord.playback.audio.bitperfect

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.random.Random

class SoftVolumeTest {

    private val halfDb = 20 * log10(0.5)

    private fun ints(vararg samples: Int): ByteBuffer {
        val buffer = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach(buffer::putInt)
        buffer.flip()
        return buffer
    }

    private fun shorts(vararg samples: Int): ByteBuffer {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putShort(it.toShort()) }
        buffer.flip()
        return buffer
    }

    private fun bytes(buffer: ByteBuffer): ByteArray = ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) }

    @Test
    fun fullVolumeIsExactlyUnityAndTheBottomIsSilence() {
        assertEquals(1f, SoftVolume.gainOf(0.0), 0f)
        assertEquals(0f, SoftVolume.gainOf(SoftVolume.MIN_DB), 0f)
        assertEquals(0.5f, SoftVolume.gainOf(halfDb), 1e-6f)
        assertEquals(0.0, SoftVolume(6.0).db, 0.0)
        assertEquals(SoftVolume.MIN_DB, SoftVolume(-200.0).db, 0.0)
        val volume = SoftVolume(-10.0)
        volume.set(3.0)
        assertEquals(1f, volume.gain, 0f)
    }

    @Test
    fun startsWhereThePhonesVolumeIsOnTheSameTravel() {
        assertEquals(0.0, SoftVolume.phoneDb(15, 15), 1e-9)
        assertEquals(SoftVolume.MIN_DB, SoftVolume.phoneDb(0, 15), 0.0)
        assertEquals(-40.0, SoftVolume.phoneDb(5, 10), 1e-6)
        // The volume bar and keys then show the same place the phone's was.
        assertEquals(0.5f, DacVolume.fractionOf(SoftVolume(SoftVolume.phoneDb(5, 10)).snapshot), 1e-6f)
    }

    @Test
    fun leavesEverySampleUntouchedAtFullVolume() {
        val random = Random(3)
        val buffer = ByteBuffer.allocate(4 * 6 * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(ByteArray(buffer.capacity()).also(random::nextBytes))
        buffer.flip()
        val before = bytes(buffer)
        SoftGain(48000, 2, 24, 24, gain = 1f).apply(buffer, 1f)
        assertArrayEquals(before, bytes(buffer))
        assertEquals(0, buffer.position())
        assertEquals(before.size, buffer.limit())
    }

    @Test
    fun scalesAtTheDacsDepthAndKeepsSilenceSilent() {
        val buffer = shorts(0, 16384, -16384, 32767)
        SoftGain(48000, 2, 16, 16, gain = 0.5f).apply(buffer, 0.5f)
        assertEquals(0, buffer.getShort(0).toInt())
        assertTrue(abs(buffer.getShort(2) - 8192) <= 1)
        assertTrue(abs(buffer.getShort(4) + 8192) <= 1)
        assertTrue(abs(buffer.getShort(6) - 16384) <= 1)
    }

    @Test
    fun ditherAveragesOutToTheExactLevel() {
        val frames = 20_000
        val buffer = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { buffer.putShort(1001) }
        buffer.flip()
        SoftGain(48000, 1, 16, 16, gain = 0.5f).apply(buffer, 0.5f)
        var sum = 0L
        repeat(frames) { sum += buffer.getShort(it * 2) }
        // 500.5 has no 16-bit value of its own; dither puts it between the two.
        assertEquals(500.5, sum.toDouble() / frames, 0.05)
    }

    @Test
    fun aThirtyTwoBitSlotIsScaledAtTwentyFourBits() {
        val buffer = ints(0x7fffff00, 0x12345678)
        SoftGain(48000, 2, 32, 32, gain = 0.25f).apply(buffer, 0.25f)
        val first = buffer.getInt(0)
        val second = buffer.getInt(4)
        assertEquals("the low byte stays clear", 0, first and 0xff)
        assertEquals(0x7fffff / 4.0, (first shr 8).toDouble(), 1.5)
        assertEquals(0x123456 / 4.0, (second shr 8).toDouble(), 1.5)
    }

    @Test
    fun aNewLevelIsReachedOverARampInsteadOfAJump() {
        // 1 kHz makes the 20 ms ramp exactly 20 frames.
        val gain = SoftGain(1000, 1, 32, 24, gain = 1f)
        val level = 1_000_000 shl 8
        val buffer = ints(*IntArray(40) { level })
        gain.apply(buffer, 0.5f)
        val out = IntArray(40) { buffer.getInt(it * 4) shr 8 }
        assertTrue(abs(out[0] - 975_000) <= 2)
        for (i in 1 until 20) assertTrue("frame $i keeps falling", out[i] < out[i - 1])
        for (i in 19 until 40) assertTrue(abs(out[i] - 500_000) <= 2)
    }

    @Test
    fun turnedBackUpItLeavesTheMusicUntouchedAgain() {
        val gain = SoftGain(1000, 1, 16, 16, gain = 0.5f)
        gain.apply(shorts(*IntArray(40) { 1000 }), 1f)
        val after = shorts(*IntArray(40) { 1000 + it })
        val before = bytes(after)
        gain.apply(after, 1f)
        assertArrayEquals(before, bytes(after))
    }

    @Test
    fun theBottomIsDigitalSilence() {
        val buffer = shorts(32767, -32768, 1, -1)
        SoftGain(48000, 2, 16, 16, gain = 0f).apply(buffer, 0f)
        repeat(4) { assertEquals(0, buffer.getShort(it * 2).toInt()) }
    }

    @Test
    fun packedTwentyFourBitAndOnlyWholeFrames() {
        val buffer = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        // Two 24-bit stereo samples, 0x400000 and -0x400000, then a stray byte.
        buffer.put(byteArrayOf(0, 0, 0x40, 0, 0, -0x40, 0x55, 0x66, 0x77))
        buffer.flip()
        buffer.limit(8)
        SoftGain(48000, 2, 24, 24, gain = 0.5f).apply(buffer, 0.5f)
        fun read24(at: Int) = ((buffer.get(at).toInt() and 255) or
            ((buffer.get(at + 1).toInt() and 255) shl 8) or (buffer.get(at + 2).toInt() shl 16))
        assertTrue(abs(read24(0) - 0x200000) <= 1)
        assertTrue(abs(read24(3) + 0x200000) <= 1)
        assertEquals("a partial frame is not touched", 0x66.toByte(), buffer.get(7))
        assertEquals(0, buffer.position())
        assertEquals(8, buffer.limit())
    }
}
