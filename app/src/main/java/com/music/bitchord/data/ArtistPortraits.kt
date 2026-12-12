package com.music.bitchord.data

/**
 * The pictures beside the artists in the "Open artist" picker.
 *
 * [com.music.bitchord.data.model.Song.artists] carries names and channels but
 * no pictures, so the picker asks each artist's own page for its header image
 * the first time that artist is offered. That page is the one the row opens,
 * so the face on the row is the face the page shows.
 *
 * Small and process-wide: an artist seen in one menu is not looked up again in
 * the next. A page that answers without a picture is remembered as such; a page
 * that fails is not, so a later menu can try again.
 *
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord, GNU GPL v3).
 */
object ArtistPortraits {
    private const val CACHE_SIZE = 64

    private val cache = object : LinkedHashMap<String, String?>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>): Boolean =
            size > CACHE_SIZE
    }

    /** The picture already known for [browseId], or null when there is none yet. */
    fun cached(browseId: String): String? = synchronized(cache) { cache[browseId] }

    /**
     * The artist page's own header picture for [browseId], looked up once.
     *
     * Null when the page has none, is already known to have none, or could not
     * be read. The picker draws a placeholder for as long as this is null.
     */
    suspend fun load(browseId: String): String? {
        synchronized(cache) {
            if (cache.containsKey(browseId)) return cache[browseId]
        }
        val page = YtMusicRepository.artistLanding(browseId)
        if (page.isFailure) return null
        val url = page.getOrNull()?.thumbnailUrl
        synchronized(cache) { cache[browseId] = url }
        return url
    }
}
