package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 8D Audio Processor: pans the stereo audio dynamically around the listener's head
 * in a circular trajectory using an equal-power trigonometric pan law.
 *
 * Implements both [BaseAudioProcessor] for standard Media3 PCM pipelines and
 * [FloatAudioProcessor] for BitChord's precision Float32 audio engine.
 *
 * Linear smoothing is applied across sample frames so enabling, disabling, or
 * sliding parameters mid-stream creates zero audio artifacts, clicks, or pops.
 */
@UnstableApi
class EightDAudioProcessor : BaseAudioProcessor(), FloatAudioProcessor {

    @Volatile
    var enabled: Boolean = false

    @Volatile
    var rotationSpeedHz: Float = 0.15f

    @Volatile
    var depth: Float = 0.85f

    private var sampleRate: Int = 0
    private var channelCount: Int = 0
    private var phase: Double = 0.0
    private var smoothedEnabled: Float = 0f
    private var smoothedDepth: Float = 0.85f

    /**
     * Configures the Float32 DSP engine for [sampleRate] and [channelCount].
     */
    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        if (sampleRate <= 0) {
            phase = 0.0
            smoothedEnabled = 0f
            smoothedDepth = 0f
        }
    }

    /**
     * Processes interleaved Float32 audio samples in [block] in-place.
     * Preserves full floating-point dynamic range.
     */
    override fun process(block: AudioBlock) {
        val targetEnabled = if (enabled) 1f else 0f
        if (targetEnabled == 0f && smoothedEnabled == 0f) return
        if (block.frameCount == 0 || block.channelCount < 2 || sampleRate <= 0) return

        val channels = block.channelCount
        val targetDepth = depth.coerceIn(0f, 1f)
        val speed = rotationSpeedHz.coerceIn(0.05f, 0.50f).toDouble()
        val smoothingStep = 1f / (sampleRate * SmoothingSeconds).coerceAtLeast(1f)
        val phaseStep = TwoPi * speed / sampleRate

        var currentPhase = phase
        var currentSmoothedEnabled = smoothedEnabled
        var currentSmoothedDepth = smoothedDepth

        for (frame in 0 until block.frameCount) {
            val base = frame * channels
            val left = block.samples[base]
            val right = block.samples[base + 1]

            currentSmoothedEnabled = approach(currentSmoothedEnabled, targetEnabled, smoothingStep)
            currentSmoothedDepth = approach(currentSmoothedDepth, targetDepth, smoothingStep)

            val pan = sin(currentPhase) * currentSmoothedDepth
            val theta = (pan + 1.0) * PI / 4.0
            val gainLeft = cos(theta).toFloat()
            val gainRight = sin(theta).toFloat()

            val processedLeft = left + (left * gainLeft - left) * currentSmoothedEnabled
            val processedRight = right + (right * gainRight - right) * currentSmoothedEnabled

            block.samples[base] = processedLeft
            block.samples[base + 1] = processedRight

            currentPhase = (currentPhase + phaseStep) % TwoPi
        }

        phase = currentPhase
        smoothedEnabled = currentSmoothedEnabled
        smoothedDepth = currentSmoothedDepth
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount != 2) {
            sampleRate = 0
            channelCount = 0
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val byteCount = input.remaining()
        if (byteCount == 0) return
        if (sampleRate <= 0) {
            val output = replaceOutputBuffer(byteCount)
            output.put(input)
            output.flip()
            return
        }

        val targetEnabled = if (enabled) 1f else 0f
        if (targetEnabled == 0f && smoothedEnabled == 0f) {
            val output = replaceOutputBuffer(byteCount)
            output.put(input)
            output.flip()
            return
        }

        val targetDepth = depth.coerceIn(0f, 1f)
        val speed = rotationSpeedHz.coerceIn(0.05f, 0.50f).toDouble()
        val smoothingStep = 1f / (sampleRate * SmoothingSeconds).coerceAtLeast(1f)
        val output = replaceOutputBuffer(byteCount).order(ByteOrder.nativeOrder())
        val frameCount = byteCount / StereoFrameBytes
        val phaseStep = TwoPi * speed / sampleRate

        var currentPhase = phase
        var currentSmoothedEnabled = smoothedEnabled
        var currentSmoothedDepth = smoothedDepth

        repeat(frameCount) {
            val left = input.short.toInt()
            val right = input.short.toInt()
            currentSmoothedEnabled = approach(currentSmoothedEnabled, targetEnabled, smoothingStep)
            currentSmoothedDepth = approach(currentSmoothedDepth, targetDepth, smoothingStep)

            val pan = sin(currentPhase) * currentSmoothedDepth
            val theta = (pan + 1.0) * PI / 4.0
            val gainLeft = cos(theta)
            val gainRight = sin(theta)

            val processedLeft = left + (left * gainLeft - left) * currentSmoothedEnabled
            val processedRight = right + (right * gainRight - right) * currentSmoothedEnabled

            output.putShort(
                processedLeft.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort(),
            )
            output.putShort(
                processedRight.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort(),
            )
            currentPhase = (currentPhase + phaseStep) % TwoPi
        }

        phase = currentPhase
        smoothedEnabled = currentSmoothedEnabled
        smoothedDepth = currentSmoothedDepth

        output.put(input)
        output.flip()
    }

    override fun onFlush() {
        phase = 0.0
        smoothedEnabled = 0f
        smoothedDepth = depth.coerceIn(0f, 1f)
    }

    override fun onReset() {
        sampleRate = 0
        channelCount = 0
        phase = 0.0
        smoothedEnabled = 0f
        smoothedDepth = 0f
    }

    private fun approach(current: Float, target: Float, step: Float): Float = when {
        current < target -> min(target, current + step)
        current > target -> max(target, current - step)
        else -> current
    }

    private companion object {
        const val StereoFrameBytes = 4
        const val SmoothingSeconds = 0.01f
        const val TwoPi = 2.0 * PI
    }
}
