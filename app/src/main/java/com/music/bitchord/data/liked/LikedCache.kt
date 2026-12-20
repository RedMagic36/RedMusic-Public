/*
 * Adapted from Auris (https://github.com/OreoMuncher45/Auris),
 * app/src/main/java/com/music/bitchord/data/liked/LikedCache.kt.
 * GNU GPL v3, like this project.
 */
package com.music.bitchord.data.liked

import android.content.Context
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Liked Music as it last stood, kept on disk between launches.
 *
 * A long Liked list is many pages of continuations, a minute of them for a
 * library in the thousands, and opening it used to wait on the network for
 * the first. The saved copy is drawn at once instead, and the fresh listing
 * replaces it when it lands. It also seeds the hearts at launch, so a liked
 * track deep in the list reads as liked before the background walk gets to
 * it.
 *
 * Plain metadata rows only: no audio and no file paths. Whether a row is
 * downloaded is still answered by [com.music.bitchord.download.Downloads]
 * when it plays, so a file deleted since can never come back from here.
 *
 * Kept per listener, as [com.music.bitchord.data.HomeFeedCache] is: the
 * owner is stored only as a hash, and a copy saved for one account is never
 * drawn for another.
 *
 * Every call reads or writes a file, so each one moves to [Dispatchers.IO]
 * and they take turns on [mutex]: a like and the end of a walk can land
 * together, and each of them is a read, a change and a write.
 */
object LikedCache {

    /** Hard ceiling: 5,000 rows is about 1MB of text, plenty for any library. */
    const val MAX_ROWS = 5000

    private const val FILE_NAME = "bitchord_liked.txt"

    private val mutex = Mutex()

    @Volatile
    private var file: File? = null

    fun init(context: Context) = init(context.filesDir)

    /** The folder the copy lives in. Split out so tests can hand it a temporary one. */
    internal fun init(dir: File) {
        file = File(dir, FILE_NAME)
    }

    /** The saved rows for [listener], or null when there are none to show. */
    suspend fun read(listener: String?): List<Song>? {
        if (listener.isNullOrBlank()) return null
        return locked { load(listener)?.takeIf { it.isNotEmpty() } }
    }

    /** Full replace: the end of a fetch or a walk that read the whole collection. */
    suspend fun write(listener: String?, songs: List<Song>) {
        if (listener.isNullOrBlank()) return
        locked { save(listener, songs) }
    }

    /** Fresh likes land on top without a refetch. Rows already saved keep their place. */
    suspend fun mergeTop(listener: String?, rows: List<Song>) {
        if (listener.isNullOrBlank() || rows.isEmpty()) return
        locked {
            val current = load(listener)
            save(listener, if (current == null) rows else mergeLikedTop(current, rows))
        }
    }

    /** An unlike leaves at once, here as on screen. */
    suspend fun drop(listener: String?, videoId: String) {
        if (listener.isNullOrBlank() || videoId.isBlank()) return
        locked {
            val current = load(listener) ?: return@locked
            if (current.none { it.videoId == videoId }) return@locked
            save(listener, current.filterNot { it.videoId == videoId })
        }
    }

    private suspend fun <T> locked(block: () -> T): T =
        withContext(Dispatchers.IO) { mutex.withLock { block() } }

    /** The rows saved for [listener]: null when the copy is missing, unreadable or someone else's. */
    private fun load(listener: String): List<Song>? {
        val target = file?.takeIf { it.isFile } ?: return null
        return runCatching { decodeLikedFile(target.readText(), listener) }.getOrNull()
    }

    private fun save(listener: String, songs: List<Song>) {
        val target = file ?: return
        runCatching {
            // Written aside and moved into place, so a process that dies
            // halfway through cannot leave half a list for the next launch.
            val temp = File(target.parentFile, "${target.name}.tmp")
            temp.writeText(encodeLikedFile(songs, listener))
            if (!temp.renameTo(target)) {
                target.writeText(temp.readText())
                temp.delete()
            }
        }
    }
}

private const val ROW = "\u001e"
private const val FIELD = "\u001f"

/**
 * New rows from [fresh] on top of [current], in [fresh]'s order. A row
 * already in [current] keeps its place rather than moving up, so a first page
 * read again changes nothing that was already known.
 */
internal fun mergeLikedTop(current: List<Song>, fresh: List<Song>): List<Song> {
    val known = current.mapTo(HashSet()) { it.videoId }
    return (fresh.filter { known.add(it.videoId) } + current).take(LikedCache.MAX_ROWS)
}

/** The whole file: the owner's hash on the first line, the rows after it. */
internal fun encodeLikedFile(songs: List<Song>, listener: String): String =
    ownerKey(listener) + "\n" + encodeLikedRows(songs)

/** Inverse of [encodeLikedFile]: null when the copy belongs to another listener. */
internal fun decodeLikedFile(text: String, listener: String): List<Song>? {
    if (text.substringBefore('\n', missingDelimiterValue = "") != ownerKey(listener)) return null
    return decodeLikedRows(text.substringAfter('\n', missingDelimiterValue = ""))
}

/** The listener, as something that can be compared but not read back. */
private fun ownerKey(listener: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(listener.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/**
 * Liked rows as plain text, split from the file IO so it unit tests on the
 * JVM. Encoding blanks the two control separators out of every field, so
 * splitting on them never misparses.
 */
internal fun encodeLikedRows(songs: List<Song>): String =
    songs.take(LikedCache.MAX_ROWS).joinToString(ROW) { s ->
        listOf(
            s.videoId, s.title, s.artist,
            s.albumName.orEmpty(), s.thumbnailUrl.orEmpty(),
            s.durationText.orEmpty(), if (s.isExplicit == true) "1" else "",
            // So a row drawn from here still opens its artist and its album,
            // and a music video still plays as one, before the fresh list lands.
            s.artistId.orEmpty(), s.albumId.orEmpty(), if (s.isVideo) "1" else "",
        ).joinToString(FIELD) { it.replace(ROW, " ").replace(FIELD, " ") }
    }

/** Inverse of [encodeLikedRows]. Rows without an id are dropped. */
internal fun decodeLikedRows(text: String): List<Song> {
    if (text.isBlank()) return emptyList()
    return text.split(ROW).mapNotNull { row ->
        val f = row.split(FIELD)
        val id = f.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        Song(
            videoId = id,
            title = f.getOrNull(1).orEmpty(),
            artist = f.getOrNull(2).orEmpty(),
            albumName = f.getOrNull(3)?.takeIf { it.isNotBlank() },
            thumbnailUrl = f.getOrNull(4)?.takeIf { it.isNotBlank() },
            durationText = f.getOrNull(5)?.takeIf { it.isNotBlank() },
            isExplicit = if (f.getOrNull(6) == "1") true else null,
            artistId = f.getOrNull(7)?.takeIf { it.isNotBlank() },
            albumId = f.getOrNull(8)?.takeIf { it.isNotBlank() },
            isVideo = f.getOrNull(9) == "1",
        )
    }
}
