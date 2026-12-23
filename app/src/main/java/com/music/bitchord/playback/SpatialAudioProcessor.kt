package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import com.music.bitchord.playback.audio.PcmBoundary
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Cheap stand-in for "spatial audio": widens the mid/side image and mixes in
 * a short, low-passed cross-feed between channels — the same trick most
 * consumer virtual-surround plugins use. O(1) per sample, no FFT or
 * convolution, so it costs nothing worth measuring on a phone CPU.
 *
 * Exists because the platform [android.media.audiofx.Virtualizer] produced no
 * audible difference on the reference device — likely swallowed by the OEM's
 * own audio effect chain — so this runs inside ExoPlayer's own audio
 * processor pipeline instead, where nothing else can intercept it.
 */
@UnstableApi
class SpatialAudioProcessor : BaseAudioProcessor() {

    @Volatile
    var enabled: Boolean = false

    /**
     * Head yaw in radians from the listener's forward-facing reference.
     * Positive = turned right. Used for head-tracked spatial anchoring.
     */
    @Volatile
    var headYawRadians: Float = 0f

    /** Enables head-tracked soundstage anchoring (requires [enabled]). */
    @Volatile
    var headTrackingEnabled: Boolean = false

    /** How much wider the stereo image gets. 1.0 = untouched. */
    private val widthGain = 2.5f

    /** Makeup attenuation after widening, so the wider side energy doesn't clip. */
    private val outputGain = 0.82f

    /** How much of the delayed, low-passed opposite channel gets mixed back in. */
    private val crossfeedGain = 0.2f

    /** One-pole lowpass factor applied to the cross-fed signal — dulls it, like a far ear would. */
    private val lowpassCoeff = 0.3f

    private var sampleRate: Int = 0
    private var channelCount: Int = 0

    private var delayLeft = FloatArray(0)
    private var delayRight = FloatArray(0)
    private var delayIndex = 0
    private var lowpassLeft = 0f
    private var lowpassRight = 0f
    /** Short fractional-delay line for head-tracking ITD on the full signal. */
    private var headDelayLeft = FloatArray(0)
    private var headDelayRight = FloatArray(0)
    private var headDelayIndex = 0
    private val limiter = PeakLimiter()

    @Volatile
    private var smoothedYaw = 0f

