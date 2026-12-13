package com.music.bitchord.data.innertube

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PremiumStreamsTest {

    @Test
    fun `an account nothing is known about is asked`() {
        val premium = PremiumStreams(nowMs = { 0L })
        assertTrue(premium.worthAsking("acct"))
        assertFalse(premium.isPremium("acct"))
    }

    @Test
    fun `misses in a row stop the asking and a hit in between resets them`() {
        val premium = PremiumStreams(nowMs = { 0L })
        repeat(PremiumStreams.MISS_LIMIT - 1) { premium.miss("acct") }
        premium.hit("acct")
        repeat(PremiumStreams.MISS_LIMIT - 1) { premium.miss("acct") }
        assertTrue(premium.worthAsking("acct"))
        assertTrue(premium.isPremium("acct"))
        premium.miss("acct")
        assertFalse(premium.worthAsking("acct"))
        assertFalse(premium.isPremium("acct"))
    }

    @Test
    fun `an account that stopped being asked is asked again after the recheck time`() {
        var now = 0L
        val premium = PremiumStreams(nowMs = { now })
        repeat(PremiumStreams.MISS_LIMIT) { premium.miss("acct") }
        now = PremiumStreams.RECHECK_MS - 1
        assertFalse(premium.worthAsking("acct"))
        now = PremiumStreams.RECHECK_MS
        assertTrue(premium.worthAsking("acct"))
    }

    @Test
    fun `each account keeps its own answer`() {
        val premium = PremiumStreams(nowMs = { 0L })
        repeat(PremiumStreams.MISS_LIMIT) { premium.miss("free") }
        premium.hit("paid")
        assertFalse(premium.worthAsking("free"))
        assertTrue(premium.worthAsking("paid"))
        assertTrue(premium.worthAsking("new"))
    }

    @Test
    fun `premium streams are told apart by itag or bitrate`() {
        val url = "https://rr1---sn.googlevideo.com/videoplayback?expire=1&itag=%d&source=youtube"
        assertTrue(PremiumStreams.isPremiumStream(141, 256_000, ""))
        assertTrue(PremiumStreams.isPremiumStream(774, 230_000, ""))
        assertTrue(PremiumStreams.isPremiumStream(null, null, url.format(141)))
        assertTrue(PremiumStreams.isPremiumStream(null, 256_000, ""))
        assertFalse(PremiumStreams.isPremiumStream(140, 130_000, ""))
        assertFalse(PremiumStreams.isPremiumStream(251, 160_000, ""))
        assertFalse(PremiumStreams.isPremiumStream(null, null, url.format(251)))
        assertFalse(PremiumStreams.isPremiumStream(null, null, url.format(1411)))
    }
}
