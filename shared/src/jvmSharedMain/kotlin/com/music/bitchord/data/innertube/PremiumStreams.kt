package com.music.bitchord.data.innertube

import com.music.bitchord.data.MonotonicClock
import java.util.concurrent.ConcurrentHashMap

/**
 * What each signed-in account has shown about YouTube Premium's 256 kbps
 * audio (itag 141 AAC, itag 774 Opus), so [InnerTubeXResolver.extract] only
 * spends its Premium ask where it can pay off.
 *
 * An account nothing is known about yet is asked, as before. A Premium stream
 * marks it Premium. [MISS_LIMIT] ordinary answers, failures or timeouts in a
 * row mark it not, and it isn't asked again until [RECHECK_MS] has passed, so
 * an account without Premium, or a Premium path having a bad day, stops
 * putting a second extraction in front of every song.
 *
 * Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
 */
internal class PremiumStreams(private val nowMs: () -> Long = { MonotonicClock.nowMs() }) {

    private class Verdict(val premium: Boolean, val atMs: Long)

    private val verdicts = ConcurrentHashMap<String, Verdict>()
    private val misses = ConcurrentHashMap<String, Int>()

    /** Whether [account] is worth the Premium ask: yes, unless it lately showed it isn't Premium. */
    fun worthAsking(account: String): Boolean {
        val verdict = verdicts[account] ?: return true
        return verdict.premium || nowMs() - verdict.atMs >= RECHECK_MS
    }

    fun isPremium(account: String): Boolean = verdicts[account]?.premium == true

    /** [account] got a Premium stream, from the Premium ask or from any other. */
    fun hit(account: String) {
        misses.remove(account)
        verdicts[account] = Verdict(premium = true, atMs = nowMs())
    }

    /** The Premium ask for [account] came back ordinary, failed or ran out of time. */
    fun miss(account: String) {
        val count = misses.merge(account, 1) { a, b -> a + b } ?: 1
        if (count >= MISS_LIMIT) {
            misses.remove(account)
            verdicts[account] = Verdict(premium = false, atMs = nowMs())
        }
    }

    companion object {
        /** YouTube's Premium audio: AAC and Opus at 256 kbps. */
        val PREMIUM_ITAGS = setOf(141, 774)

        /** Below the 256 Premium lists and above every ordinary rung (Opus 160, AAC 128). */
        const val PREMIUM_MIN_BPS = 240_000

        const val MISS_LIMIT = 3

        const val RECHECK_MS = 6 * 60 * 60 * 1000L

        private val ITAG_PARAM = Regex("""[?&]itag=(\d+)""")

        /** Whether a stream is Premium audio, by its itag (from [url] when not given) or its bitrate. */
        fun isPremiumStream(itag: Int?, bitrate: Int?, url: String): Boolean {
            val format = itag ?: ITAG_PARAM.find(url)?.groupValues?.get(1)?.toIntOrNull()
            return format in PREMIUM_ITAGS || (bitrate ?: 0) >= PREMIUM_MIN_BPS
        }
    }
}
