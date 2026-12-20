package com.music.bitchord.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.icons.OpalineIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** The like button's heart as geometry, and the broken heart's fall. */
class PlayerLikeAnimationTest {
    private val heart = requireNotNull(heartOutlineOf(OpalineIcons.FavoritesFill))

    @Test
    fun `the like button's heart is read whole, where the glyph draws it`() {
        // Opaline's heart spans 110.5..1215.5 across its 1326 box, and from
        // 163.5 down to about 1160 once its y-up drawing is turned over.
        assertEquals(110.5f / 1326f - 0.5f, heart.bounds.left, 0.005f)
        assertEquals(1215.5f / 1326f - 0.5f, heart.bounds.right, 0.005f)
        assertEquals(163.5f / 1326f - 0.5f, heart.bounds.top, 0.005f)
        assertEquals(1160f / 1326f - 0.5f, heart.bounds.bottom, 0.005f)
    }

    @Test
    fun `inside and outside the heart`() {
        assertTrue(heart.contains(0f, 0f))
        assertTrue(heart.contains(-0.2f, -0.3f))
        assertTrue(heart.contains(0.2f, -0.3f))
        assertTrue(heart.contains(0f, 0.36f))
        // Above the cleft between the lobes, past the side, beside the point.
        assertFalse(heart.contains(0f, -0.34f))
        assertFalse(heart.contains(0.45f, 0f))
        assertFalse(heart.contains(-0.3f, 0.3f))
    }

    @Test
    fun `groups move and scale the outline as an icon is drawn`() {
        // A right triangle drawn y-up with relative steps, turned over by its group.
        val icon = ImageVector.Builder(
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 20f,
            viewportHeight = 20f,
        ).apply {
            group(scaleY = -1f, translationY = 20f) {
                addPath(pathData = addPathNodes("M2 2 l 6 0 l 0 6 z"), fill = SolidColor(Color.Black))
            }
        }.build()
        val outline = assertNotNullOutline(heartOutlineOf(icon))
        assertEquals(-0.4f, outline.bounds.left, 1e-5f)
        assertEquals(-0.1f, outline.bounds.right, 1e-5f)
        assertEquals(0.1f, outline.bounds.top, 1e-5f)
        assertEquals(0.4f, outline.bounds.bottom, 1e-5f)
        assertTrue(outline.contains(-0.15f, 0.35f))
        assertFalse(outline.contains(-0.35f, 0.2f))
    }

    private fun assertNotNullOutline(outline: HeartOutline?): HeartOutline {
        assertNotNull(outline)
        return outline!!
    }

    @Test
    fun `every point of the heart is in exactly one half`() {
        val size = 50f
        val halves = HeartHalves.split(heart, size, Random(7))
        val rng = Random(3)
        var left = 0
        var right = 0
        repeat(4000) {
            val x = (rng.nextFloat() - 0.5f) * size
            val y = (rng.nextFloat() - 0.5f) * size
            val inLeft = halves.contains(x, y, right = false)
            val inRight = halves.contains(x, y, right = true)
            assertEquals(heart.contains(x / size, y / size), inLeft || inRight)
            assertFalse(inLeft && inRight)
            if (inLeft) left++
            if (inRight) right++
        }
        // The crack runs down the middle, so the halves come out about even.
        assertTrue(left > 0 && right > 0)
        assertTrue(abs(left - right) < (left + right) / 4)
    }

    @Test
    fun `each half lies within its bounds`() {
        val size = 50f
        val halves = HeartHalves.split(heart, size, Random(11))
        val rng = Random(5)
        repeat(4000) {
            val point = Offset((rng.nextFloat() - 0.5f) * size, (rng.nextFloat() - 0.5f) * size)
            if (halves.contains(point.x, point.y, right = false)) assertTrue(halves.leftBounds.contains(point))
            if (halves.contains(point.x, point.y, right = true)) assertTrue(halves.rightBounds.contains(point))
        }
    }

    private fun breakHeart(seed: Int): Pair<HeartbreakSimulation, HeartHalves> {
        val dp = 2.75f
        val icon = 19f * dp
        val rng = Random(seed)
        val halves = HeartHalves.split(heart, icon, rng)
        val sim = createHeartbreakSimulation(
            buttonLocal = Offset(900f, 1500f),
            controlsYLocal = 1850f,
            overlayW = 1080f,
            overlayH = 2400f,
            buttonWidth = 34f * dp,
            iconSizePx = icon,
            dpPx = dp,
            halves = halves,
            rng = rng,
        )
        return sim to halves
    }

    @Test
    fun `the dust comes from inside each half, outer edges first`() {
        val (sim, halves) = breakHeart(seed = 21)
        listOf(sim.leftBody to false, sim.rightBody to true).forEach { (body, right) ->
            assertTrue(body.specs.isNotEmpty())
            assertTrue(body.specs.size <= 84)
            body.specs.forEach { assertTrue(halves.contains(it.localX, it.localY, right)) }
            assertEquals(body.specs.sortedBy { it.triggerT }, body.specs)
        }
    }

    @Test
    fun `a broken heart lifts, splits, falls and is gone in time`() {
        val (sim, _) = breakHeart(seed = 42)
        val dp = sim.dpPx
        var frames = 0
        var lowest = sim.fractureCenter.y
        while (!sim.isFinished()) {
            sim.step(1f / 60f)
            lowest = maxOf(lowest, sim.leftBody.y, sim.rightBody.y)
            if (sim.fractured) assertTrue(sim.leftBody.x < sim.rightBody.x)
            frames++
            assertTrue("still going after $frames frames", frames <= 120)
        }
        // It rose off the button before it cracked, and its halves fell well
        // below where it cracked.
        assertTrue(sim.fractureCenter.y < 1500f)
        assertTrue(lowest > sim.fractureCenter.y + 60f * dp)
    }

    @Test
    fun `a like during the fall clears it at once`() {
        val (sim, _) = breakHeart(seed = 9)
        repeat(30) { sim.step(1f / 60f) }
        assertFalse(sim.isFinished())
        sim.requestCancel()
        var frames = 0
        while (!sim.isFinished()) {
            sim.step(1f / 60f)
            frames++
        }
        assertTrue(frames <= 8)
    }
}
