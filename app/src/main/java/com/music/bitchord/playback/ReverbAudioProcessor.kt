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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Pure software Freeverb acoustic reverb processor:
 * 8 damped comb filters + 4 allpass filters per stereo channel with stereo detuning,
 * adjustable pre-delay, and low-cut filtering so bass remains tight.
 *
 * Implements both [BaseAudioProcessor] and [FloatAudioProcessor].
 */
@UnstableApi
class ReverbAudioProcessor : BaseAudioProcessor(), FloatAudioProcessor {

    @Volatile
    var enabled: Boolean = false

    @Volatile
    var mix: Float = 0.5f

    @Volatile
    var roomSize: Float = 0.55f

    @Volatile
    var damping: Float = 0.45f

    @Volatile
    var wet: Float = 0.6f

    @Volatile
    var dry: Float = 1.0f

    @Volatile
    var width: Float = 1.0f

    @Volatile
    var preDelayMs: Float = 12f

    @Volatile
    var lowCutHz: Float = 180f

    private var sampleRate: Int = 0
    private var channelCount: Int = 0

    private var combsL: Array<Comb> = emptyArray()
    private var combsR: Array<Comb> = emptyArray()
    private var allpassL: Array<Allpass> = emptyArray()
    private var allpassR: Array<Allpass> = emptyArray()
    private var preDelay = FloatArray(1)
    private var preDelayIndex = 0
    private var lowCutState = 0f
    private var lowCutInput = 0f

    // Smoothed parameters
    private var amount = 0f
    private var wet1 = 0f
    private var wet2 = 0f
    private var dryGain = 1f
    private var smoothedMix = 0f
    private var roomEmpty = true

    override fun configure(sampleRate: Int, channelCount: Int) {
        if (sampleRate <= 0 || channelCount !in 1..2) {
            this.sampleRate = 0
            this.channelCount = 0
            return
        }
        if (this.sampleRate != sampleRate || this.channelCount != channelCount) {
            this.sampleRate = sampleRate
            this.channelCount = channelCount
            build(sampleRate)
        }
    }

