package com.music.bitchord.ui.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerScrubTest {

    @Test
    fun aReleasedDragSeeksAndHoldsTheDropPoint() {
        val scrub = PlayerScrub()
        var asked: Float? = null
        scrub.drag(0.75f)
        assertTrue(scrub.scrubbing)
        scrub.release { asked = it }
        assertEquals(0.75f, asked)
        assertFalse(scrub.scrubbing)
        // Held where it was dropped until the playhead catches up with it.
        assertEquals(0.75f, scrub.pendingSeek)
        assertEquals(0.75f, scrub.shown(positionMs = 50_000L, durationMs = 200_000L))
    }

    @Test
    fun aCancelledDragGoesBackToThePlayheadWithoutSeeking() {
        // The party's host has the controls: the drag must not land anywhere.
        val scrub = PlayerScrub()
        scrub.drag(0.75f)
        scrub.cancel()
        assertFalse(scrub.scrubbing)
        assertNull(scrub.pendingSeek)
        assertEquals(0.25f, scrub.shown(positionMs = 50_000L, durationMs = 200_000L))
    }

    @Test
    fun aReleaseWithNoDragInProgressSeeksNothing() {
        // What the bar reports when it leaves the screen after being used once:
        // a release with no drag behind it. Landing it would send the last drop
        // point to the player again, seconds after the listener left it.
        val scrub = PlayerScrub()
        val seeks = mutableListOf<Float>()
        scrub.drag(0.75f)
        scrub.release { seeks += it }
        scrub.release { seeks += it }
        assertEquals(listOf(0.75f), seeks)
        // Nor on a bar that was never touched at all.
        PlayerScrub().release { seeks += it }
        assertEquals(listOf(0.75f), seeks)
    }

    @Test
    fun cancellingAlsoLetsGoOfAHeldDropPoint() {
        val scrub = PlayerScrub()
        scrub.drag(0.5f)
        scrub.release { }
        scrub.cancel()
        assertNull(scrub.pendingSeek)
        assertEquals(0.25f, scrub.shown(positionMs = 50_000L, durationMs = 200_000L))
    }

    @Test
    fun aDragTheSongChangesUnderLandsNowhere() {
        // Held near the end of a song as it ran out, a drag used to seek the
        // next song to the same point when let go, and that one skipped too.
        val scrub = PlayerScrub()
        val seeks = mutableListOf<Float>()
        scrub.drag(0.97f)
        scrub.trackChanged()
        assertFalse(scrub.scrubbing)
        // The handle is back on the new song's playhead, and stays there for
        // the rest of that drag.
        scrub.drag(0.98f)
        assertFalse(scrub.scrubbing)
        assertEquals(0.25f, scrub.shown(positionMs = 50_000L, durationMs = 200_000L))
        scrub.release { seeks += it }
        assertTrue(seeks.isEmpty())
        // The drag after it is an ordinary one again.
        scrub.drag(0.5f)
        scrub.release { seeks += it }
        assertEquals(listOf(0.5f), seeks)
    }

    @Test
    fun aSongChangeLetsGoOfAHeldDropPointAndNothingElse() {
        val scrub = PlayerScrub()
        scrub.drag(0.5f)
        scrub.release { }
        scrub.trackChanged()
        assertNull(scrub.pendingSeek)
        // Nothing was under the finger, so the next drag is not held back.
        scrub.drag(0.3f)
        assertTrue(scrub.scrubbing)
    }

    @Test
    fun theRemainingTimeRoundsUpSoTheTwoTimesAddUpToTheSong() {
        assertEquals(180_000L, remainingShownMs(elapsedMs = 0L, durationMs = 180_000L))
        // Half a second in: still 0:00 played, so still 3:00 to go.
        assertEquals(180_000L, remainingShownMs(elapsedMs = 500L, durationMs = 180_000L))
        assertEquals(179_000L, remainingShownMs(elapsedMs = 1_000L, durationMs = 180_000L))
        // The last second reads -0:01, not -0:00.
        assertEquals(1_000L, remainingShownMs(elapsedMs = 179_500L, durationMs = 180_000L))
        assertEquals(0L, remainingShownMs(elapsedMs = 180_000L, durationMs = 180_000L))
        assertEquals(0L, remainingShownMs(elapsedMs = 181_000L, durationMs = 180_000L))
    }

    @Test
    fun theRightHandTimeCanShowTheWholeSongInsteadOfTheTimeLeft() {
        assertEquals("\u22122:30", scrubberEndTime(elapsedMs = 30_000L, durationMs = 180_000L, showTotal = false))
        // The song's length holds still however far in the playhead is.
        assertEquals("3:00", scrubberEndTime(elapsedMs = 30_000L, durationMs = 180_000L, showTotal = true))
        assertEquals("3:00", scrubberEndTime(elapsedMs = 179_000L, durationMs = 180_000L, showTotal = true))
        assertEquals("1:02:03", scrubberEndTime(elapsedMs = 0L, durationMs = 3_723_000L, showTotal = true))
        // Nothing to show until the length is known, whichever is asked for.
        assertEquals("--:--", scrubberEndTime(elapsedMs = 0L, durationMs = 0L, showTotal = true))
        assertEquals("--:--", scrubberEndTime(elapsedMs = 0L, durationMs = 0L, showTotal = false))
    }

    @Test
    fun aSliderTakesASidewaysDragAndLeavesAnUpOrDownOne() {
        // Still inside the slop: undecided.
        assertNull(sliderClaims(dx = 3f, dy = 4f, touchSlop = 8f))
        assertEquals(true, sliderClaims(dx = 9f, dy = 2f, touchSlop = 8f))
        assertEquals(true, sliderClaims(dx = -9f, dy = 2f, touchSlop = 8f))
        // A swipe down, as to close the player, is not the slider's.
        assertEquals(false, sliderClaims(dx = 2f, dy = 9f, touchSlop = 8f))
        assertEquals(false, sliderClaims(dx = 2f, dy = -9f, touchSlop = 8f))
        // Exactly on the diagonal goes to the slider.
        assertEquals(true, sliderClaims(dx = 7f, dy = 7f, touchSlop = 8f))
    }
}
