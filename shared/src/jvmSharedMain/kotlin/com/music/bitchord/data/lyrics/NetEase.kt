package com.music.bitchord.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.Locale
import kotlin.math.abs

/**
 * Lyrics from NetEase Cloud Music (music.163.com), through the key-less web
 * API its own site calls.
 *
 * Two requests: a search for the song, then that song's lyrics by id. NetEase
 * keeps two copies of a song's words: `yrc`, its word-timed karaoke format
 * (read by [KaraokeLrc]), and `lrc`, ordinary line-timed LRC. The word-timed
 * copy is taken where there is one. The catalogue is strongest where
 * [KuGou]'s is, on Chinese, Japanese and Korean releases, and carries a good
 * share of everything else.
 *
 * Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
 */
object NetEase {

    private const val SEARCH = "https://music.163.com/api/search/get"
    private const val LYRIC = "https://music.163.com/api/song/lyric"

    /**
     * How far a search hit's length may be from the playing track's: wide
     * enough for a video's extra second or two of silence, narrow enough to
     * rule out most other edits of the song.
     */
    private const val DURATION_TOLERANCE_MS = 8_000L

    /**
     * The same, for a hit whose artist doesn't match: only the same recording
     * filed under another name for its artist comes this close.
     */
    private const val STRANGER_TOLERANCE_MS = 2_000L

    suspend fun lyrics(title: String, artist: String, durationMs: Long): List<LyricLine>? =
        withContext(Dispatchers.IO) {
            if (title.isBlank()) return@withContext null
            val id = search(title, artist, durationMs) ?: return@withContext null
            val url = LYRIC.toHttpUrl().newBuilder()
                .addQueryParameter("id", id.toString())
                .addQueryParameter("lv", "1")
                .addQueryParameter("yv", "1")
                .build()
            lyricsGet(url.toString())?.let(::parse)
        }

    private fun search(title: String, artist: String, durationMs: Long): Long? {
        val url = SEARCH.toHttpUrl().newBuilder()
            .addQueryParameter("s", listOf(title, artist).filter { it.isNotBlank() }.joinToString(" "))
            .addQueryParameter("type", "1")
            .addQueryParameter("limit", "10")
            .build()
        val body = lyricsGet(url.toString()) ?: return null
        val songs = runCatching { lyricsJson.decodeFromString<SearchResponse>(body) }.getOrNull()
            ?.result?.songs.orEmpty()
        return pick(songs, title, artist, durationMs)
    }

    /**
     * The search hit that is this song, or null when none is.
     *
     * The title has to match, once credits, case and punctuation are set
     * aside. Exactly, by the same artist, is the best match. Exactly, under
     * another artist name, counts only within [STRANGER_TOLERANCE_MS] of the
     * track's length: the two catalogues often write one artist differently
     * ("周杰倫" on YouTube, "周杰伦" here), but a cover by someone else is
     * rarely that close. A title that only contains the other, either way
     * round, counts only by the same artist. A hit by the same artist under
     * another title is another song, so the artist alone never matches.
     *
     * Brackets stay part of the title, as [forLyricsSearch] leaves them:
     * "golden hour (DEKKO Remix)" is not "golden hour", even at the same
     * length. Ties go to the closest length, then to NetEase's own order.
     */
    internal fun pick(songs: List<Song>, title: String, artist: String, durationMs: Long): Long? {
        val wantedTitle = normalize(title.forLyricsSearch())
        if (wantedTitle.isEmpty()) return null
        val wantedArtist = normalize(artist)
        return songs
            .mapNotNull { song ->
                val gap = song.duration?.let { abs(it - durationMs) }
                    ?.takeIf { durationMs > 0 && it <= DURATION_TOLERANCE_MS }
                if (durationMs > 0 && gap == null) return@mapNotNull null
                val titles = (listOfNotNull(song.name) + song.alias.orEmpty() + song.transNames.orEmpty())
                    .map { normalize(it.forLyricsSearch()) }
                    .filter { it.isNotEmpty() }
                val exact = wantedTitle in titles
                val partial = titles.any { it.contains(wantedTitle) || wantedTitle.contains(it) }
                val byArtist = song.artists.orEmpty()
                    .flatMap { listOfNotNull(it.name, it.trans) + it.alias.orEmpty() }
                    .any { sameArtist(normalize(it), wantedArtist) }
                val score = when {
                    exact && byArtist -> 3
                    exact && gap != null && gap <= STRANGER_TOLERANCE_MS -> 2
                    partial && byArtist -> 1
                    else -> return@mapNotNull null
                }
                Triple(song.id, score, gap ?: 0L)
            }
            .sortedWith(compareByDescending<Triple<Long, Int, Long>> { it.second }.thenBy { it.third })
            .firstOrNull()
            ?.first
    }

    /**
     * Whether a hit's artist is one of the track's. YouTube names everyone
     * on the track in one string ("Pritam, Arijit Singh & Amitabh
     * Bhattacharya"), so a hit's artist found inside it counts; a name too
     * short for that to mean anything ("V", "IU") has to match whole.
     */
    private fun sameArtist(candidate: String, wanted: String): Boolean = when {
        candidate.isEmpty() || wanted.isEmpty() -> false
        minOf(candidate.length, wanted.length) < 3 -> candidate == wanted
        else -> wanted.contains(candidate) || candidate.contains(wanted)
    }