    override fun process(block: AudioBlock) {
        val target = if (enabled) 1f else 0f
        if (target == 0f && amount == 0f) {
            if (!roomEmpty) clearRoom()
            return
        }
        if (block.frameCount == 0 || channelCount == 0 || sampleRate <= 0) return

        roomEmpty = false
        val frames = block.frameCount
        val channels = block.channelCount

        val feedback = roomSize.coerceIn(0f, 1f) * ScaleRoom + OffsetRoom
        val damp = damping.coerceIn(0f, 1f) * ScaleDamp
        for (c in combsL) c.set(feedback, damp)
        for (c in combsR) c.set(feedback, damp)

        val delayFrames = (preDelayMs.coerceIn(0f, MaxPreDelayMs) / 1000f * sampleRate)
            .roundToInt().coerceIn(0, preDelay.size - 1)
        val lowCut = exp(-2.0 * PI * lowCutHz.coerceIn(10f, 2000f) / sampleRate).toFloat()

        val w = width.coerceIn(0f, 1f)
        val wetLevel = wet.coerceIn(0f, 1f) * ScaleWet
        val targetWet1 = wetLevel * (w / 2f + 0.5f)
        val targetWet2 = wetLevel * ((1f - w) / 2f)
        val targetDry = dry.coerceIn(0f, 1f)
        val targetMix = mix.coerceIn(0f, 1f)

        val step = 1f / frames
        val toggleStep = 1f / (sampleRate * ToggleSeconds)
        val dWet1 = (targetWet1 - wet1) * step
        val dWet2 = (targetWet2 - wet2) * step
        val dDry = (targetDry - dryGain) * step
        val dMix = (targetMix - smoothedMix) * step

        var curAmount = amount
        var curWet1 = wet1
        var curWet2 = wet2
        var curDry = dryGain
        var curMix = smoothedMix

        for (f in 0 until frames) {
            val base = f * channels
            val inL = block.samples[base]
            val inR = if (channels >= 2) block.samples[base + 1] else inL

            curAmount = if (target > curAmount) minOf(target, curAmount + toggleStep) else maxOf(target, curAmount - toggleStep)
            curWet1 += dWet1
            curWet2 += dWet2
            curDry += dDry
            curMix += dMix

            // Mono pre-delayed low-cut feed
            val send = (inL + inR) * FixedGain
            preDelay[preDelayIndex] = send
            val readIdx = preDelayIndex - delayFrames
            val delayed = preDelay[if (readIdx < 0) readIdx + preDelay.size else readIdx]
            preDelayIndex = if (preDelayIndex + 1 == preDelay.size) 0 else preDelayIndex + 1

            lowCutState = delayed - lowCutInput + lowCut * lowCutState
            lowCutInput = delayed
            val monoIn = lowCutState

            var outL = 0f
            var outR = 0f
            for (c in combsL) outL += c.process(monoIn)
            for (c in combsR) outR += c.process(monoIn)
            for (a in allpassL) outL = a.process(outL)
            for (a in allpassR) outR = a.process(outR)

            val wetL = outL * curWet1 + outR * curWet2
            val wetR = outR * curWet1 + outL * curWet2
            val wetFactor = curAmount * curMix
            val dryFactor = 1f - (1f - curDry) * curAmount

            block.samples[base] = inL * dryFactor + wetL * wetFactor
            if (channels >= 2) {
                block.samples[base + 1] = inR * dryFactor + wetR * wetFactor
            }
        }

        amount = curAmount
        wet1 = curWet1
        wet2 = curWet2
        dryGain = curDry
        smoothedMix = curMix
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..2) {
            sampleRate = 0
            channelCount = 0
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        if (channelCount == 0 || sampleRate <= 0) {
            val output = replaceOutputBuffer(bytes)
            output.put(inputBuffer)
            output.flip()
            return
        }

        val target = if (enabled) 1f else 0f
        val out = replaceOutputBuffer(bytes)
        if (target == 0f && amount == 0f) {
            if (!roomEmpty) clearRoom()
            out.put(inputBuffer)
            out.flip()
            return
        }
        roomEmpty = false
        val frames = bytes / (2 * channelCount)

        val feedback = roomSize.coerceIn(0f, 1f) * ScaleRoom + OffsetRoom
        val damp = damping.coerceIn(0f, 1f) * ScaleDamp
        for (c in combsL) c.set(feedback, damp)
        for (c in combsR) c.set(feedback, damp)
        val delayFrames = (preDelayMs.coerceIn(0f, MaxPreDelayMs) / 1000f * sampleRate).roundToInt()
            .coerceIn(0, preDelay.size - 1)
        val lowCut = exp(-2.0 * PI * lowCutHz.coerceIn(10f, 2000f) / sampleRate).toFloat()

        val w = width.coerceIn(0f, 1f)
        val wetLevel = wet.coerceIn(0f, 1f) * ScaleWet
        val targetWet1 = wetLevel * (w / 2f + 0.5f)
        val targetWet2 = wetLevel * ((1f - w) / 2f)
        val targetDry = dry.coerceIn(0f, 1f)
        val targetMix = mix.coerceIn(0f, 1f)

        val step = 1f / frames
        val toggleStep = 1f / (sampleRate * ToggleSeconds)
        val dWet1 = (targetWet1 - wet1) * step
        val dWet2 = (targetWet2 - wet2) * step
        val dDry = (targetDry - dryGain) * step
        val dMix = (targetMix - smoothedMix) * step

        val scale = 1f / 32768f
        for (f in 0 until frames) {
            val inL = inputBuffer.getShort() * scale
            val inR = if (channelCount == 2) inputBuffer.getShort() * scale else inL

            amount = if (target > amount) minOf(target, amount + toggleStep) else maxOf(target, amount - toggleStep)
            wet1 += dWet1
            wet2 += dWet2
            dryGain += dDry
            smoothedMix += dMix

            val send = (inL + inR) * FixedGain
            preDelay[preDelayIndex] = send
            val readIdx = preDelayIndex - delayFrames
            val delayed = preDelay[if (readIdx < 0) readIdx + preDelay.size else readIdx]
            preDelayIndex = if (preDelayIndex + 1 == preDelay.size) 0 else preDelayIndex + 1

            lowCutState = delayed - lowCutInput + lowCut * lowCutState
            lowCutInput = delayed
            val monoIn = lowCutState

            var outL = 0f
            var outR = 0f
            for (c in combsL) outL += c.process(monoIn)
            for (c in combsR) outR += c.process(monoIn)
            for (a in allpassL) outL = a.process(outL)
            for (a in allpassR) outR = a.process(outR)

            val wetL = outL * wet1 + outR * wet2
            val wetR = outR * wet1 + outL * wet2
            val wetFactor = amount * smoothedMix
            val dryFactor = 1f - (1f - dryGain) * amount

            out.putShort(toPcm(inL * dryFactor + wetL * wetFactor))
            if (channelCount == 2) out.putShort(toPcm(inR * dryFactor + wetR * wetFactor))
        }

        out.flip()
    }

