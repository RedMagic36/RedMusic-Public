package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isUnresolvedSpotify
import java.util.Locale

/*
 * The ids Android Auto's browse rows carry, and the matching a voice or typed
 * search falls back on with no signal. Pure, so unit tests reach all of it.
 *
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord, GNU GPL v3).
 */

/** A car row from a list this run no longer holds, or holds for another account. */
internal class ExpiredBrowseContextException :
    IllegalArgumentException("Browse context expired; reopen the folder")

/** A play request that found nothing to play, e.g. a voice search with no match. */
internal class NothingToPlayException : IllegalStateException("Nothing to play")

/** A locked party listener asked for something only the host can do. */
internal class PartyLockedException : IllegalStateException("Party controls are locked")

/** "Play music" answered by playing the queue already loaded; nothing to replace. */
internal class PlayedInPlaceException : IllegalStateException("Already queued; playing in place")

private const val MOOD_PREFIX = "mood:"

/**
 * [value] when it was cached for the account signed in now ([current]; null is signed out),
 * else null: after an account switch the car never shows the previous account's lists.
 */
internal fun <T> ofAccount(value: T?, cachedFor: String?, current: String?): T? = value.takeIf { cachedFor == current }

/**
 * A car list row: [token] and [index] point into the in-memory list it was browsed from;
 * [videoId] and [parentId] are what finds it again once that list is gone. The Google app's
 * "For you" card keeps rows across Plonker restarts, and a row that only pointed into a list
 * from an earlier run played nothing. Null for ids made before they were carried.
 */
internal data class AutoBrowseRowId(val token: String, val index: Int, val videoId: String?, val parentId: String?)

private fun String.idPart() = java.net.URLEncoder.encode(this, "UTF-8")
private fun String.fromIdPart() = takeIf { it.isNotEmpty() }?.let { java.net.URLDecoder.decode(it, "UTF-8") }

internal fun autoBrowseRowId(token: String, index: Int, videoId: String, parentId: String?): String =
    "auto-browse:$token:$index:${videoId.idPart()}:${parentId.orEmpty().idPart()}"

internal fun parseAutoBrowseRowId(id: String): AutoBrowseRowId? {
    val parts = id.split(':')
    if (parts.size !in setOf(3, 5) || parts[0] != "auto-browse") return null
    val index = parts[2].toIntOrNull() ?: return null
    return AutoBrowseRowId(parts[1], index, parts.getOrNull(3)?.fromIdPart(), parts.getOrNull(4)?.fromIdPart())
}

/** A Shuffle row: the list it shuffles, and that list's browse id to load it again by. */
internal fun autoShuffleId(token: String, parentId: String?): String =
    "auto-shuffle:$token:${parentId.orEmpty().idPart()}"

internal fun parseAutoShuffleId(id: String): Pair<String, String?>? {
    val parts = id.split(':')
    if (parts.size !in 2..3 || parts[0] != "auto-shuffle") return null
    return parts[1] to parts.getOrNull(2)?.fromIdPart()
}

/** A mood or genre category's car id; its params token is base64, which never holds '|'. */
internal fun moodMediaId(browseId: String, params: String?): String = "$MOOD_PREFIX$browseId|${params.orEmpty()}"

/** [moodMediaId]'s browse id and params (null when it had none); null for any other id. */
internal fun parseMoodMediaId(id: String): Pair<String, String?>? {
    if (!id.startsWith(MOOD_PREFIX)) return null
    val browseId = id.removePrefix(MOOD_PREFIX).substringBefore('|', missingDelimiterValue = "")
    if (browseId.isEmpty()) return null
    return browseId to id.substringAfter('|').ifEmpty { null }
}

/** Where a shuffled list starts: any row that plays, at random; null when none does. */
internal fun shuffleStartIndex(songs: List<Song>, random: kotlin.random.Random = kotlin.random.Random): Int? =
    songs.indices.filter { !songs[it].isUnresolvedSpotify }.randomOrNull(random)

/**
 * Whether an offline song answers a spoken or typed [query]: every word of it
 * appears in the title or artist, so "Hello by Adele" finds Hello by Adele.
 * Words under three letters ("by") are skipped unless they are all there is.
 * Split on whitespace and Unicode punctuation, so non-Latin titles match too.
 */
internal fun offlineQueryMatches(query: String, title: String, artist: String): Boolean {
    val words = query.foldForMatch().split(MATCH_SEPARATORS).filter { it.isNotEmpty() }
    val needles = words.filter { it.length > 2 }.ifEmpty { words }
    if (needles.isEmpty()) return false
    val haystack = "$title $artist".foldForMatch()
    val haystackWords = haystack.split(MATCH_SEPARATORS)
    // A word must start a word ("one" is not "someone"); scripts written without
    // spaces have no words to start, so there it is anywhere in the text.
    return needles.all { needle ->
        if (needle.writtenWithoutSpaces()) needle in haystack else haystackWords.any { it.startsWith(needle) }
    }
}

/**
 * How well an offline song answers [query], for ordering matches: each query
 * word (short ones too) found at the start of a word scores one, and an exact
 * title scores one more. "One by U2" ranks U2's One over One Kiss.
 */
internal fun offlineMatchScore(query: String, title: String, artist: String): Int {
    val words = query.foldForMatch().split(MATCH_SEPARATORS).filter { it.isNotEmpty() }
    val haystackWords = "$title $artist".foldForMatch().split(MATCH_SEPARATORS)
    val wordHits = words.count { word -> haystackWords.any { it.startsWith(word) } }
    val titleWords = title.foldForMatch().split(MATCH_SEPARATORS).filter { it.isNotEmpty() }.joinToString(" ")
    val asked = words.joinToString(" ")
    val titleIsAsked = titleWords.isNotEmpty() && (asked == titleWords || asked.startsWith("$titleWords "))
    return wordHits + if (titleIsAsked) 1 else 0
}

private val MATCH_SEPARATORS = Regex("[\\s\\p{P}]+")
private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val UNSPACED_SCRIPTS = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER,
    Character.UnicodeScript.MYANMAR,
)

/** Lowercase with accents dropped, so "beyonce" finds "Beyoncé". */
private fun String.foldForMatch(): String =
    java.text.Normalizer.normalize(lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")

private fun String.writtenWithoutSpaces(): Boolean = any { Character.UnicodeScript.of(it.code) in UNSPACED_SCRIPTS }
