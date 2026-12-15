package com.music.bitchord.playback

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands as Media3SessionCommands
import com.music.bitchord.R
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.Song

/** The custom commands the session accepts, beyond Media3's own. */
@UnstableApi
object SessionCommands {
    val startBoundedContext = SessionCommand(ACTION_START_BOUNDED_CONTEXT, Bundle.EMPTY)
    val clearBoundedContext = SessionCommand(ACTION_CLEAR_BOUNDED_CONTEXT, Bundle.EMPTY)
    val favorite = SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY)
    val autoplay = SessionCommand(ACTION_TOGGLE_AUTOPLAY, Bundle.EMPTY)
    val shuffle = SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY)
    val startStation = SessionCommand(ACTION_START_STATION, Bundle.EMPTY)
    val partyStart = SessionCommand(ACTION_PARTY_START, Bundle.EMPTY)
    val partyLeave = SessionCommand(ACTION_PARTY_LEAVE, Bundle.EMPTY)
    val revertToOriginal = SessionCommand(ACTION_REVERT_TO_ORIGINAL, Bundle.EMPTY)
    val swapToVersion = SessionCommand(ACTION_SWAP_TO_VERSION, Bundle.EMPTY)
    val beginRadioQueue = SessionCommand(ACTION_BEGIN_RADIO_QUEUE, Bundle.EMPTY)
    val commitRadioQueue = SessionCommand(ACTION_COMMIT_RADIO_QUEUE, Bundle.EMPTY)
    val upgradeQuality = SessionCommand(ACTION_UPGRADE_QUALITY, Bundle.EMPTY)
    val swapVersion = SessionCommand(ACTION_SWAP_VERSION, Bundle.EMPTY)
    val queueDrag = SessionCommand(ACTION_QUEUE_DRAG, Bundle.EMPTY)
    val queueReplayHistory = SessionCommand(ACTION_QUEUE_REPLAY_HISTORY, Bundle.EMPTY)
    val queueRemoveRows = SessionCommand(ACTION_QUEUE_REMOVE_ROWS, Bundle.EMPTY)
    val queueUndoRemove = SessionCommand(ACTION_QUEUE_UNDO_REMOVE, Bundle.EMPTY)
    val dismissPlayback = SessionCommand(ACTION_DISMISS_PLAYBACK, Bundle.EMPTY)

    /** Media3's default session and library commands, plus every one of ours. */
    fun available(): Media3SessionCommands =
        MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
            .buildUpon()
            .add(favorite)
            .add(startBoundedContext)
            .add(clearBoundedContext)
            .add(autoplay)
            .add(shuffle)
            .add(startStation)
            .add(partyStart)
            .add(partyLeave)
            .add(revertToOriginal)
            .add(swapToVersion)
            .add(beginRadioQueue)
            .add(commitRadioQueue)
            .add(upgradeQuality)
            .add(swapVersion)
            .add(queueDrag)
            .add(queueReplayHistory)
            .add(queueRemoveRows)
            .add(queueUndoRemove)
            .add(dismissPlayback)
            .build()
}

/** Whether a station can be started off [this]: a catalogue track, not a file on the device. */
internal fun Song.canStartStation(): Boolean =
    videoId.isNotBlank() &&
        !videoId.startsWith("content://") &&
        !videoId.startsWith("file://")

/** The car's Listen together button, as it shows now. */
enum class CarPartyButton {
    /** Create a party. */
    START,

    /** Creating one; a sleeping party server can take a while to answer. */
    CREATING,

    /** Leave the party. */
    LEAVE,

    /** Tapped once: a second tap leaves. */
    CONFIRM_LEAVE,
}

/**
 * What the transport surfaces show beside play, pause and skip.
 *
 * @property favorite null when the track can't be liked from here; otherwise whether it is.
 * @property station Radio, in the car.
 * @property party the car's Listen together button; null when there's none to offer.
 */
data class ButtonPlan(
    val favorite: Boolean?,
    val shuffleOn: Boolean,
    val station: Boolean,
    val party: CarPartyButton?,
)

/** The pure half of [SessionButtons]: which buttons, in which state. */
object SessionButtonRules {
    fun plan(
        song: Song?,
        canLike: Boolean,
        liked: Boolean,
        shuffleOn: Boolean,
        inParty: Boolean = false,
        canStartParty: Boolean = false,
        partyStarting: Boolean = false,
        leaveArmed: Boolean = false,
    ): ButtonPlan = ButtonPlan(
        favorite = if (canLike) liked else null,
        shuffleOn = shuffleOn,
        // In a party the queue is shared: Radio acts on this player alone,
        // behind PartySync's back, so it's left out there.
        station = !inParty && song?.canStartStation() == true,
        party = when {
            inParty -> if (leaveArmed) CarPartyButton.CONFIRM_LEAVE else CarPartyButton.LEAVE
            canStartParty -> if (partyStarting) CarPartyButton.CREATING else CarPartyButton.START
            else -> null
        },
    )
}

/**
 * The secondary buttons on every transport surface: Favorite and Shuffle on
 * the phone's notification and lock screen, and in a car Radio and Listen
 * together too.
 *
 * The phone's media panel, Android Auto and a car's own media centre all
 * read the platform session's custom actions, and Media3 has one slot for
 * those that both the broadcast list and the notification controller's
 * override write into: whichever lands last wins. So both get the same
 * list, the car's while the phone is in one ([inCar]). A broadcast that
 * always carried the car buttons put Start radio and Revert on the phone's
 * panel and made its buttons flicker between two and four, depending on
 * which write a playback update caught.
 *
 * Revert to original stays on the phone's player: on a wide car screen every
 * button shows as an unlabelled icon, and a bare ↻ reads as repeat to a driver.
 *
 * Every button goes out as a media button preference pinned to the overflow,
 * not as a custom layout. A custom layout lets its first
 * button stand in for Next whenever there is no next track (one song queued
 * and AutoPlay still fetching more, say), which put Like where Next belongs
 * on the lock screen and the notification. Pinned to the overflow, Media3
 * reserves the previous and next slots for skipping instead, and Next comes
 * back as soon as there is something to skip to. Media3 still leaves the next
 * slot open on the stock media controls of a few makers (Google, Motorola,
 * vivo, Sony, Nothing), whose seek bar doesn't stretch over an empty slot.
 */
