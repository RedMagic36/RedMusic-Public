package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [fitManualBands] against curves whose answer is known, and against a real
 * AutoEQ correction, judged by the response the bands actually produce.
 */
class EqualizerFitTest {

    /** 127 points from 20 Hz to 20 kHz, log-spaced like AutoEQ's GraphicEQ. */
    private val grid = FloatArray(127) { (20.0 * 1_000.0.pow(it / 126.0)).toFloat() }

    /** What the manual bands sum to at [hz] — the same sections the processor runs. */
    private fun response(bands: List<Float>, hz: Float): Float =
        (0 until EqLayout.MANUAL_COUNT).sumOf { b ->
            sectionGainDb(EqLayout.slots[EqLayout.MANUAL_FIRST + b], bands[b], EqLayout.MANUAL_Q, hz).toDouble()
        }.toFloat()

    /** RMS distance between the bands' response and [target] once levels are matched, over [lowHz]..[highHz]. */
    private fun fitError(bands: List<Float>, hz: FloatArray, target: FloatArray, lowHz: Float = 20f, highHz: Float = 10_000f): Double {
        val idx = hz.indices.filter { hz[it] in lowHz..highHz }
        val diff = idx.map { (target[it] - response(bands, hz[it])).toDouble() }
        val mean = diff.average()
        return sqrt(diff.sumOf { (it - mean) * (it - mean) } / diff.size)
    }

    @Test
    fun `a curve the bands can make is matched in shape`() {
        val truth = listOf(3f, -2f, 1.5f, 0f, -4f, 2f, -1f)
        val target = FloatArray(grid.size) { response(truth, grid[it]) }
        val fitted = fitManualBands(grid, target)
        val error = fitError(fitted, grid, target, highHz = 16_000f)
        assertTrue(error < 0.3, "shape is $error dB RMS off: $fitted")
    }

    @Test
    fun `the curve's own level changes nothing`() {
        val truth = listOf(3f, -2f, 1.5f, 0f, -4f, 2f, -1f)
        val target = FloatArray(grid.size) { response(truth, grid[it]) }
        assertEquals(fitManualBands(grid, target), fitManualBands(grid, FloatArray(grid.size) { target[it] - 6f }))
    }

    @Test
    fun `a bass lift moves the bass, not every other band`() {
        // A lift fitted with the level left free came back as every other band
        // cut 4 to 7 dB: nearly the same shape, and most of the range spent.
        val target = FloatArray(grid.size) { if (grid[it] < 100f) 6f else 0f }
        val fitted = fitManualBands(grid, target)
        assertTrue(fitted[0] > 4f, "$fitted")
        assertTrue(fitted.subList(2, EqLayout.MANUAL_COUNT).all { abs(it) < 1f }, "$fitted")
    }

    @Test
    fun `a level change alone is not a curve`() {
        val fitted = fitManualBands(grid, FloatArray(grid.size) { -3f })
        assertTrue(fitted.all { abs(it) < 0.05f }, "$fitted")
    }

    @Test
    fun `gains stay inside the sliders' range`() {
        // A bass lift no shelf in range can reach.
        val target = FloatArray(grid.size) { if (grid[it] < 80f) 30f else 0f }
        val fitted = fitManualBands(grid, target)
        assertTrue(fitted.all { it in -EqLayout.MANUAL_RANGE_DB..EqLayout.MANUAL_RANGE_DB }, "$fitted")
        assertEquals(EqLayout.MANUAL_RANGE_DB, fitted[0])
    }

    @Test
    fun `too few points is flat`() {
        val fitted = fitManualBands(floatArrayOf(100f, 1_000f), floatArrayOf(3f, -3f))
        assertEquals(List(EqLayout.MANUAL_COUNT) { 0f }, fitted)
    }

