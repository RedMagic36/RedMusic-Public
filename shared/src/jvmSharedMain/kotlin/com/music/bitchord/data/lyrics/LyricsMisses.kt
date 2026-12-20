package com.music.bitchord.data.lyrics

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Songs that no lyrics source had anything for, so a song with no lyrics
 * anywhere isn't searched for again, source by source, every time it plays.
 *
 * A miss stands for [KEPT_MS]: long enough to spare the sources, short enough
 * to pick up lyrics added since. It is kept against the set of sources that
 * was asked, so switching another source on asks again, and lyrics found for
 * the song by any lookup drop it.
 *
 * Kept in [file] between runs, one line a miss; with no file, for this run
 * only. It is a cache: a file that can't be read or written costs a lookup,
 * nothing more.
 *
 * Adapted from Mochy (https://github.com/realidkroo/Mochy-Music, GNU GPL v3).
 */
class LyricsMisses(
    private val file: () -> File?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** When each miss was found, oldest first, by [key]. Read from [file] on first use. */
    private var entries: LinkedHashMap<String, Long>? = null

    /** Whether every one of [sources] came back empty for [videoId] within the last [KEPT_MS]. */
    @Synchronized
    fun stands(videoId: String, sources: Set<LyricsSource>): Boolean {
        val at = loaded()[key(videoId, sources)] ?: return false
        return isFresh(at)
    }

    /** Every one of [sources] came back empty for [videoId], just now. */
    @Synchronized
    fun remember(videoId: String, sources: Set<LyricsSource>) {
        val entries = loaded()
        val key = key(videoId, sources)
        // Out and back in, so the newest miss is last and the cap drops the oldest.
        entries.remove(key)
        entries[key] = now()
        save(entries)
    }

    /** Lyrics were found for [videoId]: no miss for it stands, whichever sources it was kept against. */
    @Synchronized
    fun forget(videoId: String) {
        val entries = loaded()
        if (entries.keys.removeAll { it.substringAfter(SEPARATOR) == videoId }) save(entries)
    }

    private fun isFresh(at: Long): Boolean = now() - at in 0 until KEPT_MS

    private fun loaded(): LinkedHashMap<String, Long> = entries ?: read().also { entries = it }

    private fun read(): LinkedHashMap<String, Long> {
        val read = LinkedHashMap<String, Long>()
        runCatching {
            file()?.takeIf { it.isFile }?.forEachLine { line ->
                val parts = line.split(SEPARATOR, limit = 3)
                val at = parts.getOrNull(0)?.toLongOrNull() ?: return@forEachLine
                val sources = parts.getOrNull(1) ?: return@forEachLine
                val videoId = parts.getOrNull(2)?.takeIf { it.isNotEmpty() } ?: return@forEachLine
                read[sources + SEPARATOR + videoId] = at
            }
        }
        return read
    }

    /** Drops what has lapsed and what is over [MAX_ENTRIES], then writes the rest out. */
    private fun save(entries: LinkedHashMap<String, Long>) {
        entries.values.removeAll { !isFresh(it) }
        val over = entries.size - MAX_ENTRIES
        if (over > 0) entries.keys.take(over).forEach(entries::remove)
        val file = file() ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.bufferedWriter().use { out ->
                entries.forEach { (key, at) ->
                    out.write(at.toString())
                    out.write(SEPARATOR)
                    out.write(key)
                    out.write("\n")
                }
            }
            moveInto(temporary, file)
        }
    }

    /** Not `File.renameTo`, which fails on Windows when the destination exists. */
    private fun moveInto(temporary: File, file: File) {
        try {
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        /** How long a miss stands: a week. */
        const val KEPT_MS = 7L * 24 * 60 * 60 * 1000

        /** The file's name in the directory the app gives it. */
        const val FILE_NAME = "lyrics_misses_v1"

        /** Enough for a large library's worth of songs without lyrics; the oldest go first. */
        private const val MAX_ENTRIES = 5_000

        /** Between the fields of a line; a video id or a file's address never holds one. */
        private const val SEPARATOR = "\t"

        /** The sources by name, sorted, so the same set reads the same whatever order it came in. */
        private fun key(videoId: String, sources: Set<LyricsSource>): String =
            sources.map { it.name }.sorted().joinToString(",") + SEPARATOR + videoId
    }
}
