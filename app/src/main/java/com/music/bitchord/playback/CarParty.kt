package com.music.bitchord.playback

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.R
import com.music.bitchord.data.listentogether.ListenTogether
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Listen together from the car's Now Playing: a button that starts the same party
 * the phone's Listen together starts, then passengers scan its QR under Library,
 * and a button to leave it again.
 *
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord, GNU GPL v3).
 */
@UnstableApi
internal class CarParty(
    private val context: Context,
    private val scope: CoroutineScope,
    private val messages: CarMessages,
    private val refreshButtons: () -> Unit,
) {
    private var startJob: Job? = null
    private var leaveArmedUntil = 0L

    /** A sleeping party server can take a while to answer; the button shows it's on it. */
    val creating: Boolean get() = startJob?.isActive == true

    /** Leave was tapped once and a second tap now leaves. */
    val leaveArmed: Boolean get() = SystemClock.elapsedRealtime() < leaveArmedUntil

    /** Now Playing's "Create a party". Signed in only, as parties are. */
    fun start() {
        if (ListenTogether.state.value.inParty || creating) return
        if (!ListenTogether.canJoin()) {
            messages.promptSignIn()
            return
        }
        startJob = scope.launch {
            try {
                ListenTogether.createParty().onFailure { e ->
                    if ((e as? ListenTogether.PartyException)?.code == "not_signed_in") messages.promptSignIn()
                    else messages.error(context.getString(R.string.auto_unavailable_title))
                }
            } finally {
                startJob = null
                refreshButtons()
            }
        }
        refreshButtons()
    }

    /**
     * Leaving takes two taps a few seconds apart: the car has no way back in (no join,
     * and the QR goes with the party), and the button sits beside Like and Shuffle.
     */
    fun leave() {
        if (!ListenTogether.state.value.inParty) return
        val now = SystemClock.elapsedRealtime()
        if (now < leaveArmedUntil) {
            leaveArmedUntil = 0L
            refreshButtons()
            scope.launch { ListenTogether.leaveParty() }
            return
        }
        leaveArmedUntil = now + LEAVE_CONFIRM_MS
        refreshButtons()
        // The icon swap alone is easy to miss at a glance; the car says it in words too.
        messages.error(context.getString(R.string.auto_party_leave_confirm))
        scope.launch {
            delay(LEAVE_CONFIRM_MS)
            refreshButtons()
        }
    }

    /** A party that ended or began elsewhere must not leave Leave armed for the next one. */
    fun onPartyChanged() {
        leaveArmedUntil = 0L
    }

    private companion object {
        const val LEAVE_CONFIRM_MS = 4_000L
    }
}