    /**
     * Configures the Float32 DSP engine for [sampleRate] and [channelCount].
     */
    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        limiter.configure(sampleRate)
        if (channelCount != 2 || sampleRate <= 0) {
            delayLeft = FloatArray(0)
            delayRight = FloatArray(0)
            delayIndex = 0
            headDelayLeft = FloatArray(0)
            headDelayRight = FloatArray(0)
            headDelayIndex = 0
            lowpassLeft = 0f
            lowpassRight = 0f
            return
        }
        val delaySamples = (sampleRate * DELAY_MS / 1000f)
            .roundToInt()
            .coerceAtLeast(1)
        if (delayLeft.size != delaySamples) {
            delayLeft = FloatArray(delaySamples)
            delayRight = FloatArray(delaySamples)
        }
        val headDelaySamples = (sampleRate * MAX_ITD_MS / 1000f).roundToInt().coerceAtLeast(1) + 2
        if (headDelayLeft.size != headDelaySamples) {
            headDelayLeft = FloatArray(headDelaySamples)
            headDelayRight = FloatArray(headDelaySamples)
        }
        onFlush()
    }

    /**
     * Processes interleaved Float32 audio samples in [block] in-place.
     * Preserves dynamic headroom without clamping to [-1.0f, +1.0f].
     */
    fun process(block: AudioBlock) {
        if (!enabled || block.frameCount == 0) return
        if (block.channelCount != 2) return // Spatial widening only applies to stereo

        val delaySize = delayLeft.size
        if (delaySize == 0) return

        val totalSamples = block.frameCount * 2
        var idx = 0
        var dIdx = delayIndex
        var lpL = lowpassLeft
        var lpR = lowpassRight

        val headTracking = headTrackingEnabled
        var yaw = smoothedYaw
        // Target yaw from the sensor; saturation is done smoothly with tanh
        // below instead of a hard clamp, so a large turn never snaps.
        val yawTarget = if (headTracking) headYawRadians else 0f
        // Time-based one-pole smoothing: the old per-sample 0.08 coefficient
        // had a ~0.3 ms time constant at 48 kHz, so every sensor update (50 Hz)
        // was effectively a step and made the image jump. A ~90 ms time
        // constant glides between updates like YouTube's head tracking.
        val yawAlpha = if (sampleRate > 0) {
            1f - exp(-1f / (YAW_SMOOTHING_SEC * sampleRate))
        } else {
            0.0002f
        }
        // Keep the acoustic ITD constant in milliseconds across sample rates.
        val maxItdSamples = if (sampleRate > 0) MAX_ITD_MS * sampleRate / 1000f else MAX_ITD_MS * 48f
        val headSize = headDelayLeft.size
        var hIdx = headDelayIndex

        while (idx < totalSamples) {
            val left = block.samples[idx]
            val right = block.samples[idx + 1]

            yaw += (yawTarget - yaw) * yawAlpha
            val norm = tanh(yaw / YAW_SOFT_KNEE)
            // Positive yaw = turned right: keep the stage anchored by moving
            // the image left, so the near (left) ear gets louder and the far
            // (right) ear is both quieter and slightly late.
            // Equal-power gains avoid a loudness dip as the image shifts.
            val pan = norm * PAN_STRENGTH
            val leftGain = sqrt(1f + pan)
            val rightGain = sqrt(1f - pan)
            val itdSamples = norm * maxItdSamples

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f * widthGain
            var widenedLeft = mid + side
            var widenedRight = mid - side

            // Fractional ring-buffer reads: integer steps used to click as the
            // delay crossed whole samples; linear interpolation keeps the
            // move continuous and never jumps outside the 15 ms base.
            val delayedRight = readDelayed(delayRight, dIdx, if (itdSamples < 0f) -itdSamples else 0f)
            val delayedLeft = readDelayed(delayLeft, dIdx, if (itdSamples > 0f) itdSamples else 0f)
            lpL += lowpassCoeff * (delayedRight - lpL)
            lpR += lowpassCoeff * (delayedLeft - lpR)
            widenedLeft += lpL * crossfeedGain
            widenedRight += lpR * crossfeedGain

            // Head-tracking ITD on the whole signal (not just the low-passed
            // cross-feed): delay only the far ear by up to MAX_ITD_MS. The
            // near ear stays untouched, which is what makes the shift read as
            // a real direction change instead of a faint pan.
            var headLeft = widenedLeft
            var headRight = widenedRight
            if (headSize > 0) {
                headDelayLeft[hIdx] = widenedLeft
                headDelayRight[hIdx] = widenedRight
                if (itdSamples > 0f) {
                    headRight = readHeadDelayed(headDelayRight, hIdx, itdSamples)
                } else if (itdSamples < 0f) {
                    headLeft = readHeadDelayed(headDelayLeft, hIdx, -itdSamples)
                }
                hIdx++
                if (hIdx >= headSize) hIdx = 0
            }

            delayLeft[dIdx] = left
            delayRight[dIdx] = right
            dIdx++
            if (dIdx >= delaySize) dIdx = 0

            // Headroom is preserved: no clamping to [-1.0f, +1.0f]
            block.samples[idx] = headLeft * leftGain * outputGain
            block.samples[idx + 1] = headRight * rightGain * outputGain
            idx += 2
        }

        smoothedYaw = yaw
        delayIndex = dIdx
        headDelayIndex = hIdx
        lowpassLeft = lpL
        lowpassRight = lpR
    }

    /**
     * Fractional read from the head-delay ring at [delaySamples] behind the
     * current write slot. Linear interpolation keeps the delay continuous as
     * the yaw glides.
     */
    private fun readHeadDelayed(buffer: FloatArray, writeIndex: Int, delaySamples: Float): Float {
        if (delaySamples <= 0f) return buffer[writeIndex]
        val size = buffer.size
        val pos = writeIndex - delaySamples
        var i0 = floor(pos).toInt()
        val frac = pos - i0
        i0 %= size
        if (i0 < 0) i0 += size
        var i1 = i0 + 1
        if (i1 >= size) i1 -= size
        val a = buffer[i0]
        val b = buffer[i1]
        return a + (b - a) * frac
    }

    /**
     * Reads the ring buffer at the fixed 15 ms base delay advanced by
     * [advanceSamples], interpolating between adjacent samples so fractional
     * interaural delays glide instead of stepping a whole sample at a time.
     * Moving forward in the ring reads newer samples (less delay); at
     * [advanceSamples] = 0 this returns exactly what the old fixed read did.
     */
    private fun readDelayed(buffer: FloatArray, writeIndex: Int, advanceSamples: Float): Float {
        if (advanceSamples <= 0f) return buffer[writeIndex]
        val size = buffer.size
        var i0 = floor(writeIndex + advanceSamples).toInt()
        val frac = writeIndex + advanceSamples - i0
        i0 %= size
        if (i0 < 0) i0 += size
        var i1 = i0 + 1
        if (i1 >= size) i1 -= size
        val a = buffer[i0]
        val b = buffer[i1]
        return a + (b - a) * frac
    }

    /**
     * Stereo 16-bit only: the widening is written in terms of a left and a
     * right sample, and there is no mid/side of a mono voice note or of a 5.1
     * mix to widen.
     *
     * Bowing out with [AudioProcessor.AudioFormat.NOT_SET] rather than an
     * [AudioProcessor.UnhandledAudioFormatException] is what keeps those
     * tracks playable at all.
     * [DefaultAudioSink][androidx.media3.exoplayer.audio.DefaultAudioSink]
     * configures every processor in its chain whether or not the effect is
     * switched on, and a throw from any
     * of them fails the whole sink — the renderer dies with
     * "MediaCodecAudioRenderer error" before a sample is written. NOT_SET
     * means "inactive for this format" and the chain routes around this
     * processor instead.
     *
     * Nothing from YouTube is anything but stereo, so this only ever showed
     * itself on files from the device: every mono or multichannel track in the
     * local library failed to play while downloads were fine.
     */
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount != 2) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        delayLeft.fill(0f)
        delayRight.fill(0f)
        delayIndex = 0
        headDelayLeft.fill(0f)
        headDelayRight.fill(0f)
        headDelayIndex = 0
        lowpassLeft = 0f
        lowpassRight = 0f
        limiter.reset()
    }

    override fun onReset() {
        delayLeft = FloatArray(0)
        delayRight = FloatArray(0)
        delayIndex = 0
        headDelayLeft = FloatArray(0)
        headDelayRight = FloatArray(0)
        headDelayIndex = 0
        lowpassLeft = 0f
        lowpassRight = 0f
        channelCount = 0
        sampleRate = 0
        limiter.reset()
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val frameCount = inputBuffer.remaining() / BYTES_PER_FRAME
        if (frameCount == 0) return
        val outputBuffer = replaceOutputBuffer(frameCount * BYTES_PER_FRAME)

        if (!enabled) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val delaySize = delayLeft.size
        if (delaySize == 0) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        var dIdx = delayIndex
        var lpL = lowpassLeft
        var lpR = lowpassRight
        val invScale = 1.0f / 32768.0f

        repeat(frameCount) {
            val left = inputBuffer.short.toFloat() * invScale
            val right = inputBuffer.short.toFloat() * invScale

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f * widthGain
            var widenedLeft = mid + side
            var widenedRight = mid - side

            val delayedRight = delayRight[dIdx]
            val delayedLeft = delayLeft[dIdx]
            lpL += lowpassCoeff * (delayedRight - lpL)
            lpR += lowpassCoeff * (delayedLeft - lpR)
            widenedLeft += lpL * crossfeedGain
            widenedRight += lpR * crossfeedGain

            delayLeft[dIdx] = left
            delayRight[dIdx] = right
            dIdx = (dIdx + 1) % delaySize

            val scaledLeft = widenedLeft * outputGain
            val scaledRight = widenedRight * outputGain
            val peak = maxOf(abs(scaledLeft), abs(scaledRight))
            val limiterGain = limiter.gainFor(peak)

            outputBuffer.putShort(PcmBoundary.clamp16FromFloat(scaledLeft * limiterGain))
            outputBuffer.putShort(PcmBoundary.clamp16FromFloat(scaledRight * limiterGain))
        }
        delayIndex = dIdx
        lowpassLeft = lpL
        lowpassRight = lpR

        outputBuffer.flip()
    }

    private companion object {
        const val BYTES_PER_FRAME = 4 // stereo, 16-bit
        const val DELAY_MS = 15

        /** Time constant of the yaw glide; responsive but still smooths 50 Hz sensor updates. */
        const val YAW_SMOOTHING_SEC = 0.06f

        /** Yaw where the tanh response reaches ~76% of full deflection (~43 degrees). */
        const val YAW_SOFT_KNEE = 0.75f

        /** Strong head-anchored image shift, on the order of YouTube's head tracking. */
        const val PAN_STRENGTH = 0.80f

        /** Maximum interaural delay on the far ear, in milliseconds (human max is ~0.65 ms). */
        const val MAX_ITD_MS = 0.65f
    }
}
