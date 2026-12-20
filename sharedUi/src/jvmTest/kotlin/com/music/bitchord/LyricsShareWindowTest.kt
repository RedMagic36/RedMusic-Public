package com.music.bitchord

// Ported from BitChord (github.com/kushagrasinghx/BitChord, GPL-3.0).

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.ui.player.lyrics.singWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** How much of the song a picked line takes in the lyrics share video. */
class LyricsShareWindowTest {
    private val lines = listOf(
        LyricLine(timeMs = 1_000, text = "first", sungUntilMs = 2_000),
        LyricLine(timeMs = 3_000, text = "second"),
        LyricLine(timeMs = 20_000, text = "after a long break"),
    )

    @Test
    fun aRunOfPickedLinesPlaysOnToTheNextStamp() =
        assertEquals(1_000L to 3_000L, singWindow(lines, 0, nextPicked = 1))

    @Test
    fun theLastLineOfARunStopsJustAfterItWasSung() =
        assertEquals(1_000L to 2_600L, singWindow(lines, 0, nextPicked = null))

    @Test
    fun aBreakOfThreeSecondsEndsTheLineAtItsOwnEndEvenWithTheNextPicked() {
        val withBreak = listOf(
            LyricLine(timeMs = 1_000, text = "before the break", sungUntilMs = 2_000),
            LyricLine(timeMs = 6_000, text = "after it"),
        )
        // The break is the card's three dots, timed on their own.
        assertEquals(1_000L to 2_600L, singWindow(withBreak, 0, nextPicked = 1))
    }

    @Test
    fun aLineBeforeALongInstrumentalIsHeldNoLongerThanNineSeconds() =
        assertEquals(3_000L to 12_000L, singWindow(lines, 1, nextPicked = null))

    @Test
    fun theSongsLastLineGetsFiveSeconds() =
        assertEquals(20_000L to 25_000L, singWindow(lines, 2, nextPicked = null))

    @Test
    fun noWindowForALineThatIsNotThere() = assertNull(singWindow(lines, 5, nextPicked = null))
}
