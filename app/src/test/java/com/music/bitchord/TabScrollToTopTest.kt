package com.music.bitchord

// Ported from BitChord (github.com/kushagrasinghx/BitChord, GPL-3.0).

import com.music.bitchord.ui.navigation.topGlideStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabScrollToTopTest {

    @Test
    fun aListNearTheTopGlidesAllTheWay() {
        // A 2,000px screen of 200px rows: a screen and a half is 15 rows.
        assertNull(topGlideStart(firstIndex = 10, rowPitch = 200f, viewport = 2000))
        assertNull(topGlideStart(firstIndex = 15, rowPitch = 200f, viewport = 2000))
    }

    @Test
    fun aListFarDownJumpsToAScreenAndAHalfFromTheTopFirst() {
        assertEquals(15, topGlideStart(firstIndex = 16, rowPitch = 200f, viewport = 2000))
        assertEquals(15, topGlideStart(firstIndex = 400, rowPitch = 200f, viewport = 2000))
        // Taller rows: fewer of them make up the same distance.
        assertEquals(3, topGlideStart(firstIndex = 40, rowPitch = 1000f, viewport = 2000))
        // A row taller than the whole reach still leaves one to glide past.
        assertEquals(1, topGlideStart(firstIndex = 40, rowPitch = 5000f, viewport = 2000))
    }

    @Test
    fun withNothingToMeasureItGlidesAllTheWay() {
        assertNull(topGlideStart(firstIndex = 40, rowPitch = 0f, viewport = 2000))
        assertNull(topGlideStart(firstIndex = 40, rowPitch = 200f, viewport = 0))
    }
}
