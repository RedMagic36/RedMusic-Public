package com.music.bitchord.data.lyrics

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Which provider's answer the lyrics lookup keeps. Adapted from BitChord
 * (https://github.com/kushagrasinghx/BitChord, GNU GPL v3) and Auris
 * (https://github.com/OreoMuncher45/Auris, GNU GPL v3).
 */
class LyricsPickTest {

    private fun result(source: LyricsSource, timeMs: Long) =
        LyricsRepository.Result(source, listOf(LyricLine(timeMs = timeMs, text = "line")))

    @Test
    fun `plain lyrics found first do not shadow line-synced ones when syllable sync is preferred`() = runBlocking {
        val picked = LyricsRepository.pick(
            listOf(
                LyricsSource.YOUTUBE_MUSIC to suspend { result(LyricsSource.YOUTUBE_MUSIC, 0L) },
                LyricsSource.LRCLIB to suspend { result(LyricsSource.LRCLIB, 1_000L) },
            ),
            prioritizeSyllableSync = true,
        )
        assertEquals(LyricsSource.LRCLIB, picked?.source)
    }

    @Test
    fun `plain lyrics are still the answer when nothing is timed`() = runBlocking {
        listOf(true, false).forEach { prefer ->
            val picked = LyricsRepository.pick(
                listOf(LyricsSource.YOUTUBE_MUSIC to suspend { result(LyricsSource.YOUTUBE_MUSIC, 0L) }),
                prioritizeSyllableSync = prefer,
            )
            assertEquals(LyricsSource.YOUTUBE_MUSIC, picked?.source)
        }
    }

    @Test
    fun `timed lyrics whose only line starts at zero are not taken for plain`() = runBlocking {
        val zeroStart = LyricsRepository.Result(
            LyricsSource.LRCLIB,
            listOf(LyricLine(timeMs = 0L, text = "Hello", sungUntilMs = 2_000L)),
        )
        listOf(true, false).forEach { prefer ->
            val picked = LyricsRepository.pick(
                listOf(
                    LyricsSource.YOUTUBE_MUSIC to suspend { result(LyricsSource.YOUTUBE_MUSIC, 0L) },
                    LyricsSource.LRCLIB to suspend { zeroStart },
                ),
                prioritizeSyllableSync = prefer,
            )
            assertEquals(LyricsSource.LRCLIB, picked?.source)
        }
    }

    @Test
    fun `a line is timed by its start, its words or its stated end`() {
        assertFalse(LyricLine(0L, "Hello").isTimed)
        assertTrue(LyricLine(1L, "Hello").isTimed)
        assertTrue(LyricLine(0L, "Hello", sungUntilMs = 400L).isTimed)
        assertTrue(LyricLine(0L, "Hello", words = listOf(LyricWord(0L, 400L, "Hello"))).isTimed)
    }

    @Test
    fun `a result of breaks only does not outrank plain lyrics`() = runBlocking {
        val breaksOnly = LyricsRepository.Result(
            LyricsSource.LRCLIB,
            listOf(LyricLine(0L, ""), LyricLine(12_000L, "")),
        )
        listOf(true, false).forEach { prefer ->
            val picked = LyricsRepository.pick(
                listOf(
                    LyricsSource.LRCLIB to suspend { breaksOnly },
                    LyricsSource.YOUTUBE_MUSIC to suspend { result(LyricsSource.YOUTUBE_MUSIC, 0L) },
                ),
                prioritizeSyllableSync = prefer,
            )
            assertEquals(LyricsSource.YOUTUBE_MUSIC, picked?.source)
        }
        assertNull(LyricsRepository.pick(listOf(LyricsSource.LRCLIB to suspend { breaksOnly }), false))
    }

    @Test
    fun `Genius is not asked once anything is in hand`() = runBlocking {
        var asked = false
        val picked = LyricsRepository.pick(
            listOf(
                LyricsSource.YOUTUBE_MUSIC to suspend { result(LyricsSource.YOUTUBE_MUSIC, 0L) },
                LyricsSource.GENIUS to suspend {
                    asked = true
                    result(LyricsSource.GENIUS, 0L)
                },
            ),
            prioritizeSyllableSync = true,
        )
        assertEquals(LyricsSource.YOUTUBE_MUSIC, picked?.source)
        assertFalse(asked)
    }

    @Test
    fun `cancelling the lookup stops it rather than reading as a miss`() = runBlocking {
        var askedNext = false
        val lookup = launch {
            LyricsRepository.pick(
                listOf(
                    LyricsSource.LRCLIB to suspend { awaitCancellation() },
                    LyricsSource.MUSIXMATCH to suspend {
                        askedNext = true
                        null
                    },
                ),
                prioritizeSyllableSync = false,
            )
        }
        yield()
        lookup.cancelAndJoin()
        assertFalse(askedNext)
    }
}