@UnstableApi
internal class SessionButtons(
    private val context: Context,
    private val session: () -> MediaSession?,
    private val currentItem: () -> MediaItem?,
    private val canLike: (MediaItem?) -> Boolean,
    private val isLiked: (MediaItem?) -> Boolean,
    /** Whether the phone is in a car; see [CarConnection]. */
    private val inCar: () -> Boolean,
    /** The car's Listen together button's state; see [CarParty]. */
    private val party: CarParty,
    private val shuffleOn: () -> Boolean = { QueueShuffle.enabled.value },
) {
    /** What [refresh] last published, and to which session and notification controller. */
    private var publishedButtons: List<CommandButton>? = null
    private var publishedSession: MediaSession? = null
    private var publishedController: MediaSession.ControllerInfo? = null

    /** Pushes the current button state to every surface. */
    fun refresh() {
        val session = session() ?: return
        val plan = plan()
        val buttons = if (inCar()) carButtons(plan) else notificationButtons(plan, forCar = false)
        // Media3 republishes the platform playback state on every call, changed or not, and
        // Android Auto redraws its queue from the top on each one. This runs on every timeline
        // change and like-state lookup, several times around a song change, so a driver who
        // had scrolled the queue was thrown back up again.
        val controller = session.mediaNotificationControllerInfo
        if (buttons == publishedButtons && session === publishedSession && controller === publishedController) return
        publishedButtons = buttons
        publishedSession = session
        publishedController = controller
        session.setMediaButtonPreferences(buttons)
        // The broadcast reaches the notification controller and the platform
        // session too, but only this per-controller call republishes the
        // platform playback state straight away.
        controller?.let { session.setMediaButtonPreferences(it, buttons) }
    }

    private fun plan(): ButtonPlan {
        val item = currentItem()
        val party = ListenTogether.state.value
        return SessionButtonRules.plan(
            song = item?.toSong(),
            canLike = canLike(item),
            liked = isLiked(item),
            shuffleOn = shuffleOn(),
            inParty = party.inParty,
            // SharePlay's place in the car: start a party from Now Playing, then
            // passengers scan its QR under Library > Listen together.
            canStartParty = ListenTogether.hasServer && ListenTogether.canJoin(),
            partyStarting = this.party.creating,
            leaveArmed = this.party.leaveArmed,
        )
    }

    /** Favorite and Shuffle: the only actions shown on the phone notification. */
    private fun notificationButtons(plan: ButtonPlan, forCar: Boolean): List<CommandButton> {
        // The icon constant tells controllers like Android Auto what the button
        // means; the custom drawable renders the Opaline/Apple SF heart icon
        // on the notification itself.
        val favorite = plan.favorite?.let { liked ->
            CommandButton.Builder(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                .setCustomIconResId(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart)
                .setSessionCommand(SessionCommands.favorite)
                .setDisplayName(context.getString(if (liked) R.string.remove_from_liked else R.string.like))
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build()
        }
        val shuffle = CommandButton.Builder(
            if (plan.shuffleOn) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF,
        )
            .apply {
                // Android Auto dims only disabled buttons, so in the car "off" is the plain
                // strands and "on" gains a dot, as other car media apps mark a toggle.
                if (forCar) setCustomIconResId(if (plan.shuffleOn) R.drawable.ic_auto_shuffle_on else R.drawable.ic_auto_shuffle_off)
            }
            .setSessionCommand(SessionCommands.shuffle)
            .setDisplayName(context.getString(if (plan.shuffleOn) R.string.shuffle_off else R.string.shuffle_on))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        return listOfNotNull(favorite, shuffle)
    }

    /** Adds Radio and Listen together for Android Auto. */
    private fun carButtons(plan: ButtonPlan): List<CommandButton> {
        val station = if (!plan.station) null else CommandButton.Builder(CommandButton.ICON_RADIO)
            .setSessionCommand(SessionCommands.startStation)
            .setDisplayName(context.getString(R.string.start_radio))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        val party = plan.party?.let { state ->
            val leaving = state == CarPartyButton.LEAVE || state == CarPartyButton.CONFIRM_LEAVE
            CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setCustomIconResId(
                    when (state) {
                        CarPartyButton.START -> R.drawable.ic_auto_party_start
                        CarPartyButton.CREATING -> R.drawable.ic_auto_party_creating
                        CarPartyButton.LEAVE -> R.drawable.ic_auto_party_leave
                        CarPartyButton.CONFIRM_LEAVE -> R.drawable.ic_auto_party_leave_confirm
                    },
                )
                .setSessionCommand(if (leaving) SessionCommands.partyLeave else SessionCommands.partyStart)
                .setDisplayName(
                    context.getString(
                        when (state) {
                            CarPartyButton.START -> R.string.listen_together_create
                            CarPartyButton.CREATING -> R.string.listen_together_creating
                            CarPartyButton.LEAVE -> R.string.listen_together_leave
                            CarPartyButton.CONFIRM_LEAVE -> R.string.auto_party_leave_confirm
                        },
                    ),
                )
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build()
        }
        return notificationButtons(plan, forCar = true) + listOfNotNull(station, party)
    }
}
