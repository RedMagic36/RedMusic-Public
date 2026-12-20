package com.music.bitchord.playback

import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.music.bitchord.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * What the car tells the driver when something it asked for didn't happen: a
 * load that failed, a sign-in it needs, a party only the host controls.
 *
 * Android Auto reads errors off the platform session, which only the media
 * notification's controller reaches, so every message goes to that one.
 *
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord, GNU GPL v3).
 */
@UnstableApi
internal class CarMessages(
    private val context: Context,
    private val scope: CoroutineScope,
    private val session: () -> MediaSession?,
    private val sessionActivity: () -> PendingIntent,
) {
    @Volatile private var lastSignInPromptAt = Long.MIN_VALUE / 2
    @Volatile private var lastPartyLockedAt = Long.MIN_VALUE / 2

    /** A non-fatal error the car shows the driver. */
    fun error(message: String, code: Int = SessionError.ERROR_UNKNOWN, extras: Bundle = Bundle.EMPTY) {
        scope.launch(Dispatchers.Main) {
            val session = session() ?: return@launch
            val controller = session.mediaNotificationControllerInfo ?: return@launch
            session.sendError(controller, SessionError(code, message, extras))
        }
    }

    /**
     * Sign-in as a button the car can show: Android Auto reads error-resolution
     * extras off the platform session, and the button opens Plonker on the phone.
     */
    fun promptSignIn() {
        // Once a minute at most: the car may load several signed-out tabs at once.
        val now = SystemClock.elapsedRealtime()
        if (now - lastSignInPromptAt < SIGN_IN_PROMPT_INTERVAL_MS) return
        lastSignInPromptAt = now
        val extras = Bundle().apply {
            putString(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT, context.getString(R.string.sign_in))
            putParcelable(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT, sessionActivity())
        }
        error(context.getString(R.string.auto_login_title), SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, extras)
    }

    /**
     * "Only the host can control the music": what the phone says, for a refusal at the
     * session's door. At most every few seconds: a held skip or a scrub refuses many times.
     */
    fun partyLocked() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPartyLockedAt < PARTY_LOCKED_INTERVAL_MS) return
        lastPartyLockedAt = now
        error(context.getString(R.string.listen_together_host_only_notice))
    }

    private companion object {
        const val SIGN_IN_PROMPT_INTERVAL_MS = 60_000L
        const val PARTY_LOCKED_INTERVAL_MS = 5_000L
    }
}