    override fun onFlush() {
        clearRoom()
        val w = width.coerceIn(0f, 1f)
        val wetLevel = wet.coerceIn(0f, 1f) * ScaleWet
        wet1 = wetLevel * (w / 2f + 0.5f)
        wet2 = wetLevel * ((1f - w) / 2f)
        dryGain = dry.coerceIn(0f, 1f)
        smoothedMix = mix.coerceIn(0f, 1f)
        amount = if (enabled) 1f else 0f
    }

    override fun onReset() {
        onFlush()
        sampleRate = 0
        channelCount = 0
    }

    private fun clearRoom() {
        for (c in combsL) c.clear()
        for (c in combsR) c.clear()
        for (a in allpassL) a.clear()
        for (a in allpassR) a.clear()
        preDelay.fill(0f)
        preDelayIndex = 0
        lowCutState = 0f
        lowCutInput = 0f
        roomEmpty = true
    }

    private fun build(rate: Int) {
        val k = rate / 44_100f
        combsL = Array(CombTuning.size) { Comb((CombTuning[it] * k).roundToInt()) }
        combsR = Array(CombTuning.size) { Comb(((CombTuning[it] + StereoSpread) * k).roundToInt()) }
        allpassL = Array(AllpassTuning.size) { Allpass((AllpassTuning[it] * k).roundToInt()) }
        allpassR = Array(AllpassTuning.size) { Allpass(((AllpassTuning[it] + StereoSpread) * k).roundToInt()) }
        preDelay = FloatArray((rate * MaxPreDelayMs / 1000f).roundToInt() + 2)
        preDelayIndex = 0
        roomEmpty = false
        clearRoom()
    }

    private class Comb(size: Int) {
        private val line = FloatArray(size.coerceAtLeast(1))
        private var index = 0
        private var store = 0f
        private var feedback = 0.84f
        private var damp1 = 0.2f
        private var damp2 = 0.8f

        fun set(feedback: Float, damp: Float) {
            this.feedback = feedback
            damp1 = damp
            damp2 = 1f - damp
        }

        fun process(input: Float): Float {
            val output = line[index]
            store = output * damp2 + store * damp1
            line[index] = input + store * feedback
            index = if (index + 1 == line.size) 0 else index + 1
            return output
        }

        fun clear() {
            line.fill(0f)
            store = 0f
        }
    }

    private class Allpass(size: Int) {
        private val line = FloatArray(size.coerceAtLeast(1))
        private var index = 0

        fun process(input: Float): Float {
            val buffered = line[index]
            line[index] = input + buffered * 0.5f
            index = if (index + 1 == line.size) 0 else index + 1
            return buffered - input
        }

        fun clear() = line.fill(0f)
    }

    companion object {
        private val CombTuning = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        private val AllpassTuning = intArrayOf(556, 441, 341, 225)
        private const val StereoSpread = 23
        private const val FixedGain = 0.015f
        private const val ScaleWet = 3f
        private const val ScaleDamp = 0.4f
        private const val ScaleRoom = 0.28f
        private const val OffsetRoom = 0.7f
        private const val MaxPreDelayMs = 150f
        private const val ToggleSeconds = 0.15f
        private const val Knee = 0.89f

        private fun toPcm(sample: Float): Short {
            val a = abs(sample)
            val shaped = if (a <= Knee) sample else {
                val over = (a - Knee) / (1f - Knee)
                (Knee + (1f - Knee) * tanh(over)) * if (sample < 0) -1f else 1f
            }
            val s = (shaped * 32767f).roundToInt()
            return s.coerceIn(-32768, 32767).toShort()
        }
    }
}
