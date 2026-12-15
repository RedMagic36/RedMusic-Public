package com.music.bitchord.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

/**
 * A word of the listener's own for sorting playlists: "Workout", "Sunday
 * morning", "For the car". (As in ArchiveTune, github.com/rukamori/ArchiveTune,
 * GPL-3.0.)
 *
 * [id] stays put for as long as the tag lives, so renaming one keeps it on
 * every playlist that has it.
 */
@Serializable
data class PlaylistTag(val id: String, val name: String)

/**
 * Every tag, in the order the Library shows them, and which playlists have
 * which. Kept on this device; nothing about it is sent to YouTube.
 *
 * Playlists are named by browse id, without YouTube's "VL" in front: a card in
 * the Library says "VLPL…" where a playlist reached some other way can say
 * "PL…", and both are the same playlist.
 *
 * A value: each change returns a new one, which the settings write back whole.
 * A change that makes no sense (a blank name, a name already taken, a tag that
 * isn't there) returns this one unchanged.
 */
@Serializable
data class PlaylistTags(
    val tags: List<PlaylistTag> = emptyList(),
    /** Playlist (as [playlistKey]) to the ids of its tags, never empty. */
    val assigned: Map<String, List<String>> = emptyMap(),
) {

    /** [playlistId]'s tags, in the Library's order. */
    fun tagsOf(playlistId: String): List<PlaylistTag> {
        val ids = assigned[playlistKey(playlistId)] ?: return emptyList()
        return tags.filter { it.id in ids }
    }

    /** Whether [playlistId] has the tag [tagId]. */
    fun has(playlistId: String, tagId: String): Boolean =
        assigned[playlistKey(playlistId)]?.contains(tagId) == true

    /** The tag called [name], whatever its case and spacing, if there is one. */
    fun named(name: String): PlaylistTag? {
        val wanted = tidyName(name).lowercase()
        return tags.firstOrNull { it.name.lowercase() == wanted }
    }

    /**
     * A new tag called [name], last in the order, and on [playlistId] when one
     * is given. Where a tag of that name is already there, only [playlistId]
     * gets it: typing a tag's name again means that tag.
     */
    fun added(name: String, playlistId: String? = null, id: String = newTagId()): PlaylistTags {
        val tidy = tidyName(name)
        if (tidy.isEmpty()) return this
        val existing = named(tidy)
        val tag = existing ?: PlaylistTag(id, tidy)
        val grown = if (existing != null) this else copy(tags = tags + tag)
        return if (playlistId == null) grown else grown.given(playlistId, tag.id)
    }

    /** [tagId] called [name] from now on, unless another tag already is. */
    fun renamed(tagId: String, name: String): PlaylistTags {
        val tidy = tidyName(name)
        if (tidy.isEmpty() || tags.none { it.id == tagId }) return this
        val clash = named(tidy)
        if (clash != null && clash.id != tagId) return this
        return copy(tags = tags.map { if (it.id == tagId) it.copy(name = tidy) else it })
    }

    /** Without [tagId], which comes off every playlist that had it. */
    fun deleted(tagId: String): PlaylistTags {
        if (tags.none { it.id == tagId }) return this
        return PlaylistTags(
            tags = tags.filterNot { it.id == tagId },
            assigned = assigned.mapValues { (_, ids) -> ids - tagId }.filterValues { it.isNotEmpty() },
        )
    }

    /** [tagId] moved to [toIndex] in the order, kept within the list's ends. */
    fun moved(tagId: String, toIndex: Int): PlaylistTags {
        val from = tags.indexOfFirst { it.id == tagId }
        if (from < 0) return this
        val to = toIndex.coerceIn(0, tags.lastIndex)
        if (to == from) return this
        val order = tags.toMutableList()
        order.add(to, order.removeAt(from))
        return copy(tags = order)
    }

    /** [playlistId] with [tagId] if it didn't have it, without it if it did. */
    fun toggled(playlistId: String, tagId: String): PlaylistTags = when {
        tags.none { it.id == tagId } -> this
        has(playlistId, tagId) -> {
            val key = playlistKey(playlistId)
            val left = assigned.getValue(key) - tagId
            copy(assigned = if (left.isEmpty()) assigned - key else assigned + (key to left))
        }
        else -> given(playlistId, tagId)
    }

    /** The playlists in this shelf with [tagId], or the whole shelf when [tagId] is null. */
    fun tagged(shelf: HomeShelf, tagId: String?): HomeShelf =
        if (tagId == null) {
            shelf
        } else {
            shelf.copy(items = shelf.items.filter { item -> item.browseId?.let { has(it, tagId) } == true })
        }

    /** As written to the settings. */
    fun encode(): String = json.encodeToString(serializer(), this)

    private fun given(playlistId: String, tagId: String): PlaylistTags {
        val key = playlistKey(playlistId)
        if (key.isEmpty()) return this
        val now = assigned[key].orEmpty()
        return if (tagId in now) this else copy(assigned = assigned + (key to now + tagId))
    }

    private fun newTagId(): String {
        val taken = tags.mapTo(HashSet()) { it.id }
        while (true) {
            val id = buildString {
                append('t')
                repeat(8) { append(ID_CHARS[Random.nextInt(ID_CHARS.length)]) }
            }
            if (id !in taken) return id
        }
    }

    companion object {
        val EMPTY = PlaylistTags()

        /** Long enough for "Sunday morning coffee", short enough for a chip. */
        const val MAX_NAME_LENGTH = 32

        private const val ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"

        private val json = Json { ignoreUnknownKeys = true }

        private val SPACES = Regex("\\s+")

        /**
         * What [encode] wrote, read back. Anything unreadable is no tags at all
         * rather than an error, and a tag without a name, a second tag of the
         * same name, or a playlist's link to a tag that is gone is dropped.
         */
        fun decode(text: String?): PlaylistTags {
            if (text.isNullOrBlank()) return EMPTY
            val raw = runCatching { json.decodeFromString(serializer(), text) }.getOrNull() ?: return EMPTY
            val ids = HashSet<String>()
            val names = HashSet<String>()
            val tags = raw.tags.mapNotNull { tag ->
                val name = tidyName(tag.name)
                val keep = tag.id.isNotBlank() && name.isNotEmpty() &&
                    tag.id !in ids && name.lowercase() !in names
                if (!keep) return@mapNotNull null
                ids += tag.id
                names += name.lowercase()
                tag.copy(name = name)
            }
            val assigned = LinkedHashMap<String, List<String>>()
            for ((playlist, tagIds) in raw.assigned) {
                val key = playlistKey(playlist)
                val known = tagIds.filter { it in ids }
                if (key.isEmpty() || known.isEmpty()) continue
                assigned[key] = (assigned[key].orEmpty() + known).distinct()
            }
            return PlaylistTags(tags, assigned)
        }

        /** [name] trimmed, its runs of spaces made one, and cut to [MAX_NAME_LENGTH]. */
        fun tidyName(name: String): String {
            val tidy = name.trim().replace(SPACES, " ")
            if (tidy.length <= MAX_NAME_LENGTH) return tidy
            // Never through the middle of a character that takes two chars.
            val end = if (tidy[MAX_NAME_LENGTH - 1].isHighSurrogate()) MAX_NAME_LENGTH - 1 else MAX_NAME_LENGTH
            return tidy.substring(0, end).trimEnd()
        }

        /** A playlist's browse id as tags know it: without YouTube's "VL". */
        fun playlistKey(playlistId: String): String = playlistId.trim().removePrefix("VL")
    }
}