    /**
     * A lyric answer as lines, or null where it holds no words: an
     * instrumental, a song nobody has filed lyrics for, or a body that isn't
     * NetEase's at all.
     */
    internal fun parse(body: String): List<LyricLine>? {
        val response = runCatching { lyricsJson.decodeFromString<LyricResponse>(body) }.getOrNull()
            ?: return null
        if (response.nolyric == true || response.uncollected == true) return null
        val karaoke = response.yrc?.lyric?.let { KaraokeLrc.parse(stripCredits(it)) }.orEmpty()
        val lines = karaoke.takeIf { found -> found.any { it.isWordSynced } }
            ?: response.lrc?.lyric?.let { LrcLib.parseLrc(stripCredits(it)) }.orEmpty()
        val sung = lines.filterNot { it.isGap }
        // For a song with no words, NetEase still files a "lyric": a stamped
        // "纯音乐，请欣赏" ("pure music, please enjoy"). Sung, it would be the
        // only line of the song.
        if (sung.isEmpty() || sung.all { INSTRUMENTAL in it.text }) return null
        return lines
    }

    /**
     * NetEase opens a song's lyrics with its credits, stamped like the lines
     * of the song: "作词 : …" (words by), "作曲 : …" (music by), the
     * producers after them, and some files close with more. Left in, they
     * would be shown as the song's first and last lines. Newer files write
     * them as JSON instead, which neither parser reads, so those need nothing.
     *
     * At the top, when the file opens with a credit, everything up to the
     * last "label : name" line among the first [CREDIT_WINDOW] lines goes, as
     * long as no more than one line in that stretch is something else:
     * uploaded files like to put the title in among the credits. More than
     * that, and the last one is a sung line with a colon in it, so only the
     * unbroken run of credits the file opens with goes. At the bottom only
     * the unbroken run goes.
     */
    internal fun stripCredits(raw: String): String {
        val lines = raw.lines()
        // Stamped lines with words on them. Anything else (JSON credits,
        // `[ar:…]` tags, a bare stamp marking a pause) is neither a credit
        // nor a sung line, and is left where it is.
        val sung = lines.indices.filter { !sungText(lines[it]).isNullOrEmpty() }
        val isCredit = sung.associateWith { CREDIT.matches(sungText(lines[it])!!) }
        val cut = HashSet<Int>()

        val head = sung.take(CREDIT_WINDOW)
        val lastCredit = head.indexOfLast { isCredit.getValue(it) }
        val strays = head.take(lastCredit.coerceAtLeast(0)).count { !isCredit.getValue(it) }
        cut += if (head.firstOrNull()?.let { isCredit.getValue(it) } == true && strays <= 1) {
            head.take(lastCredit + 1)
        } else {
            head.takeWhile { isCredit.getValue(it) }
        }
        cut += sung.asReversed().filterNot { it in cut }.takeWhile { isCredit.getValue(it) }

        return lines.filterIndexed { index, _ -> index !in cut }.joinToString("\n")
    }

    /** The words of a stamped LRC or YRC line with its stamps taken out; null for a line with no stamp. */
    private fun sungText(line: String): String? {
        val trimmed = line.trim()
        val stamp = LINE_STAMP.find(trimmed) ?: return null
        return trimmed.substring(stamp.range.last + 1).replace(WORD_STAMP, "").trim()
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    private const val INSTRUMENTAL = "纯音乐"

    /** How many lines into a file credits are looked for; see [stripCredits]. */
    private const val CREDIT_WINDOW = 15

    /** An LRC stamp, `[01:23.45]`, or a YRC line's `[83450,2100]`, opening the line. */
    private val LINE_STAMP = Regex("""^\[(?:\d{1,3}:\d{2}(?:[.:]\d{1,3})?|\d{1,8},\d{1,8})]""")

    /** A YRC word's `(83450,300,0)`, or an enhanced LRC word's `<01:23.45>`. */
    private val WORD_STAMP = Regex("""\(\d{1,8},\d{1,8}(?:,-?\d{1,8})?\)|<\d{1,3}:\d{2}[.:]\d{2,3}>""")

    /** "label : name", the label short and colon-free; NetEase writes the colon either width. */
    private val CREDIT = Regex("""^[^:：]{1,24}[:：].+$""")


    @Serializable
    internal data class SearchResponse(val result: Result? = null) {
        @Serializable
        data class Result(val songs: List<Song>? = null)
    }

    @Serializable
    internal data class Song(
        val id: Long,
        val name: String? = null,
        /** Length in milliseconds. */
        val duration: Long? = null,
        val artists: List<Artist>? = null,
        /** Other names the song goes by. */
        val alias: List<String>? = null,
        /** The title translated, usually into Chinese. */
        val transNames: List<String>? = null,
    )

    @Serializable
    internal data class Artist(
        val name: String? = null,
        val alias: List<String>? = null,
        val trans: String? = null,
    )

    @Serializable
    internal data class LyricResponse(
        val lrc: Lyric? = null,
        val yrc: Lyric? = null,
        /** Set for an instrumental. */
        val nolyric: Boolean? = null,
        /** Set where nobody has filed lyrics for the song yet. */
        val uncollected: Boolean? = null,
    )

    @Serializable
    internal data class Lyric(val lyric: String? = null)
}
