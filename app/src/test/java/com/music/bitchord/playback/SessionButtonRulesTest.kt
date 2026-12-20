package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionButtonRulesTest {

    private val catalogue = Song(videoId = "abc123", title = "t", artist = "a", thumbnailUrl = null)

    private fun plan(
        song: Song? = catalogue,
        canLike: Boolean = true,
        liked: Boolean = false,
        shuffleOn: Boolean = false,
        inParty: Boolean = false,
        canStartParty: Boolean = false,
        partyStarting: Boolean = false,
        leaveArmed: Boolean = false,
    ) = SessionButtonRules.plan(song, canLike, liked, shuffleOn, inParty, canStartParty, partyStarting, leaveArmed)

    @Test
    fun `favorite shows the track's state, or is left off when it can't be liked`() {
        assertEquals(false, plan(liked = false).favorite)
        assertEquals(true, plan(liked = true).favorite)
        assertNull(plan(canLike = false, liked = true).favorite)
    }

    @Test
    fun `shuffle mirrors the setting`() {
        assertTrue(plan(shuffleOn = true).shuffleOn)
        assertFalse(plan(shuffleOn = false).shuffleOn)
    }

    @Test
    fun `a station starts off a catalogue track but not a file on the device`() {
        assertTrue(plan().station)
        assertFalse(plan(song = catalogue.copy(videoId = "content://media/1")).station)
        assertFalse(plan(song = catalogue.copy(videoId = "file:///sdcard/a.flac")).station)
        assertFalse(plan(song = catalogue.copy(videoId = "")).station)
        assertFalse(plan(song = null).station)
    }

    @Test
    fun `no Radio in a party, whose queue is shared`() {
        assertFalse(plan(inParty = true).station)
    }

    @Test
    fun `the car offers a party only to someone who can start one`() {
        assertNull(plan(canStartParty = false).party)
        assertEquals(CarPartyButton.START, plan(canStartParty = true).party)
        assertEquals(CarPartyButton.CREATING, plan(canStartParty = true, partyStarting = true).party)
    }

    @Test
    fun `in a party the car's button leaves it, and a first tap only arms it`() {
        assertEquals(CarPartyButton.LEAVE, plan(inParty = true, canStartParty = true).party)
        assertEquals(CarPartyButton.CONFIRM_LEAVE, plan(inParty = true, leaveArmed = true).party)
    }
}
