package com.music.bitchord.data.model

/**
 * YouTube channels that put out AI-generated music, from AiSList
 * (https://aisloplist.com), a list the community keeps. What Hide
 * AI-generated music leaves out. (As in ArchiveTune,
 * github.com/rukamori/ArchiveTune, GPL-3.0.)
 *
 * The list names each channel by its handle, "@somechannel", and a YouTube
 * Music row never carries a handle. It carries the artist's name, and an AI
 * channel's name and handle are nearly always the same words, so both sides
 * are compared as [channelKey]s, letters and digits in lower case: "Velvet
 * Hours" and "@velvethours" are one key.
 *
 * Held as sorted 64-bit hashes of the keys rather than the keys themselves.
 * The list runs to some 90,000 channels, which as a set of strings is several
 * megabytes of a phone's memory, and as hashes is well under one. The chance
 * of a name hashing onto a listed channel by accident is about one in
 * 10^14 per lookup.
 */
class AiChannelList private constructor(private val hashes: LongArray) {

    /** How many channels it holds. */
    val size: Int get() = hashes.size

    fun isEmpty(): Boolean = hashes.isEmpty()

    /** Whether [name], a handle, an artist's name or a channel id, is on the list. */
    operator fun contains(name: String?): Boolean {
        val key = channelKey(name) ?: return false
        return hashes.sortedContains(keyHash(key))
    }

    /** This list and [other] as one: the confirmed channels with the likely ones. */
    operator fun plus(other: AiChannelList): AiChannelList = when {
        other.isEmpty() -> this
        isEmpty() -> other
        else -> fromHashes(hashes + other.hashes)
    }

    companion object {
        val EMPTY = AiChannelList(LongArray(0))

        /**
         * A list out of AiSList's own file: one handle or channel id a line,
         * with `!` starting a comment line.
         */
        fun parse(text: String): AiChannelList =
            of(text.lineSequence().filterNot { it.trimStart().startsWith('!') })

        /** A list of these handles, names or channel ids. */
        fun of(names: Sequence<String>): AiChannelList =
            fromHashes(names.mapNotNull(::channelKey).map(::keyHash).toList().toLongArray())

        private fun fromHashes(hashes: LongArray): AiChannelList {
            hashes.sort()
            var kept = 0
            for (index in hashes.indices) {
                if (index == 0 || hashes[index] != hashes[index - 1]) hashes[kept++] = hashes[index]
            }
            return AiChannelList(hashes.copyOf(kept))
        }
    }
}

/**
 * Keys shorter than this name too many real artists by accident: the list
 * holds handles such as "@a", "@2" and "@00", and an artist called "A" is
 * not an AI channel.
 */
private const val MIN_KEY_LENGTH = 3

/**
 * A handle, name or channel id as [AiChannelList] compares them: letters and
 * digits only, in lower case, so "@Velvet.Hours" and "Velvet Hours" match.
 * Null when what is left is too short to tell anyone apart.
 */
fun channelKey(value: String?): String? {
    if (value.isNullOrBlank()) return null
    val key = buildString(value.length) {
        value.forEach { if (it.isLetterOrDigit()) append(it.lowercaseChar()) }
    }
    return key.takeIf { it.length >= MIN_KEY_LENGTH }
}

/** 64-bit FNV-1a over the key's characters. */
private fun keyHash(key: String): Long {
    var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325, FNV's offset basis
    for (char in key) {
        hash = (hash xor char.code.toLong()) * 0x100000001b3L
    }
    return hash
}

private fun LongArray.sortedContains(value: Long): Boolean {
    var low = 0
    var high = size - 1
    while (low <= high) {
        val middle = (low + high) ushr 1
        val found = this[middle]
        when {
            found < value -> low = middle + 1
            found > value -> high = middle - 1
            else -> return true
        }
    }
    return false
}

/** Whether this credit is one of the channels on [list]. */
fun ArtistRef.isOn(list: AiChannelList): Boolean = name in list || browseId in list

/**
 * Whether any artist this song credits is on [list]. A byline that links no
 * one is matched whole and never split into names, since splitting "Simon &
 * Garfunkel" would hold a real duo to two strangers' handles.
 */
fun Song.isByChannelOn(list: AiChannelList): Boolean =
    artists.any { it.isOn(list) } || artistId in list || (artists.isEmpty() && artist in list)

/**
 * Whether this card is by a channel on [list]: an artist or playlist maker
 * its byline links to, or, for an artist's own card, that artist.
 */
fun ShelfItem.isByChannelOn(list: AiChannelList): Boolean =
    channels.any { it.isOn(list) } ||
        (browseId?.startsWith("UC") == true && (title in list || browseId in list))

/** Whether this search row is by a channel on [list], or is that channel's own page. */
fun BrowseItem.isByChannelOn(list: AiChannelList): Boolean =
    channels.any { it.isOn(list) } ||
        (type == BrowseType.ARTIST && (title in list || browseId in list))

/**
 * Shelves without the cards by channels on [list], for Hide AI-generated
 * music. A shelf left with nothing goes too, rather than as an empty row.
 */
fun List<HomeShelf>.withoutAiChannels(list: AiChannelList): List<HomeShelf> {
    if (list.isEmpty()) return this
    return mapNotNull { shelf ->
        if (shelf.items.none { it.isByChannelOn(list) }) return@mapNotNull shelf
        val items = shelf.items.filterNot { it.isByChannelOn(list) }
        if (items.isEmpty()) null else shelf.copy(items = items)
    }
}

/** Songs without the ones by channels on [list]. */
fun List<Song>.withoutAiChannelSongs(list: AiChannelList): List<Song> =
    if (list.isEmpty()) this else filterNot { it.isByChannelOn(list) }

/** Search rows without songs, albums, artists and playlists by channels on [list]. */
fun List<SearchResult>.withoutAiChannelResults(list: AiChannelList): List<SearchResult> {
    if (list.isEmpty()) return this
    return filterNot { row ->
        when (row) {
            is SearchResult.TopTrack -> row.song.isByChannelOn(list)
            is SearchResult.Track -> row.song.isByChannelOn(list)
            is SearchResult.Browse -> row.item.isByChannelOn(list)
        }
    }
}
