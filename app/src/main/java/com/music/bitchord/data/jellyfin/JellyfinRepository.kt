package com.music.bitchord.data.jellyfin

import com.music.bitchord.BuildConfig
import com.music.bitchord.data.mediaserver.JellyfinAuth
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Jellyfin library as [Song] rows, shaped like every other library in the app
 * so the same Songs / Artists / Albums view can draw it.
 *
 * Holds no state of its own: the login and the session live in [AppSettings],
 * and every load lists the server again, like the WebDAV and SMB libraries.
 */
object JellyfinRepository {

    /** For signing an old session out without making anyone wait for it. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isConfigured(): Boolean =
        JellyfinConfig.isConfigured(AppSettings.jellyfinUrl.value, AppSettings.jellyfinUsername.value)

    suspend fun getSongs(): List<Song> = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext emptyList()
        // Sign in up front when there's no session, so a wrong password reads
        // as the server's own reason rather than as a bare 401 on the listing.
        val token = JellyfinAuth.token
        if (token == null || AppSettings.jellyfinUserId.value.isBlank()) JellyfinAuth.refresh(stale = token)
        JellyfinClient.listSongs(AppSettings.jellyfinUrl.value, AppSettings.jellyfinUserId.value)
    }

    suspend fun testConnection(url: String, username: String, password: String): Result<Unit> =
        JellyfinClient.testConnection(
            url,
            username,
            password,
            AppSettings.jellyfinDeviceId(username.trim()),
            BuildConfig.VERSION_NAME,
        )

    /**
     * Signs in with the saved login and stores the session. Blocking: this is
     * [JellyfinAuth.signIn], which runs on whichever thread found the session
     * missing or refused.
     */
    fun signIn(): String {
        val session = JellyfinClient.authenticate(
            AppSettings.jellyfinUrl.value,
            AppSettings.jellyfinUsername.value,
            AppSettings.jellyfinPassword.value,
            AppSettings.jellyfinDeviceId(),
            BuildConfig.VERSION_NAME,
        )
        AppSettings.setJellyfinSession(session.userId, session.token)
        return session.token
    }

    /** Saves a new login. The session it replaces is signed out, and the next listing signs in. */
    fun save(url: String, username: String, password: String) {
        signOutInBackground()
        AppSettings.setJellyfinServer(url, username, password)
    }

    /** Forgets the server, signing its session out on the way. */
    fun disconnect() {
        signOutInBackground()
        AppSettings.clearJellyfin()
    }

    private fun signOutInBackground() {
        val url = AppSettings.jellyfinUrl.value
        val token = JellyfinAuth.token ?: return
        val deviceId = AppSettings.jellyfinDeviceId()
        background.launch {
            runCatching { JellyfinClient.logout(url, token, deviceId, BuildConfig.VERSION_NAME) }
        }
    }
}
