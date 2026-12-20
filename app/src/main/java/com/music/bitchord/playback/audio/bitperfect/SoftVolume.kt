package com.music.bitchord.playback.audio.bitperfect

import com.music.bitchord.playback.audio.bitperfect.usb.UsbVolume
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.pow
import kotlin.random.Random

/**
 * Plonker's own volume for a bit-perfect output that has none.
 *
 * Android 14's bit-perfect mixer leaves volume to the DAC's hardware, and on
 * many phones the USB driver has no way to set it: the music played at full
 * scale and the volume keys did nothing. This is the way down. It runs from
 * [MIN_DB], which is silence, to 0 dB, where not one sample changes, so full
 * volume is still bit-perfect.
 *
 * [BitPerfectOutput] keeps one from the first track on, because each new
 * format opens a new output and the level must not jump between tracks.
 *
 * Adapted from Mochy (https://github.com/realidkroo/Mochy-Music, GNU GPL v3).
 */
internal class SoftVolume(startDb: Double) {

    /** Where the volume is, in dB below full. */
    @Volatile
    var db: Double = startDb.coerceIn(MIN_DB, MAX_DB)
        private set

    /** What each sample is multiplied by: exactly 1 at full volume, 0 at the bottom. */
    val gain: Float get() = gainOf(db)

    /** The volume as [DacVolume] sees a DAC's own. */
    val snapshot: UsbVolume.Snapshot get() = snapshotAt(db)

    fun set(db: Double) {
        this.db = db.coerceIn(MIN_DB, MAX_DB)
    }

    companion object {
        /** The bottom of the travel, and silence. The same floor as [DacVolume]'s. */
        const val MIN_DB = -80.0
        const val MAX_DB = 0.0

        fun gainOf(db: Double): Float = if (db <= MIN_DB) 0f else 10.0.pow(minOf(db, MAX_DB) / 20).toFloat()

        fun snapshotAt(db: Double) = UsbVolume.Snapshot(
            available = true,
            minDb = MIN_DB,
            maxDb = MAX_DB,
            currentDb = db,
            restoreLimitDb = db,
        )

        /**
         * Where the phone's music volume, [index] of [max], falls on this
         * travel. The first track starts there: all the way up only if the
         * phone is, and silent if the phone is.
         */
        fun phoneDb(index: Int, max: Int): Double =
            DacVolume.dbOf(snapshotAt(MAX_DB), index.coerceAtLeast(0).toFloat() / max.coerceAtLeast(1))
    }
}

/**
 * Brings what is about to go to the DAC to a [SoftVolume]: whole frames of
 * little-endian integer PCM in a [containerBits] container, scaled in place.
 *
 * At full volume nothing is touched. Below it, each sample is scaled at the
 * DAC's own depth, never finer than 24 bits, with TPDF dither, so a quiet
 * passage gains a hair of hiss instead of stepping. Digital silence stays
 * digital silence, as in [DacFormatConverter], so a DAC that mutes on it
 * still does. A new level is reached over [RAMP_MS] rather than at once,
 * since a jump in gain mid-waveform clicks.
 */
internal class SoftGain(
    sampleRate: Int,
    private val channels: Int,
    private val containerBits: Int,
    validBits: Int,
    /** The level the stream starts at, with no ramp to it. */
    gain: Float,
) {
    private val depth = minOf(validBits, containerBits, 24)
    private val shift = 32 - depth
    private val low = -(1L shl (depth - 1)).toDouble()
    private val high = ((1L shl (depth - 1)) - 1).toDouble()
    private val sampleBytes = containerBits / 8
    private val rampFrames = (sampleRate.toLong() * RAMP_MS / 1000).toInt().coerceAtLeast(1)

    /** A fixed seed, as in [DacFormatConverter]: a repeated track then renders identically. */
    private val random = Random(0)

    private var current = gain
    private var target = gain
    private var rampLeft = 0

    /**
     * Scales the whole frames between [buffer]'s position and limit towards
     * [gain]. Neither moves.
     */
    fun apply(buffer: ByteBuffer, gain: Float) {
        if (gain != target) {
            target = gain
            rampLeft = rampFrames
        }
        if (current == 1f && rampLeft == 0) return
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = sampleBytes * channels
        var at = buffer.position()
        val last = buffer.limit() - frameBytes
        while (at <= last) {
            if (rampLeft > 0) {
                current = if (rampLeft == 1) target else current + (target - current) / rampLeft
                rampLeft--
            }
            repeat(channels) {
                write(buffer, at, scale(read(buffer, at)))
                at += sampleBytes
            }
        }
    }

    /** One sample, left-aligned in 32 bits, at the current level. */
    private fun scale(sample: Int): Int {
        if (sample == 0 || current == 1f) return sample
        if (current <= 0f) return 0
        val scaled = (sample shr shift) * current.toDouble() + random.nextDouble() - random.nextDouble()
        return floor(scaled + 0.5).coerceIn(low, high).toInt() shl shift
    }

    private fun read(buffer: ByteBuffer, at: Int): Int = when (containerBits) {
        16 -> buffer.getShort(at).toInt() shl 16
        24 -> ((buffer.get(at).toInt() and 255) shl 8) or
            ((buffer.get(at + 1).toInt() and 255) shl 16) or
            (buffer.get(at + 2).toInt() shl 24)
        else -> buffer.getInt(at)
    }

    private fun write(buffer: ByteBuffer, at: Int, sample: Int) {
        when (containerBits) {
            16 -> buffer.putShort(at, (sample shr 16).toShort())
            24 -> {
                buffer.put(at, (sample shr 8).toByte())
                buffer.put(at + 1, (sample shr 16).toByte())
                buffer.put(at + 2, (sample shr 24).toByte())
            }
            else -> buffer.putInt(at, sample)
        }
    }

    companion object {
        /** How long a change of level takes: long enough not to click, short enough to feel instant. */
        const val RAMP_MS = 20
    }
}
