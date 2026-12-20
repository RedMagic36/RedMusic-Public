package com.music.bitchord.ui.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.music.bitchord.R
import com.music.bitchord.data.spotify.LocalPlaylist
import com.music.bitchord.data.spotify.LocalPlaylistStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/*
 * Playlists in and out as Extended M3U, the file other players read and write.
 * The format itself is LocalPlaylistStore's (exportM3u, parseM3uSongs); this is
 * the share sheet on the way out and the document picker on the way in.
 */

/** What the picker offers: the types an .m3u or .m3u8 turns up as, plain text, and a provider that can't say. */
internal val M3U_MIME_TYPES = arrayOf(
    "audio/x-mpegurl",
    "audio/mpegurl",
    "application/x-mpegurl",
    "application/vnd.apple.mpegurl",
    "text/plain",
    "application/octet-stream",
)

/** Anything bigger isn't a playlist, and isn't worth holding in memory to find that out. */
private const val MAX_M3U_BYTES = 4 * 1024 * 1024

/**
 * Writes [playlist] to an .m3u in the share folder and offers it to the share
 * sheet, where Files is one of the places it can go. False when it couldn't be
 * written.
 */
internal suspend fun shareM3u(context: Context, playlist: LocalPlaylist): Boolean {
    val text = LocalPlaylistStore.exportM3u(playlist.id) ?: return false
    val uri = withContext(Dispatchers.IO) {
        runCatching {
            // cache/shared is the one folder the FileProvider hands out (res/xml/file_paths.xml).
            val folder = File(context.cacheDir, "shared").apply { mkdirs() }
            val file = File(folder, "${fileNameFor(playlist.title)}.m3u")
            file.writeText(text)
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    } ?: return false
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "audio/x-mpegurl"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, playlist.title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, playlist.title))
    return true
}

/**
 * Reads the .m3u at [uri] into a new playlist on this device, named by its own
 * #PLAYLIST line, else by the file's name. Null when it can't be read or holds
 * no tracks.
 */
internal suspend fun importM3u(context: Context, uri: Uri): LocalPlaylist? = withContext(Dispatchers.IO) {
    runCatching {
        val text = readCapped(context, uri) ?: return@runCatching null
        if (LocalPlaylistStore.parseM3uSongs(text).isEmpty()) return@runCatching null
        val title = text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("#PLAYLIST:") }
            ?.removePrefix("#PLAYLIST:")?.trim()?.takeIf { it.isNotEmpty() }
            ?: displayName(context, uri)?.substringBeforeLast('.')?.trim()?.takeIf { it.isNotEmpty() }
            ?: context.getString(R.string.m3u_import_default_title)
        LocalPlaylistStore.importM3u(title, text)
    }.getOrNull()
}

private fun readCapped(context: Context, uri: Uri): String? =
    context.contentResolver.openInputStream(uri)?.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > MAX_M3U_BYTES) return null
            out.write(buffer, 0, read)
        }
        // .m3u8 is UTF-8 by definition, and so is every .m3u a current player writes.
        String(out.toByteArray(), Charsets.UTF_8).removePrefix("\uFEFF")
    }

private fun displayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()

/** A playlist's title as a file name: no path separators or characters a file system refuses. */
private fun fileNameFor(title: String): String =
    title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().take(80).ifEmpty { "playlist" }
