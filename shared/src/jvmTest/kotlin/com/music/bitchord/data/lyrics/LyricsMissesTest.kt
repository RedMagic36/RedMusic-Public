package com.music.bitchord.data.lyrics

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Songs no lyrics source had anything for, kept for a week. Adapted from Mochy
 * (https://github.com/realidkroo/Mochy-Music, GNU GPL v3).
 */
class LyricsMissesTest {

    private val dir: File = Files.createTempDirectory("lyrics-misses").toFile()
    private val file = File(dir, LyricsMisses.FILE_NAME)
    private var now = 1_000_000_000L
    private val day = 24L * 60 * 60 * 1000
    private val asked = setOf(LyricsSource.LRCLIB, LyricsSource.YOUTUBE_MUSIC)

    private fun misses(file: File? = this.file) = LyricsMisses({ file }, { now })

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun aMissStandsForAWeekAndThenLapses() {
        val misses = misses()
        misses.remember("song", asked)
        now += 6 * day
        assertTrue(misses.stands("song", asked))
        now += day
        assertFalse(misses.stands("song", asked))
    }

    @Test
    fun aMissIsKeptAgainstTheSourcesAsked() {
        val misses = misses()
        misses.remember("song", asked)
        // The same set in another order is the same set.
        assertTrue(misses.stands("song", setOf(LyricsSource.YOUTUBE_MUSIC, LyricsSource.LRCLIB)))
        // Another source switched on asks again.
        assertFalse(misses.stands("song", asked + LyricsSource.MUSIXMATCH))
        assertFalse(misses.stands("another song", asked))
    }

    @Test
    fun lyricsFoundEndEveryMissForTheSong() {
        val misses = misses()
        misses.remember("song", asked)
        misses.remember("song", setOf(LyricsSource.GENIUS))
        misses.remember("other", asked)
        misses.forget("song")
        assertFalse(misses.stands("song", asked))
        assertFalse(misses.stands("song", setOf(LyricsSource.GENIUS)))
        assertTrue(misses.stands("other", asked))
        // And the file says so too.
        assertFalse(misses().stands("song", asked))
        assertTrue(misses().stands("other", asked))
    }

    @Test
    fun missesOutliveTheRun() {
        misses().remember("song", asked)
        assertTrue(misses().stands("song", asked))
    }

    @Test
    fun withNoFileTheyLastForThisRunOnly() {
        val misses = misses(file = null)
        misses.remember("song", asked)
        assertTrue(misses.stands("song", asked))
        assertFalse(file.exists())
    }

    @Test
    fun lapsedMissesAreDroppedFromTheFile() {
        val misses = misses()
        misses.remember("old", asked)
        now += 8 * day
        misses.remember("new", asked)
        assertEquals(1, file.readLines().size)
        assertTrue(file.readText().contains("new"))
    }

    @Test
    fun aClockThatWentBackDoesNotKeepAMissForever() {
        val misses = misses()
        misses.remember("song", asked)
        now -= day
        assertFalse(misses.stands("song", asked))
    }

    @Test
    fun aStandingMissIsAnsweredWithoutAskingAnySource() = runBlocking {
        val sources = setOf(LyricsSource.LRCLIB)
        LyricsRepository.misses.remember("lyrics-misses-test", sources)
        try {
            val found = LyricsRepository.lyrics(
                videoId = "lyrics-misses-test",
                title = "Title",
                artist = "Artist",
                durationMs = 200_000L,
                sources = sources,
                order = listOf(LyricsSource.LRCLIB),
                onSourceStarted = { throw AssertionError("asked $it") },
            )
            assertNull(found)
        } finally {
            LyricsRepository.misses.forget("lyrics-misses-test")
        }
    }

    @Test
    fun aFileItCannotReadCostsALookupAndNothingMore() {
        file.writeText("not a miss\n\t\t\n12\tLRCLIB\n" + "x".repeat(10) + "\n")
        val misses = misses()
        assertFalse(misses.stands("song", asked))
        misses.remember("song", asked)
        assertTrue(misses().stands("song", asked))
    }
}
