package com.music.bitchord.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/** The waveform seek bar's crests: where they stand, how high, and how they move. */
class SeekWaveTest {
    private val width = 1000f
    private val startX = 40f
    private val endX = 700f
    private val amplitude = 30f
    private val leftTaper = 160f
    private val rightTaper = 180f

    private fun height(x: Float, phase: Float = 1f, layer: WaveLayer = WaveLayers[1]) =
        waveHeightAt(x, width, startX, endX, amplitude, leftTaper, rightTaper, phase, layer)

    @Test
    fun `nothing stands outside the played stretch`() {
        assertEquals(0f, height(startX), 0f)
        assertEquals(0f, height(endX), 0f)
        assertEquals(0f, height(0f), 0f)
        assertEquals(0f, height(900f), 0f)
    }

    @Test
    fun `crests stay between the bar and the full height`() {
        WaveLayers.forEach { layer ->
            var x = startX
            while (x <= endX) {
                val h = height(x, phase = 2.3f, layer = layer)
                assertTrue(h >= 0f)
                assertTrue(h <= amplitude)
                x += 3f
            }
        }
    }

    @Test
    fun `the middle never pinches down to the bar`() {
        WaveLayers.forEach { layer ->
            var phase = 0f
            while (phase < 6.28f) {
                assertTrue(height(370f, phase, layer) > 0f)
                phase += 0.1f
            }
        }
    }

    @Test
    fun `the clock wraps without a jump`() {
        val twoPi = (2 * PI).toFloat()
        WaveLayers.forEach { layer ->
            listOf(100f, 250f, 370f, 520f, 660f).forEach { x ->
                assertEquals(height(x, 0f, layer), height(x, twoPi, layer), 0.05f)
            }
        }
    }

    @Test
    fun `crests travel to the right`() {
        // A moment later the same shape stands further right, by the layer's
        // speed over its wave number. Compared as a ratio of two heights, so
        // the layer's breathing, which only scales it, drops out.
        WaveLayers.forEach { layer ->
            val waveNumber = 2 * PI.toFloat() / (width * layer.wavelength)
            val delta = 0.01f
            val shift = layer.speed * delta / waveNumber
            val a = 260f
            val b = 330f
            val before = height(a, 1f, layer) / height(b, 1f, layer)
            val after = height(a + shift, 1f + delta, layer) / height(b + shift, 1f + delta, layer)
            assertEquals(before, after, 1e-3f)
        }
    }

    @Test
    fun `the waves grow in over the start of the song`() {
        // Nothing until half a bar's thickness has played, all of it a little
        // over a quarter of the way along.
        assertEquals(0f, waveProgressGain(span = 4f, width = 1000f, thickness = 22f), 0f)
        assertEquals(1f, waveProgressGain(span = 11f + 280f, width = 1000f, thickness = 22f), 1e-6f)
        val early = waveProgressGain(60f, 1000f, 22f)
        val later = waveProgressGain(120f, 1000f, 22f)
        assertTrue(early > 0f && later > early && later < 1f)
    }

    @Test
    fun `the edges ease in and out flat`() {
        assertEquals(0f, smoothWaveEdge(-1f), 0f)
        assertEquals(0f, smoothWaveEdge(0f), 0f)
        assertEquals(0.5f, smoothWaveEdge(0.5f), 1e-6f)
        assertEquals(1f, smoothWaveEdge(1f), 0f)
        assertEquals(1f, smoothWaveEdge(3f), 0f)
    }
}
