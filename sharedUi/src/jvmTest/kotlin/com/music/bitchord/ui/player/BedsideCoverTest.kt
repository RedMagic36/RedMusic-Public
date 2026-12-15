package com.music.bitchord.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Bedside mode takes a proximity reading to mean it's in a pocket or face down. */
class BedsideCoverTest {
    @Test
    fun `a near-or-far sensor is near only at zero`() {
        assertTrue(proximityReadsNear(0f, 5f))
        assertFalse(proximityReadsNear(5f, 5f))
        // Ranges this short are common, and far is the whole of it.
        assertTrue(proximityReadsNear(0f, 1f))
        assertFalse(proximityReadsNear(1f, 1f))
    }

    @Test
    fun `a sensor that measures is near under five centimetres`() {
        assertTrue(proximityReadsNear(3f, 10f))
        assertFalse(proximityReadsNear(5f, 10f))
        assertFalse(proximityReadsNear(8f, 10f))
    }

    @Test
    fun `a reading that makes no sense is never near`() {
        assertFalse(proximityReadsNear(-1f, 5f))
        assertFalse(proximityReadsNear(0f, 0f))
        assertFalse(proximityReadsNear(Float.NaN, 5f))
        assertFalse(proximityReadsNear(0f, Float.NaN))
    }
}
