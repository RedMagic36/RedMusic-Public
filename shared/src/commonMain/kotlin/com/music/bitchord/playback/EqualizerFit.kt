package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * The seven manual gains whose summed response comes closest to [targetDb] at
 * [frequenciesHz]: a headphone correction curve such as AutoEQ's GraphicEQ,
 * as the manual tab can play it.
 *
 * Fitted, not sampled. The bands are about 1.3 octaves apart with a Q of 1, so
 * they overlap: reading the target off at each centre and setting that band to
 * it double-counts wherever two neighbours both lift, and misses every feature
 * that falls between centres. This solves for all seven at once against the
 * same section shapes [EqualizerProcessor] runs ([sectionGainDb]) — damped
 * Gauss–Newton, every gain held inside the sliders' range.
 *
 * The target's own level is dropped by pinning its midrange
 * ([ANCHOR_LOW_HZ]..[ANCHOR_HIGH_HZ]) to 0 dB, so the sliders read as "this
 * much more or less than the mids". The level used to be a free term of the
 * fit instead, and that let every band move down together while the level
 * moved up — near enough the same shape, and the least-squares optimum by a
 * fraction of a decibel, but it spent most of the sliders' range, and a
 * plain bass lift came back as every other band cut 4 to 7 dB. How loud the
 * result sits is the preamp's business, which [EqCurve.of] works out itself.
 *
 * Points outside [FIT_LOW_HZ]..[FIT_HIGH_HZ] are ignored, and those above
 * [TREBLE_HZ] count for less: measurements there vary with how a headphone
 * sits on the head more than with the headphone. Flat when fewer than
 * [MIN_POINTS] usable points are given.
 */
fun fitManualBands(frequenciesHz: FloatArray, targetDb: FloatArray): List<Float> {
    val bands = EqLayout.MANUAL_COUNT
    if (frequenciesHz.size != targetDb.size) return List(bands) { 0f }
    val used = frequenciesHz.indices.filter {
        frequenciesHz[it] in FIT_LOW_HZ..FIT_HIGH_HZ && targetDb[it].isFinite()
    }
    if (used.size < MIN_POINTS) return List(bands) { 0f }

    val hz = FloatArray(used.size) { frequenciesHz[used[it]] }
    val weight = DoubleArray(used.size) { if (hz[it] > TREBLE_HZ) TREBLE_WEIGHT else 1.0 }
    val midrange = hz.indices.filter { hz[it] in ANCHOR_LOW_HZ..ANCHOR_HIGH_HZ }.ifEmpty { hz.indices.toList() }
    val anchor = midrange.sumOf { weight[it] * targetDb[used[it]] } / midrange.sumOf { weight[it] }
    val target = DoubleArray(used.size) { targetDb[used[it]] - anchor }
    // A light pull towards 0 dB, so neighbouring bands can't settle at large
    // opposing gains that all but cancel.
    val ridge = RIDGE * weight.sum()
    val slots = List(bands) { EqLayout.slots[EqLayout.MANUAL_FIRST + it] }

    val gains = DoubleArray(bands)
    val row = DoubleArray(bands)
    var iterations = 0
    while (iterations++ < MAX_ITERATIONS) {
        val normal = Array(bands) { DoubleArray(bands) }
        val rhs = DoubleArray(bands)
        for (k in hz.indices) {
            var model = 0.0
            for (b in 0 until bands) {
                model += response(slots[b], gains[b], hz[k])
                row[b] = (response(slots[b], gains[b] + STEP_DB, hz[k]) -
                    response(slots[b], gains[b] - STEP_DB, hz[k])) / (2 * STEP_DB)
            }
            val residual = target[k] - model
            for (i in 0 until bands) {
                rhs[i] += weight[k] * row[i] * residual
                for (j in 0 until bands) normal[i][j] += weight[k] * row[i] * row[j]
            }
        }
        for (b in 0 until bands) {
            normal[b][b] += ridge
            rhs[b] -= ridge * gains[b]
        }
        val step = solve(normal, rhs) ?: break
        var largest = 0.0
        for (b in 0 until bands) {
            val next = (gains[b] + step[b]).coerceIn(-RANGE_DB, RANGE_DB)
            largest = max(largest, abs(next - gains[b]))
            gains[b] = next
        }
        if (largest < CONVERGED_DB) break
    }
    // Tenths of a decibel, as the sliders snap; +0.0 so a cut rounded to
    // nothing reads "0", not "-0".
    return gains.map { (round(it * 10.0) / 10.0 + 0.0).toFloat() }
}

private fun response(slot: FilterSlot, gainDb: Double, hz: Float): Double =
    sectionGainDb(slot, gainDb.toFloat(), EqLayout.MANUAL_Q, hz).toDouble()

/** Gaussian elimination with partial pivoting; null when the system is singular. */
private fun solve(matrix: Array<DoubleArray>, rhs: DoubleArray): DoubleArray? {
    val n = rhs.size
    val a = Array(n) { matrix[it].copyOf() }
    val b = rhs.copyOf()
    for (col in 0 until n) {
        var pivot = col
        for (r in col + 1 until n) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
        if (abs(a[pivot][col]) < 1e-12) return null
        if (pivot != col) {
            val rowSwap = a[pivot]; a[pivot] = a[col]; a[col] = rowSwap
            val rhsSwap = b[pivot]; b[pivot] = b[col]; b[col] = rhsSwap
        }
        for (r in col + 1 until n) {
            val factor = a[r][col] / a[col][col]
            if (factor == 0.0) continue
            for (c in col until n) a[r][c] -= factor * a[col][c]
            b[r] -= factor * b[col]
        }
    }
    val x = DoubleArray(n)
    for (r in n - 1 downTo 0) {
        var sum = b[r]
        for (c in r + 1 until n) sum -= a[r][c] * x[c]
        x[r] = sum / a[r][r]
    }
    return x
}

private const val FIT_LOW_HZ = 20f
private const val FIT_HIGH_HZ = 16_000f
private const val ANCHOR_LOW_HZ = 300f
private const val ANCHOR_HIGH_HZ = 3_000f
private const val TREBLE_HZ = 10_000f
private const val TREBLE_WEIGHT = 0.5
private const val MIN_POINTS = 8
private const val RIDGE = 0.002
private const val MAX_ITERATIONS = 12
private const val CONVERGED_DB = 0.01
private const val STEP_DB = 0.25
private val RANGE_DB = EqLayout.MANUAL_RANGE_DB.toDouble()
