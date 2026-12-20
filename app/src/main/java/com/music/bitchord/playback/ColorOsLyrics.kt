package com.music.bitchord.playback

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.Locale

/**
 * Synced lyrics on the lock screen of OPPO, OnePlus and realme phones.
 *
 * ColorOS and OxygenOS read a JSON string under [KEY] in the playing session's
 * metadata and scroll the LRC inside it against the session's own position, as
 * they do for their stock music app. [SessionPlayer] puts [payload] there;
 * [ServiceLyrics] fills it, with the lyrics the player screen settled on when
 * it has some for the track, and with its own lookup's otherwise.
 *
 * Only while [com.music.bitchord.data.settings.AppSettings.colorOsLockScreenLyrics]
 * is on. Those phones show the line being sung where the song's name was on
 * their lock-screen player, and open their full lyrics page only for the apps
 * on OPPO's own list in SystemUI, which this app isn't on.
 *
 * Everything here belongs to one track at a time, named by a [Token]. Moving
 * to another track, or back to this one, starts a new generation, and lyrics
 * that arrive for a generation that has passed are turned away, so a slow
 * source can never put one song's words under another.
 *
 * Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
 */
internal class ColorOsLyrics {

    data class Token(val key: String, val generation: Long)

    private var token: Token? = null
    private var generation = 0L
    private var lrc: String? = null
    private var cachedFor: List<Any?>? = null
    private var cached: String? = null

    /**
     * Makes [song] the track described here and returns its token: the same
     * one while it stays, and a new generation, with no lyrics, once it changes.
     */
    @Synchronized
    fun select(song: Song?): Token? {
        val key = song?.let(::keyOf)
        if (key != token?.key) {
            generation++
            token = key?.let { Token(it, generation) }
            lrc = null
        }
        return token
    }

    /** Forgets the track, for when lyrics are switched off or nothing plays. True if there was one. */
    @Synchronized
    fun clear(): Boolean {
        val had = token != null
        select(null)
        return had
    }

    /**
     * Takes [value] (LRC, or null for none) as [expected]'s lyrics. True when
     * that changed what the lock screen is given; false when nothing did, or
     * when the track has moved on since [expected] was handed out.
     */
    @Synchronized
    fun accept(expected: Token, value: String?): Boolean {
        if (expected != token) return false
        // Every controller is sent the whole sheet with each metadata change,
        // and no song needs more than this.
        val next = value?.takeIf { it.length <= MAX_LRC_CHARS }
        if (next == lrc) return false
        lrc = next
        return true
    }

    /** The JSON under [KEY] while [song] plays, from [provider] (this app's package). */
    @Synchronized
    fun payload(song: Song?, provider: String): String? {
        val current = select(song) ?: return null
        val playing = song ?: return null
        val signature = listOf(current, lrc, playing.title, playing.artist, provider)
        if (signature == cachedFor) return cached
        val json = buildJsonObject {
            put("songName", playing.title)
            put("artist", playing.artist)
            put("songId", current.key)
            put("trackKey", current.key)
            put("sessionGeneration", current.generation)
            put("provider", provider)
            put("lyricType", 0)
            put("lyric", lrc.orEmpty())
            put("noLyric", lrc == null)
        }.toString()
        cachedFor = signature
        cached = json
        return json
    }

    companion object {
        const val KEY = "lyricInfo"

        /** The longest sheet handed over. */
        const val MAX_LRC_CHARS = 32_000

        fun isSupportedDevice(manufacturer: String? = android.os.Build.MANUFACTURER): Boolean =
            manufacturer.orEmpty().lowercase(Locale.ROOT).let {
                "oppo" in it || "oneplus" in it || "realme" in it
            }

        /** Synced [lines] as LRC, in order and without blank ones; null when nothing is timed. */
        fun lrcOf(lines: List<LyricLine>): String? = OriginOsMusicCard.lrcOf(
            lines.filter { it.text.isNotBlank() }.sortedBy { it.timeMs },
        )

        /**
         * What [song] goes by in the payload. A YouTube video id as it is;
         * anything else, a file's path or URI above all, only as a hash, since
         * every app with notification access can read the payload.
         */
        fun keyOf(song: Song): String {
            val id = song.videoId
            return when {
                YOUTUBE_ID.matches(id) -> id
                id.isNotEmpty() -> "id:" + sha256(id)
                else -> "song:" + sha256("${song.title}\n${song.artist}")
            }
        }

        /**
         * A short stand-in for a [payload] that changes whenever it does, for
         * [SessionPlayer] to put where MediaMetadata.equals looks. The payload
         * is a cached string, so its hash is worked out once.
         */
        fun fingerprint(payload: String): String = Integer.toHexString(payload.hashCode())

        private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")

        private fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
                .take(8)
                .joinToString("") { "%02x".format(it) }
    }
}