    @Test
    fun `a real headphone correction is followed closely, and better than sampling it`() {
        val (hz, db) = parse(HD600)
        val fitted = fitManualBands(hz, db)
        val fittedError = fitError(fitted, hz, db)
        // The naive reading this replaces: each band set to the curve at its centre.
        val sampled = EqLayout.MANUAL_BANDS_HZ.map { centre ->
            db[hz.indices.minBy { abs(hz[it] - centre) }]
        }.let { raw -> raw.map { it - raw.average().toFloat() } }
        val sampledError = fitError(sampled.map { it.coerceIn(-12f, 12f) }, hz, db)
        assertTrue(fittedError < 1.1, "fit is $fittedError dB RMS off: $fitted")
        assertTrue(fittedError < sampledError, "fit $fittedError dB vs sampled $sampledError dB")
        // The HD 600's correction: a bass lift under 100 Hz against the 200 Hz plateau.
        assertTrue(fitted[0] > fitted[1], "$fitted")
    }

    private fun parse(text: String): Pair<FloatArray, FloatArray> {
        val pairs = text.substringAfter(':').split(';').map { token ->
            val (f, g) = token.trim().split(' ')
            f.toFloat() to g.toFloat()
        }
        return FloatArray(pairs.size) { pairs[it].first } to FloatArray(pairs.size) { pairs[it].second }
    }

    private companion object {
        /**
         * Sennheiser HD 600 measured by oratory1990, from AutoEQ
         * (github.com/jaakkopasanen/AutoEq, MIT, © 2018-2022 Jaakko Pasanen).
         */
        const val HD600 = "GraphicEQ: 20 -0.2; 21 -0.2; 22 -0.2; 23 -0.2; 24 -0.2; 26 -0.2; 27 -0.2; 29 -0.2; " +
            "30 -0.2; 32 -0.2; 34 -0.2; 36 -0.2; 38 -0.2; 40 -0.2; 43 -0.2; 45 -0.5; 48 -0.9; 50 -1.2; 53 -1.5; " +
            "56 -1.8; 59 -2.0; 63 -2.3; 66 -2.6; 70 -2.9; 74 -3.2; 78 -3.5; 83 -3.9; 87 -4.2; 92 -4.6; 97 -5.0; " +
            "103 -5.4; 109 -5.7; 115 -6.0; 121 -6.3; 128 -6.6; 136 -6.8; 143 -7.0; 151 -7.2; 160 -7.3; 169 -7.5; " +
            "178 -7.6; 188 -7.7; 199 -7.8; 210 -7.8; 222 -7.8; 235 -7.7; 248 -7.6; 262 -7.4; 277 -7.3; 292 -7.1; " +
            "309 -6.9; 326 -6.8; 345 -6.6; 364 -6.5; 385 -6.4; 406 -6.3; 429 -6.2; 453 -6.2; 479 -6.1; 506 -6.1; " +
            "534 -6.1; 565 -6.0; 596 -6.0; 630 -6.0; 665 -6.0; 703 -6.0; 743 -6.0; 784 -6.0; 829 -6.1; 875 -6.2; " +
            "924 -6.4; 977 -6.6; 1032 -6.7; 1090 -6.9; 1151 -7.1; 1216 -7.2; 1284 -7.3; 1357 -7.3; 1433 -7.3; " +
            "1514 -7.1; 1599 -6.9; 1689 -6.6; 1784 -6.3; 1885 -6.0; 1991 -5.8; 2103 -5.7; 2221 -5.7; 2347 -5.8; " +
            "2479 -6.1; 2618 -6.6; 2766 -7.0; 2921 -7.3; 3086 -7.6; 3260 -7.8; 3443 -7.7; 3637 -7.2; 3842 -6.3; " +
            "4058 -5.2; 4287 -4.6; 4528 -5.2; 4783 -6.2; 5052 -6.7; 5337 -6.8; 5637 -6.3; 5955 -5.2; 6290 -3.9; " +
            "6644 -3.1; 7018 -3.3; 7414 -3.6; 7831 -3.5; 8272 -3.3; 8738 -3.1; 9230 -3.1; 9749 -3.2; 10298 -3.4; " +
            "10878 -3.9; 11490 -4.5; 12137 -5.2; 12821 -6.0; 13543 -6.9; 14305 -8.0; 15110 -9.1; 15961 -10.4; " +
            "16860 -11.8; 17809 -13.3; 18812 -14.9; 19871 -16.6"
    }
}
