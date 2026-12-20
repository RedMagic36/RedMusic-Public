package com.music.bitchord.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * The listener's pause, eased out. Adapted from LastWave
 * (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
 */
class PauseFadeTest {

    /** A player playing [song] until something pauses it, logging what is done to it. */
    private class FakePlayer {
        var volume = 1f
        var playWhenReady = true
        var buffering = false
        var song: String? = "a"
        var positionMs = 60_000L
        var pauses = 0
        val log = mutableListOf<String>()

        val player: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "getVolume" -> volume
                "setVolume" -> {
                    volume = args!![0] as Float
                    log += "volume $volume"
                    null
                }
                "getPlayWhenReady" -> playWhenReady
                "isPlaying" -> playWhenReady && !buffering
                "getCurrentMediaItem" -> song?.let { MediaItem.Builder().setMediaId(it).build() }
                "getCurrentPosition" -> positionMs
                "pause" -> {
                    playWhenReady = false
                    pauses++
                    log += "pause"
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args!![0]
                "toString" -> "player"
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Player
    }

    /** The player's thread: a step runs when the clock reaches it. */
    private class Looper {
        var now = 0L
        private val queue = mutableListOf<Pair<Long, Runnable>>()
        val pending: Int get() = queue.size

        fun post(step: Runnable, delayMs: Long) {
            queue += (now + delayMs) to step
        }

        fun unpost(step: Runnable) {
            queue.removeAll { it.second === step }
        }

        fun advance(ms: Long) {
            val until = now + ms
            while (true) {
                val next = queue.minByOrNull { it.first }?.takeIf { it.first <= until } ?: break
                queue.remove(next)
                now = next.first
                next.second.run()
            }
            now = until
        }
    }

    private val fake = FakePlayer()
    private val looper = Looper()
    private var allowed = true
    private val fade = PauseFade(fake.player, { allowed }, { looper.now }, looper::post, looper::unpost)

    @Test
    fun aPauseFallsAwayAndLandsAtTheBottomAtTheVolumeItHad() {
        assertTrue(fade.start())
        assertTrue(fade.running)

        looper.advance(PauseFade.LENGTH_MS / 2)
        assertTrue(fake.playWhenReady)
        assertTrue(fake.volume < 0.5f)

        looper.advance(PauseFade.LENGTH_MS / 2)
        assertEquals(1, fake.pauses)
        assertEquals(1f, fake.volume)
        assertFalse(fade.running)
        assertNull(fade.heldAtMs)
        assertEquals(0, looper.pending)
    }

    @Test
    fun itOnlyTurnsDownAndIsAlmostSilentWhenItPauses() {
        fade.start()
        looper.advance(PauseFade.LENGTH_MS)

        val faded = fake.log.takeWhile { it != "pause" }.map { it.removePrefix("volume ").toFloat() }
        assertEquals(faded.sortedDescending(), faded)
        assertTrue(faded.last() < 0.01f)
    }

    @Test
    fun theVolumeGoesBackOnlyOnceItHasPaused() {
        fade.start()
        looper.advance(PauseFade.LENGTH_MS)

        assertEquals(listOf("pause", "volume 1.0"), fake.log.takeLast(2))
    }

    @Test
    fun itFadesFromTheLevelThePlayerHadAndPutsThatBack() {
        fake.volume = 0.5f
        fade.start()

        looper.advance(PauseFade.STEP_MS * 4)
        assertEquals(0.5f * PauseFade.gain(PauseFade.STEP_MS * 4), fake.volume, 1e-6f)

        looper.advance(PauseFade.LENGTH_MS)
        assertEquals(0.5f, fake.volume)
    }

    @Test
    fun theSeekBarIsHeldWhereThePauseWasAskedFor() {
        fade.start()
        fake.positionMs = 60_300L
        looper.advance(PauseFade.LENGTH_MS - PauseFade.STEP_MS)

        assertEquals(60_000L, fade.heldAtMs)
    }

    @Test
    fun playWhileItFadesTakesThePauseBack() {
        fade.start()
        looper.advance(PauseFade.LENGTH_MS / 4)

        fade.cancel()
        assertFalse(fade.running)
        assertTrue(fake.playWhenReady)
        assertEquals(1f, fake.volume)

        looper.advance(PauseFade.LENGTH_MS * 2)
        assertEquals(0, fake.pauses)
        assertEquals(0, looper.pending)
    }

    @Test
    fun aSecondPauseIsTheSamePauseNotAFreshFade() {
        fade.start()
        looper.advance(PauseFade.LENGTH_MS / 2)

        assertFalse(fade.start())
        assertTrue(fade.running)

        looper.advance(PauseFade.LENGTH_MS / 2)
        assertEquals(1, fake.pauses)
    }

    @Test
    fun itDoesNotStartOnAPlayerThatIsNotPlayingIsSilentOrIsNotAllowed() {
        fake.buffering = true
        assertFalse(fade.start())

        fake.buffering = false
        fake.volume = 0f
        assertFalse(fade.start())

        fake.volume = 1f
        allowed = false
        assertFalse(fade.start())

        assertFalse(fade.running)
        assertEquals(0, looper.pending)
        assertEquals(0, fake.pauses)
    }

    @Test
    fun theQueueRunningOnUnderItLandsThePauseAtOnce() {
        fade.start()
        looper.advance(PauseFade.LENGTH_MS / 4)

        fake.song = "b"
        looper.advance(PauseFade.STEP_MS)

        assertEquals(1, fake.pauses)
        assertEquals(1f, fake.volume)
        assertFalse(fade.running)
    }

    @Test
    fun repeatComingRoundLandsItToo() {
        fade.start()
        looper.advance(PauseFade.LENGTH_MS / 4)

        fake.positionMs = 50L
        looper.advance(PauseFade.STEP_MS)

        assertEquals(1, fake.pauses)
        assertFalse(fade.running)
    }

    @Test
    fun somethingElseTakingTheVolumeLandsIt() {
        fade.start()
        looper.advance(PauseFade.LENGTH_MS / 4)

        allowed = false
        looper.advance(PauseFade.STEP_MS)

        assertEquals(1, fake.pauses)
        assertEquals(1f, fake.volume)
        assertFalse(fade.running)
    }

    @Test
    fun pausedBySomethingElseItLetsGoWithoutPausingAgain() {
        fade.start()
        looper.advance(PauseFade.LENGTH_MS / 4)

        // A call taking audio focus.
        fake.playWhenReady = false
        looper.advance(PauseFade.STEP_MS)

        assertFalse(fade.running)
        assertEquals(0, fake.pauses)
        assertEquals(1f, fake.volume)
        assertEquals(0, looper.pending)
    }

    @Test
    fun landingPausesAtOnceAndStopsTheSteps() {
        fade.start()
        looper.advance(PauseFade.LENGTH_MS / 4)

        fade.land()
        assertEquals(1, fake.pauses)
        assertEquals(1f, fake.volume)
        assertEquals(0, looper.pending)

        fade.land()
        assertEquals(1, fake.pauses)
    }

    @Test
    fun theCurveRunsFromFullToSilence() {
        assertEquals(1f, PauseFade.gain(0L))
        assertEquals(1f, PauseFade.gain(-5L))
        assertEquals(0.25f, PauseFade.gain(PauseFade.LENGTH_MS / 2), 1e-6f)
        assertEquals(0f, PauseFade.gain(PauseFade.LENGTH_MS))
        assertEquals(0f, PauseFade.gain(PauseFade.LENGTH_MS * 2))
    }
}
