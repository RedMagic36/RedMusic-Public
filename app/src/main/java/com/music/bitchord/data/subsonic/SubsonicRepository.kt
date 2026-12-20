package com.music.bitchord.data.subsonic

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Subsonic library (Navidrome and company) as [Song] rows, shaped like every
 * other library in the app so the same Songs / Artists / Albums view can
 * draw it.
 *
 * Holds no state of its own: the login lives in [AppSettings], and every load
 * lists the server again, like the WebDAV and SMB libraries.
 */
object SubsonicRepository {

    fun isConfigured(): Boolean =
        SubsonicConfig.isConfigured(AppSettings.subsonicUrl.value, AppSettings.subsonicUsername.value)

    suspend fun getSongs(): List<Song> = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext emptyList()
        SubsonicClient.listSongs(
            SubsonicClient.Login(
                AppSettings.subsonicUrl.value,
                AppSettings.subsonicUsername.value,
                AppSettings.subsonicPassword.value,
                AppSettings.subsonicPlainPassword.value,
            ),
            onPlainPassword = { AppSettings.setSubsonicPlainPassword(true) },
        )
    }

    suspend fun testConnection(url: String, username: String, password: String): Result<Unit> =
        SubsonicClient.testConnection(SubsonicClient.Login(url, username, password))
}
