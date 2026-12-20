package com.music.bitchord.ui.components.floatingtabbar

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The collapsed row's spacing: the accessory has to carry exactly the spacing
 * that goes away with it. Any less, and a gap is left over once it has shrunk
 * away, which the row then closes in a second step: the stutter the two
 * circles had when a song was dismissed.
 */
class InlineRowGapsTest {

    private val spacing = 14.dp

    private val layouts = listOf(true, false).flatMap { tab -> listOf(true, false).map { standalone -> tab to standalone } }

    /** One gap between each pair of neighbours. */
    private fun gapsAmong(items: Int): Dp = spacing * (items - 1).coerceAtLeast(0)

    @Test
    fun `with the accessory every pair of neighbours is one gap apart`() {
        for ((hasTab, hasStandalone) in layouts) {
            val gaps = inlineRowGaps(hasTab, hasStandalone, spacing)
            val items = 1 + listOf(hasTab, hasStandalone).count { it }
            assertEquals(
                "tab=$hasTab standalone=$hasStandalone",
                gapsAmong(items),
                gaps.accessoryStart + gaps.accessoryEnd + gaps.betweenTabs,
            )
        }
    }

    @Test
    fun `once the accessory has gone only the circles' own gap is left`() {
        for ((hasTab, hasStandalone) in layouts) {
            val gaps = inlineRowGaps(hasTab, hasStandalone, spacing)
            val items = listOf(hasTab, hasStandalone).count { it }
            assertEquals("tab=$hasTab standalone=$hasStandalone", gapsAmong(items), gaps.betweenTabs)
        }
    }

    @Test
    fun `the accessory's own gap is on the side it has a neighbour`() {
        // [tab] [accessory] [search]: the app's row.
        assertEquals(InlineRowGaps(accessoryStart = 14.dp, accessoryEnd = 0.dp, betweenTabs = 14.dp), inlineRowGaps(true, true, spacing))
        assertEquals(InlineRowGaps(accessoryStart = 0.dp, accessoryEnd = 14.dp, betweenTabs = 0.dp), inlineRowGaps(false, true, spacing))
        assertEquals(InlineRowGaps(accessoryStart = 14.dp, accessoryEnd = 0.dp, betweenTabs = 0.dp), inlineRowGaps(true, false, spacing))
        assertEquals(InlineRowGaps(accessoryStart = 0.dp, accessoryEnd = 0.dp, betweenTabs = 0.dp), inlineRowGaps(false, false, spacing))
    }
}
