package com.music.bitchord.data.settings

import com.music.bitchord.data.webdav.update
import com.music.bitchord.ui.components.VideoThumbnails
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import com.music.bitchord.BuildConfig
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.scrobbling.ScrobbleRetry
import com.music.bitchord.data.canvas.SpotifyToken
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.model.PlaylistTags
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.playback.EqLayout
import com.music.bitchord.playback.EqualizerPreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import com.music.bitchord.playback.SingMethod


/**
 * Whether a stream started under this ceiling may be served by [kind].
 *
 * Asked per stream rather than written into
 * [SourceConfig.enabled][com.music.bitchord.data.sources.SourceConfig.enabled],
 * which is what this used to do — an `applyQualityPreset` call flipped the
 * module and JioSaavn switches the moment a rung was picked. Two things
 * were wrong with that and both were reported together: picking a rung for
 * *mobile data* turned the sources off while sitting on Wi-Fi, and nothing
 * turned them back on when the connection changed, so a Wi-Fi ceiling of
 * Lossless still had no lossless source to reach. A ceiling is a property
 * of the connection in force; the switches on the Sources screen are the
 * user's standing choice. Storing the first in the second lost the second.
 *
 * [SourceKind.YOUTUBE] is permitted on every rung: it is what [maxKbps]
 * caps, and it is the only source that can answer at all when the ones
 * above it are skipped.
 */
fun AudioQuality.permits(kind: SourceKind): Boolean = when (this) {
    AudioQuality.LOSSLESS -> true
    // No lossless answer is wanted here, and a source that can serve one is
    // the slow half of the list: an addon fronting several catalogues walks
    // all of them before it answers, which is seconds spent to land on a
    // transcode JioSaavn already has at 320.
    AudioQuality.HIGH -> !kind.canServeLossless
    AudioQuality.MEDIUM, AudioQuality.LOW -> kind == SourceKind.YOUTUBE
}

/**
 * PCM format requested from Media3's AudioTrack sink.
 *
 * FLOAT_32 is not a cosmetic "hi-res" switch: it makes Media3 convert
 * high-resolution integer PCM to IEEE-754 float and configure AudioTrack for
 * PCM_FLOAT. Android may still route/resample it according to the selected
 * output device, which is why the player exposes the negotiated format.
 */
enum class OutputPcmMode(val label: String) {
    PCM_16("16-bit PCM"),
    FLOAT_32("32-bit float"),
}

/**
 * Which exclusive output, if any, a track is sent to unchanged. Declared in
 * the order the settings picker lists them; persisted by name, so the order
 * can change freely.
 *
 * Bit-perfect output bypasses the equalizer, loudness normalization,
 * crossfade, Automix, playback speed and software volume: any of them would
 * change the samples. Volume belongs to the DAC.
 *
 * See [com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput].
 */
enum class BitPerfectMode {
    OFF,

    /**
     * BitChord's own USB Audio Class driver on libusb: any Android version,
     * volume set on the DAC itself. Requires USB permission.
     */
    USB_DIRECT,

    /** An AAudio exclusive stream to a built-in DAC, for digital audio players. */
    DAP_EXCLUSIVE,

    /** Android 14's bit-perfect mixer for a USB DAC. */
    USB_ANDROID,
}

/**
 * What to keep when a track is saved to the device.
 *
 * Deliberately not [AudioQuality]. That enum budgets a *stream*, and is priced
 * per hour because the same bytes are spent again on every replay. A download is
 * the opposite trade — paid for once, kept, played from disk forever after — so
 * the figure that decides it is what one track costs, and the rung worth
 * defaulting to is the top one rather than the cheap one.
 *
 * The rungs themselves differ too. On the YouTube fallback path a download is
 * Opus-in-WebM (see
 * [StreamResolver.resolveForDownload][com.music.bitchord.data.innertube.StreamResolver.resolveForDownload]),
 * while configured sources can supply their own AAC or lossless copy. And
 * [LOSSLESS] has no streaming counterpart at all: it is the only rung that lets
 * a configured source's bit-exact file end up as a file on disk.
 */
enum class DownloadQuality(
    /** Ceiling for the YouTube Opus ladder. [Int.MAX_VALUE] means "whichever rung is best". */
    val maxKbps: Int,
    val label: String,
    val detail: String,
    /** Roughly what one four-minute track costs at this rung, sans unit context. */
    val perTrack: String,
    /** Whether a source's bit-exact file is worth keeping, or a transcode will do. */
    val keepsLossless: Boolean,
) {
    STANDARD(128, "Standard", "~128 kbps Opus · fits more on the device", "~4 MB", false),
    HIGH(Int.MAX_VALUE, "High", "Best audio on offer; source quality first", "~8 MB", false),
    LOSSLESS(
        Int.MAX_VALUE,
        "Lossless",
        "Bit-exact if a source has it, best Opus if not",
        "~35 MB",
        true,
    ),
}

enum class ThemeMode(val label: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark")
}


/**
 * Which of the equaliser's two tabs is driving the sound.
 *
 * One at a time rather than both at once: they are two ways of describing the
 * same curve, and summing them would mean a tone pad sitting at dead centre
 * still quietly altering whatever the sliders said.
 */
enum class EqualizerMode {
    /** The tone pad: tilt, contour, and how wide each is. */
    DYNAMIC,

    /** Seven sliders and a preset list. */
    MANUAL,
}

/** Stable persisted ordering for each on-device music library. */
enum class LocalMusicSort {
    TITLE_ASC,
    TITLE_DESC,
    DATE_ADDED,
    DATE_MODIFIED,
}

/**
 * Ordering for the track list on an album or playlist page — the same idea as
 * the Downloads folder's sort, with a date option for the one thing a
 * catalogue row can still be dated by: the position it sits at. A playlist's
 * running order is the order songs were added in — YouTube Music appends each
 * addition at the foot — so read backwards it *is* a date order, newest first.
 * DetailScreen.kt holds the sort itself. Persisted app-wide rather than per
 * page: one choice, kept until the user makes another.
 */
enum class SongSort {
    DEFAULT,
    TITLE_ASC,
    TITLE_DESC,
    DATE_ADDED_ASC,
    DATE_ADDED_DESC,
}

/**
 * App settings, backed by SharedPreferences and exposed as flows.
 *
 * PlaybackService runs in the same process as the UI, so it observes these
 * same flows and applies changes to the live ExoPlayer instance immediately —
 * no restart, no rebinding.
 */
object AppSettings {

    private lateinit var prefs: SharedPreferences

    /** Only for the Discord, WebDAV and SMB secrets — everything else on here is plain prefs. */
    private lateinit var authStore: AuthStore

    /**
     * Quality ceilings, one per kind of connection — the point of the split is
     * that Wi-Fi can stay on Lossless while mobile data is capped. Both
     * default to Lossless; the mobile plan is the user's to budget, not ours
     * to assume.
     */
    val audioQualityWifi = MutableStateFlow(AudioQuality.LOSSLESS)
    val audioQualityCellular = MutableStateFlow(AudioQuality.LOSSLESS)

    /** Allowed duration difference when replacing a playing stream with one from a source. */
    val upgradeLengthSlackSeconds = MutableStateFlow(DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS)

    /**
     * What a saved file should be, answered on its own terms.
     *
     * Kept apart from the two ceilings above on purpose. Those are about what
     * this minute's connection costs, and a download outlives the minute it was
     * started in — capping a permanent file at whichever network happened to be
     * in hand bakes a temporary decision into a lasting artefact, and the
     * reverse (a High ceiling on Wi-Fi implying 35MB FLACs of everything) is
     * just as wrong in the other direction.
     *
     * Data spend on a download is [wifiOnlyDownloads]' problem, not this
     * setting's, which is what lets this one be purely about the file.
     *
     * Defaults to [DownloadQuality.LOSSLESS] because that is what the download
     * path already did on an uncapped connection, and [migrateDownloadQuality]
     * keeps it that way for the people it didn't.
     */
    val downloadQuality = MutableStateFlow(DownloadQuality.LOSSLESS)

    /**
     * Ask for a quality each time one song is downloaded from its menu, with
     * [downloadQuality] ticked as the suggestion. Albums, playlists and
     * automatic downloads still follow [downloadQuality] alone. Off by default.
     * (Ported from LastWave, github.com/Clash-Projects/LastWave-Native, GPL-3.0.)
     */
    val askDownloadQuality = MutableStateFlow(false)

    /**
     * Refuse to start a download while the connection charges for data.
     *
     * Metered rather than literally-Wi-Fi, the same test [effectiveAudioQuality]
     * makes, because the thing worth protecting is the bill and not the radio: a
     * tethered hotspot is Wi-Fi that costs money, and an unmetered home
     * connection is worth using whether or not it arrives over Wi-Fi.
     *
     * On by default, and that is a deliberate change of behaviour for anyone
     * updating. [downloadQuality] defaulting to Lossless means a tap that used
     * to spend four megabytes of mobile data can now spend thirty-five, and of
     * the two ways to get that wrong — silently overspending a data plan, or
     * refusing with a sentence naming the switch that would allow it — only the
     * second is recoverable by the person it happens to.
     */
    val wifiOnlyDownloads = MutableStateFlow(true)

    /**
     * Keep ordinary downloads in Music/BitChord where other music apps can see
     * them. Off (the default) keeps downloads in this app's private storage.
     * HLS downloads always stay private because they are a playlist package,
     * not one portable audio file.
     */
    val exportDownloads = MutableStateFlow(false)

    /**
     * Check the playlists downloaded whole for newly added songs and download
     * them, in the background. Off by default: it spends data and storage
     * without being asked each time. See [com.music.bitchord.download.PlaylistSync].
     */
    val syncDownloadedPlaylists = MutableStateFlow(false)

    /**
     * Keep every liked song downloaded: the account's Liked Music is fetched
     * whole once, then each new like follows it. Off by default for the same
     * reason as [syncDownloadedPlaylists], which does the work for it — see
     * [com.music.bitchord.download.PlaylistSync].
     */
    val downloadLikedSongs = MutableStateFlow(false)

    /** Whether the active network charges for data. `null` while offline. */
    val meteredConnection = MutableStateFlow<Boolean?>(null)

    // `losslessAudio` used to live here, behind a "Prefer lossless" switch on
    // the Sources screen. It is gone: sources are asked for their best and each
    // degrades on its own terms, so the switch's only real effect was to ask a
    // module for a worse file than it was holding. See
    // [SourceResolver.requestForNow][com.music.bitchord.data.sources.SourceResolver.requestForNow],
    // which now reads [effectiveAudioQuality] and nothing else.

    val crossfadeSeconds = MutableStateFlow(0)

    /**
     * Lets Automix's analyzer decide the transition's timing and length
     * from each track's tempo, energy and structure, replacing the fixed
     * [crossfadeSeconds] window rather than needing it set to anything first
     * — [crossfadeSeconds] only matters here as a fallback while a pair is
     * still being analysed. Off by default: analysis costs a background
     * decode per track.
     *
     * See [com.music.bitchord.playback.smart.TransitionPlanner].
     */
    val smartFadeEnabled = MutableStateFlow(false)

    /** The CPU budget used by Beat This! and vocal analysis for Automix. */
    val automixPerformanceMode = MutableStateFlow(AutomixPerformanceMode.BALANCED)
    val skipSilence = MutableStateFlow(false)
    val pauseOnZeroVolume = MutableStateFlow(false)

    /**
     * Picks a paused song back up when Bluetooth headphones, earbuds or a
     * speaker connect. It never starts anything from nothing: there has to be
     * a song loaded and ready, the way there is after the same device
     * disconnecting paused it.
     */
    val resumeOnBluetooth = MutableStateFlow(false)

    /** Requested PCM representation at the Android AudioTrack boundary. */
    val outputPcmMode = MutableStateFlow(OutputPcmMode.PCM_16)

    /** Prefer an attached USB audio output over the system's normal route. */
    val preferUsbDac = MutableStateFlow(false)

    /** Unprocessed output to a DAC; see [BitPerfectMode]. */
    val bitPerfectMode = MutableStateFlow(BitPerfectMode.OFF)

    /**
     * Lets direct USB play to a DAC with no volume control BitChord can set:
     * full scale, with the DAC's own knob (if any) the only volume. Off unless
     * the listener accepts a second warning.
     */
    val usbAllowFixedVolume = MutableStateFlow(false)

    /**
     * Lets Plonker turn the music down itself on Android's bit-perfect mixer,
     * whose volume is left to the DAC: many phones' USB drivers can't set it,
     * and played at full scale. Below full volume the samples are scaled.
     * Off, volume is Android's alone, for a phone whose driver does set it.
     */
    val bitPerfectSoftVolume = MutableStateFlow(true)

    /**
     * Lets the exclusive output convert a track its DAC can't take as it is, to
     * the DAC's highest format. Off, such a track goes to normal output and no
     * sample on the exclusive path is ever changed.
     */
    val convertForLimitedDac = MutableStateFlow(false)

    /**
     * Level every track to the same loudness, using YouTube's own
     * normalization figure for it — see
     * [com.music.bitchord.playback.PlaybackService.setupLoudnessEnhancer].
     *
     * On by default, which is the one genuinely contentious thing about it.
     * The case for it: a queue drawn from several sources is a queue of
     * several mastering eras, and the gap between a 1980s CD transfer and a
     * modern master is routinely fifteen decibels — loud enough that the
     * listener's own volume control is the wrong tool, because the setting
     * that suits one track hurts at the next. Every streaming service
     * normalizes by default for the same reason.
     *
     * The case against it is that a constant gain is still a multiplication,
     * so this is the first thing in BitChord that is *on* out of the box and
     * alters samples. Rather than hide that, the Audio Pipeline readout names
     * it: its Bit-exact row reports the first stage in the chain that is
     * altering samples, and switching this off is the first thing a listener
     * chasing an untouched signal would do.
     */
    val loudnessNormalization = MutableStateFlow(true)

    /** Skip loudness normalization while the active output is the phone's own speaker. */
    val loudnessOffOnSpeaker = MutableStateFlow(true)

    val singLevel = MutableStateFlow(0f)

    fun setSingLevel(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        singLevel.value = clamped
        if (::prefs.isInitialized) prefs.edit().putFloat(KEY_SING_LEVEL, clamped).apply()
    }

    /**
     * Which vocal remover Sing runs — see [SingMethod].
     *
     * Defaults to the current engine so an existing install changes nothing
     * until the listener picks something else. The other two are not
     * deprecated: each wins on some material, and the choice belongs to
     * whoever is listening.
     */
    val singMethod = MutableStateFlow(SingMethod.VOICE_GATE)

    fun setSingMethod(value: SingMethod) {
        singMethod.value = value
        if (::prefs.isInitialized) prefs.edit().putString(KEY_SING_METHOD, value.name).apply()
    }

    /**
     * Whether a source offering a Dolby Atmos rendition is allowed to serve it.
     *
     * On by default: where the device can decode it, Atmos is the premium
     * rendition the catalogue holds and the one most people are paying a
     * subscription for.
     *
     * Off is a real preference and not just a safety valve. Atmos is E-AC-3,
     * which is *lossy* — a track with an Atmos master is frequently also held
     * as a FLAC, and someone listening on wired headphones may well prefer the
     * bit-exact stereo copy to a spatial mix their output can't render. Turning
     * this off is how they say so; see
     * [ModuleSource.unplayable][com.music.bitchord.data.sources.ModuleSource],
     * which is where the refusal is applied.
     *
     * Independent of whether the device *can* decode it — that question is
     * [DeviceCodecs.playsDolbyAtmos][com.music.bitchord.data.sources.DeviceCodecs],
     * and the two are deliberately not folded together: this one is the
     * listener's answer, is persisted, and must survive being read on a phone
     * that cannot honour it (a restored backup, a swapped device) without
     * quietly rewriting itself.
     */
    val dolbyAtmos = MutableStateFlow(true)

    /**
     * Play a YouTube-queued track straight from an addon ranked above YouTube,
     * rather than starting it on YouTube and swapping up mid-song.
     *
     * Also narrows read-ahead to the next track only, and only once the
     * playing one is within [DirectSourceGate.WINDOW_MS][com.music.bitchord.playback.DirectSourceGate.WINDOW_MS]
     * of its transition — see [DirectSourceGate][com.music.bitchord.playback.DirectSourceGate].
     * Automix analysis is untouched: it keeps reading its own YouTube Opus copy.
     */
    val directSourceStream = MutableStateFlow(false)

    /**
     * Widens stereo output via [com.music.bitchord.playback.SpatialAudioProcessor],
     * a stereo widening + cross-feed effect running inside ExoPlayer's own
     * pipeline. Not true object-based spatial audio — YouTube only ever hands
     * us a stereo stream, so there's no Atmos-style source to render.
     */
    val spatialAudio = MutableStateFlow(false)

    /**
     * The app's own equaliser, master switch.
     *
     * Separate from the system equaliser row beside it, which is still there and
     * still opens the device's panel. The two stack rather than compete — this
     * one runs inside ExoPlayer before the sink, that one hangs off the audio
     * session after it — so someone who prefers their OEM's can leave this off
     * and lose nothing.
     */
    val equalizerEnabled = MutableStateFlow(false)

    /** Which tab is driving it. */
    val equalizerMode = MutableStateFlow(EqualizerMode.DYNAMIC)

    /** Tone pad, horizontal: warm at -5, bright at +5. */
    val equalizerToneX = MutableStateFlow(0)

    /** Tone pad, vertical: scooped at -5, mid-forward at +5. */
    val equalizerToneY = MutableStateFlow(0)

    /** Tone pad bandwidth: Broad when false, Focused when true. */
    val equalizerFocused = MutableStateFlow(false)

    /** Left/right trim, -1 hard left to +1 hard right. Applies to both tabs. */
    val equalizerBalance = MutableStateFlow(0f)

    /** The manual tab's seven gains, in decibels, low to high. */
    val equalizerBands = MutableStateFlow(EqualizerPreset.FLAT.bands)

    /**
     * Which preset the bands currently are, or [EqualizerPreset.CUSTOM].
     *
     * Derived from [equalizerBands] rather than independent of it — see
     * [setEqualizerBands] — so a slider dragged back to where a preset left it
     * makes the row say that preset's name again instead of "Custom" forever.
     */
    val equalizerPreset = MutableStateFlow(EqualizerPreset.FLAT)

    /**
     * The AutoEQ headphone whose correction the bands hold, as
     * [com.music.bitchord.data.autoeq.AutoEq.Model.label], or null. Cleared by
     * anything else that sets the bands — a slider, a preset, an import — since
     * the curve is then no longer that headphone's.
     */
    val equalizerHeadphone = MutableStateFlow<String?>(null)

    /** 8D Audio Settings */
    val eightDEnabled = MutableStateFlow(false)
    val eightDRotationSpeed = MutableStateFlow(0.15f)
    val eightDDepth = MutableStateFlow(0.85f)
    val eightDReverbLevel = MutableStateFlow(0.40f)

    /** Reverb Settings */
    val reverbEnabled = MutableStateFlow(false)
    val reverbMix = MutableStateFlow(0.5f)
    val reverbRoomSize = MutableStateFlow(0.55f)
    val reverbDamping = MutableStateFlow(0.45f)
    val reverbWet = MutableStateFlow(0.6f)
    val reverbDry = MutableStateFlow(1.0f)
    val reverbWidth = MutableStateFlow(1.0f)
    val reverbPreDelayMs = MutableStateFlow(12f)
    val reverbLowCutHz = MutableStateFlow(180f)
    val reverbPresetId = MutableStateFlow("room")

    /** Playback Pitch and Speed Settings */
    val playbackPreservePitch = MutableStateFlow(true)
    val playbackPitchSemitones = MutableStateFlow(0f)

    /** The volume limit (the Sound FX "Volume Limit" card): on or off, and how high. */
    val volumeCurveEnabled = MutableStateFlow(false)
    val volumeCurveLimit = MutableStateFlow(1.0f)

    val playbackSpeed = MutableStateFlow(1.0f)
    /** The app's theme. System, the default, follows the phone's light or dark mode. */
    val themeMode = MutableStateFlow(ThemeMode.SYSTEM)

    /** Keep playing similar music once the queue runs out. */
    val autoplay = MutableStateFlow(true)

    /** Whether the queue is held in shuffled order (Mix button). */
    val shuffleEnabled = MutableStateFlow(false)

    /** Repeat mode for the player — Off, All, or One. */
    val repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)

    /** Put the playing track's codec, bitrate and sample rate on the player. */
    val showNerdStats = MutableStateFlow(false)

    /**
     * The "Best Part" button on the player's artwork, which skips to the part of
     * the song listeners replay most. On unless turned off.
     */
    val showBestPart = MutableStateFlow(true)

    /**
     * Whether Plonker asks GitHub for a newer release each time it starts.
     * Off leaves it to Settings → Software Update's Check for Updates.
     */
    val autoCheckUpdates = MutableStateFlow(true)

    /**
     * The release the user chose Skip This Version for, or "" for none. It
     * stops being announced — no alert at launch, no top-bar icon — but
     * Settings → Software Update still lists it, and any newer release is
     * announced as usual.
     */
    val skippedUpdateVersion = MutableStateFlow("")

    /**
     * The version whose release notes are still to be shown, or "" for none.
     * Set on the first launch after an update, and cleared once the notes have
     * been seen or GitHub has said there are none for that version.
     */
    val pendingWhatsNew = MutableStateFlow("")

    /**
     * While on, plays leave nothing behind: no YouTube Music history entry,
     * no Replay minutes, no Last.fm or ListenBrainz scrobble. What was
     * recorded before stays where it is.
     */
    val pauseListeningHistory = MutableStateFlow(false)

    /** While on, searches (the Addons search too) aren't added to the recent list. */
    val pauseSearchHistory = MutableStateFlow(false)

    /**
     * Marks the app's windows secure: screenshots and screen recordings of it
     * come out black, and the recent apps screen shows its card blank.
     */
    val blockScreenshots = MutableStateFlow(false)

    /** Show the output / Listen Together pill under the player's transport. */
    val showListenTogetherButton = MutableStateFlow(false)

    /** Freezes the main player's mesh gradient instead of letting it drift/crossfade. */
    val reduceAnimation = MutableStateFlow(false)

    /** Bedside mode's Night dim, kept from one night to the next. */
    val bedsideDimmed = MutableStateFlow(false)
    val hapticFeedbackEnabled = MutableStateFlow(true)

    /**
     * Whether the welcome pages (party name, then YouTube sign-in) have been
     * through. Absent rather than true for anyone updating from a build that
     * had no onboarding, so they get it once too — they have no party name yet.
     */
    val onboardingComplete = MutableStateFlow(false)


    /** Requests a sustained high-refresh UI. Off keeps Android's automatic policy. */
    val highPerformanceMode = MutableStateFlow(false)

    /** Preferred UI refresh rate while [highPerformanceMode] is enabled. */
    val performanceRefreshRate = MutableStateFlow(DEFAULT_PERFORMANCE_REFRESH_RATE)

    /** Stop playback when the app is swiped away from the recent apps screen. */
    val stopOnTaskRemoved = MutableStateFlow(true)

    /** Hides the volume slider on the main player, leaving the rest of the layout to reflow. */
    val hideVolumeBar = MutableStateFlow(false)

    /** Hides the device status bar (clock, battery, notifications) while the main player is open. */
    val hideStatusBarInPlayer = MutableStateFlow(false)

    /** Keeps the screen from timing out while the full-screen player is open. */
    val keepScreenOnInPlayer = MutableStateFlow(false)

    /**
     * Where the app's own connections go: "" for straight out, or a proxy such
     * as `socks5://127.0.0.1:1080` or `http://10.0.0.2:8080`. See
     * [com.music.bitchord.data.NetworkProxy], which reads this before anything
     * else connects. Kept to this device, since a proxy on one network is
     * usually nowhere to be found on another.
     */
    val networkProxy = MutableStateFlow("")

    /** Hides the "Playing from" / "Played by" caption at the top of the main player. */
    val hideSongStatus = MutableStateFlow(false)

    /**
     * Keeps the current lyric line off the player while [syncedLyrics] stays
     * on: the lyrics are still fetched, and open in full from the player's
     * lyrics button. (Ported from BitChord, github.com/kushagrasinghx/BitChord,
     * GPL-3.0.)
     */
    val hideLyricsPreview = MutableStateFlow(false)

    /**
     * Draws the Plonker mark on a shared lyrics card; remembered, so someone who
     * takes it off keeps it off. Ported from BitChord (github.com/kushagrasinghx/BitChord, GPL-3.0).
     */
    val lyricsCardLogo = MutableStateFlow(true)

    /**
     * Hands the playing song's synced lyrics to OPPO, OnePlus and realme phones,
     * whose lock-screen player then shows the line being sung where the song's
     * name was. Off until asked for: the full lyrics page those phones open
     * from that player is kept for the apps on OPPO's own list, so the swapped
     * name is all most phones show. See [com.music.bitchord.playback.ColorOsLyrics].
     */
    val colorOsLockScreenLyrics = MutableStateFlow(false)

    val showQueueHistory = MutableStateFlow(false)

    /** Swiping a song row plays it next instead of adding it to the end of the queue. */
    val swipeToPlayNext = MutableStateFlow(false)

    /** Once a song has been suggested or played this session, AutoPlay won't offer it again. */
    val dontRepeatSuggestions = MutableStateFlow(false)

    /**
     * Music videos are replaced by their audio track, from an installed addon
     * when one has it and YouTube Music's own audio version otherwise — see
     * [com.music.bitchord.playback.MusicOnlyPlayback].
     */
    val preferMusicOnly = MutableStateFlow(false)

    /** Home's Recents shelf. */
    val hideRecents = MutableStateFlow(false)

    /**
     * Leaves what YouTube marks explicit out of Home, search, album, playlist
     * and artist pages, and out of what radio and AutoPlay queue up. Downloads,
     * the library and local files are the listener's own and stay as they are.
     */
    val hideExplicit = MutableStateFlow(false)

    /**
     * Leaves songs, albums, artists and playlists by channels on AiSList, a
     * community list of AI music channels, out of Home, Explore, search and
     * what radio and AutoPlay queue up. Pages the listener opens and their own
     * library stay as they are. See [com.music.bitchord.data.AiChannelFilter].
     * (As in ArchiveTune, github.com/rukamori/ArchiveTune, GPL-3.0.)
     */
    val hideAiMusic = MutableStateFlow(false)

    /** With [hideAiMusic], the channels the list marks as likely go too, not only the confirmed ones. */
    val hideLikelyAiMusic = MutableStateFlow(false)

    /** Music videos come off the Home feed, along with any shelf left with nothing else on it. */
    val hideHomeVideos = MutableStateFlow(false)

    /** Home's Top Picks for You shelf. */
    val hideTopPicks = MutableStateFlow(false)

    /** Home's Find Your Mood shelf. Explore's moods are a page the listener opened, so they stay. */
    val hideHomeMoods = MutableStateFlow(false)
    val sponsorBlockEnabled = MutableStateFlow(true)
    val sponsorBlockSkipNonMusic = MutableStateFlow(true)
    val sponsorBlockSkipSponsors = MutableStateFlow(true)
    val sponsorBlockSkipSelfPromo = MutableStateFlow(true)
    val sponsorBlockSkipIntroOutro = MutableStateFlow(true)
    val sponsorBlockShowToast = MutableStateFlow(true)


    /** Music videos are square wherever they show — see [com.music.bitchord.ui.components.VideoThumbnails]. */
    val squareVideoThumbnails = MutableStateFlow(false)

    /** Analyzes audio waveform/envelope to align matching playback moment between versions. */
    val smartVersionAlignment = MutableStateFlow(true)

    /** The listener's Reduce dynamic blur switch, as saved. Draw code reads [reduceDynamicBlur]. */
    val reduceDynamicBlurSetting = MutableStateFlow(false)

    /** Whether the system's Battery Saver is on; kept current by a receiver from [init]. */
    val powerSaveMode = MutableStateFlow(false)

    private val effectiveReduceBlur = MutableStateFlow(false)

    /**
     * Drops haze blur (status bar, mini player, bottom fade, lyrics focus) for a
     * solid-fill look: when the listener asks for it, and while Battery Saver is
     * on — see [dynamicBlurReduced].
     */
    val reduceDynamicBlur: StateFlow<Boolean> = effectiveReduceBlur.asStateFlow()

    /**
     * Draws the player's glyphs and text, and the dark menus' rows, in plain white
     * over what is behind them instead of blending the artwork's colour into them.
     */
    val disableBlendEffects = MutableStateFlow(false)

    /** Real backdrop-sampled glass (blur, lens refraction) on the floating nav bar, Android 12+ only. */
    val liquidGlass = MutableStateFlow(false)
    /**
     * How strong the [liquidGlass] material is,
     * [MIN_LIQUID_GLASS_INTENSITY]..[MAX_LIQUID_GLASS_INTENSITY], multiplied
     * onto the glass engine's blur, refraction and vibrancy where the config
     * is provided. 1 is the engine's own look; the floor is above zero because
     * a zeroed blur and lens is not subtle glass but the flat fill. Lower is cheaper.
     */
    val liquidGlassIntensity = MutableStateFlow(1f)

    fun setLiquidGlassIntensity(value: Float) {
        val clamped = normalizeLiquidGlassIntensity(value)
        liquidGlassIntensity.value = clamped
        if (::prefs.isInitialized) prefs.edit().putFloat(KEY_LIQUID_GLASS_INTENSITY, clamped).apply()
    }

    /**
     * Frosts the glass instead of refracting it, for phones the lens shader is too
     * much for: the bar's rim, shadow, tint and motion all stay. A Liquid Glass
     * option, honoured only while [liquidGlass] is on.
     */
    val glassPerformance = MutableStateFlow(false)

    /**
     * Blurs what scrolls under the status bar and the top controls, easing out
     * just below them, instead of fading it to the page colour. A Liquid Glass
     * option, honoured only while [liquidGlass] is on. Off by default: it costs
     * frames. Reduce dynamic blur overrides it.
     */
    val progressiveBlur = MutableStateFlow(false)

    /** Haptic buzz on liquid-glass interactions (nav, toggles, sliders, menus). */
    val liquidGlassHaptics = MutableStateFlow(true)

    /** Blurs unfocused lyric lines, keeping the active line sharp. */
    val lyricsBlur = MutableStateFlow(true)

    /**
     * Shows the romanization of every lyric sheet that has one, without being
     * asked per song. The player's own Romanize button still turns it off, or a
     * translation on, for the song that is playing.
     */
    val romanizedLyrics = MutableStateFlow(false)

    /** Positive values delay synced lyrics; negative values bring them forward. */
    val lyricsOffsetMs = MutableStateFlow(0)

    /**
     * Which language the lyrics translate button translates *into*.
     *
     * Blank — the default — means "whatever the app is set to", and is stored
     * as blank rather than resolved once: someone who has never touched this
     * has expressed no preference, and switching the app to Spanish should
     * carry their lyrics with it rather than leaving them on the English they
     * happened to be reading the day the setting was written.
     */
    val translationLanguage = MutableStateFlow("")

    /**
     * Who translates lyrics: Google's free web translator, or DeepL, OpenAI,
     * Claude or Gemini on the listener's own key ([translatorKeys]). One of
     * those with no key yet translates with Google until it has one.
     */
    val lyricsTranslator = MutableStateFlow(LyricsTranslation.Provider.GOOGLE)

    /** The API key saved for each translator that takes one. Kept in the encrypted store, never exported. */
    val translatorKeys = MutableStateFlow<Map<LyricsTranslation.Provider, String>>(emptyMap())

    /** The model named for each language-model translator; blank or absent is its default. */
    val translatorModels = MutableStateFlow<Map<LyricsTranslation.Provider, String>>(emptyMap())

    /**
     * Plays a looping video behind the cover art on the player when one is
     * published for the track — Spotify's Canvas, Apple's motion artwork.
     *
     * Costs a video stream on top of the audio one and reaches three
     * services that have nothing to do with playback, so it stays a switch —
     * but it is the better default, and most tracks resolve to no canvas at
     * all. See [CanvasRepository][com.music.bitchord.data.canvas.CanvasRepository].
     */
    val animatedCanvas = MutableStateFlow(true)

    /**
     * Leaves an artist's looping video out of their page and Home's top
     * picks, for their still photo, while [animatedCanvas] goes on playing
     * the clips that come with releases. Off by default.
     */
    val disableArtistVideo = MutableStateFlow(false)

    /**
     * Whether [animatedCanvas] is allowed to actually stream on a metered
     * connection, as distinct from the switch that turns the feature off
     * altogether.
     *
     * Off by default. A canvas clip loops for as long as its track plays,
     * and every loop past the first re-fetches the same few seconds of video
     * — see [CanvasCache][com.music.bitchord.data.canvas.CanvasCache] for why
     * that costs network at all rather than being answered from a buffer —
     * so a few-second clip behind a four-minute track on cellular is not a
     * flat video cost, it is that cost repeated dozens of times per song.
     * That is the shape of the reported 8GB day: still art costs nothing
     * here and stays up regardless of this setting.
     */
    val canvasOverCellular = MutableStateFlow(false)

    /** Automatically collapses the lower controls after Spotify Canvas settles. */
    val spotifyCanvasAutoHide = MutableStateFlow(true)

    /** Tries Spotify before Apple Music and the other animated-art providers. */
    val prioritizeSpotifyCanvas = MutableStateFlow(false)

    /**
     * Secondary artist art: a user-hosted artist-signature API used only when
     * Apple Music has no title logo. Blank URL means unconfigured and the
     * lookup is skipped entirely — there is no hosted default.
     */
    val signatureApiEnabled = MutableStateFlow(false)
    val signatureApiUrl = MutableStateFlow("")

    /**
     * Blows the player's cover art out to a full-bleed banner running off the
     * top of the screen, rather than sitting it in a square card.
     *
     * The treatment motion artwork has always had, applied to still sleeves too.
     * Off restores the card: the sleeve keeps its corners, its shadow and its
     * shrink-while-paused, and only a clip goes full-bleed. Phones only either
     * way — see the hero notes in
     * [NowPlayingScreen][com.music.bitchord.ui.player.NowPlayingScreen].
     */
    val fullBleedArtwork = MutableStateFlow(true)

    /**
     * The album and playlist page's answer to [fullBleedArtwork]: the sleeve
     * runs edge to edge off the top of the screen and dissolves into the page
     * colour, instead of sitting framed in the middle. Everything under it —
     * the page colour, title, credit and buttons — stays as it is. Off by
     * default, the framed sleeve being the page's own look.
     */
    val fullBleedDetailArtwork = MutableStateFlow(false)

    /**
     * Puts the song's whole length on the right under the player's seek bar,
     * where the time left counts down otherwise. Off by default, the countdown
     * being the player's own look. (Ported from BitChord,
     * github.com/kushagrasinghx/BitChord, GPL-3.0.)
     */
    val showTotalDuration = MutableStateFlow(false)

    /**
     * Waves rising off the played part of the player's seek bar while the
     * music plays. Off by default, the plain bar being the player's own look.
     * (Adapted from LastWave, github.com/Clash-Projects/LastWave-Native,
     * GPL-3.0.)
     */
    val waveformSeekBar = MutableStateFlow(false)

    /**
     * The player's like button sends a heart to the artwork on a like, and
     * breaks it on an unlike. On by default: it plays only on that tap, and
     * "Reduce animation" stops it anyway. (Adapted from LastWave,
     * github.com/Clash-Projects/LastWave-Native, GPL-3.0.)
     */
    val likeAnimation = MutableStateFlow(true)

    /**
     * What the main player stands on below the artwork.
     *
     * [PlayerTheme.DEFAULT] because that is the look people asked to have back,
     * and because the alternatives each give something up: see
     * [ArtworkMesh][com.music.bitchord.ui.player.ArtworkMesh] for what
     * [PlayerTheme.LEGACY]'s quantiser does to a cover that is nine-tenths black
     * with a red stripe (a red screen), and
     * [ArtworkMeshBackdrop][com.music.bitchord.ui.player.ArtworkMeshBackdrop] for
     * its cost (blobs that drift are a full-screen blur redrawn while they move,
     * where a mesh is drawn once per track and then composited).
     */
    val playerTheme = MutableStateFlow(PlayerTheme.DEFAULT)

    /** Restores the expanded player to the surface the listener left open. */
    val lastPlayerScreen = MutableStateFlow(LastPlayerScreen.MAIN)

    /**
     * Time-synced lyrics on the player, lit up as they are sung.
     *
     * On by default — it is most of the point of the player screen — but it
     * reaches third-party lyric databases for every track played, so it stays
     * a switch, and [lyricsSources] narrows which of them get asked.
     */
    val syncedLyrics = MutableStateFlow(true)

    /** The databases [syncedLyrics] may ask. Empty is the same as off. */
    val lyricsSources = MutableStateFlow(LyricsSource.offered.toSet())

    /**
     * The order [lyricsSources] are asked in — see [LyricsRepository][com.music.bitchord.data.lyrics.LyricsRepository]:
     * every enabled source is asked at once, but a higher-priority one still
     * pending is never preempted by a lower one that happened to answer first.
     * Reordered from Settings, so this is a full permutation of
     * [LyricsSource.offered] rather than a subset — enabling and ordering are
     * independent choices.
     */
    val lyricsSourceOrder = MutableStateFlow<List<LyricsSource>>(LyricsSource.offered)

    /**
     * Off, the highest-priority source to answer at all is taken as the
     * lyrics, word-synced or not. On, a merely line-synced answer is held as
     * a fallback while the rest of [lyricsSourceOrder] is still checked for a
     * word-synced one — worth the extra network calls to some, not to others,
     * which is why it defaults off rather than being how [LyricsRepository]
     * always behaved.
     */
    val prioritizeSyllableSync = MutableStateFlow(false)

    /** User-issued credential required by api.paxsenix.org. */
    val paxSenixApiKey = MutableStateFlow("")

    /**
     * Disk budget for cached audio. [AudioCache][com.music.bitchord.playback.AudioCache] evicts past it.
     * [UNLIMITED_CACHE_LIMIT_BYTES] means no ceiling of the app's own.
     */
    val audioCacheLimitBytes = MutableStateFlow(DEFAULT_CACHE_LIMIT_BYTES)

    /**
     * Whether Library's "On device" shelf carries the Cached songs folder —
     * the YouTube and JioSaavn tracks the song cache is holding. Off by
     * default: the cache is an implementation detail most people never need
     * to look inside.
     */
    val showCacheFolder = MutableStateFlow(false)

    // ── Replay ──────────────────────────────────────────────────────────────

    /**
     * Whether Replay may work out a genre chart.
     *
     * Its own switch because it is the one part of Replay that isn't purely
     * local: everything else on that page is counted on this device and never
     * leaves it, while a genre has to be looked up by artist name — see
     * [ArtistFacts][com.music.bitchord.data.stats.ArtistFacts]. On by default,
     * since it sends a name and nothing else and the answer is what makes a
     * quarter of the page exist; off, the genre chart simply isn't drawn.
     */
    val replayGenres = MutableStateFlow(true)

    // ── Library ─────────────────────────────────────────────────────────────

    /** Hides short clips, recorder output and non-music formats from Local Music. */
    val filterNonMusicAudio = MutableStateFlow(true)

    val localMusicSort = MutableStateFlow(LocalMusicSort.TITLE_ASC)
    val downloadedMusicSort = MutableStateFlow(LocalMusicSort.TITLE_ASC)
    val localMusicViewType = MutableStateFlow(LibraryViewType.LIST)
    val downloadedMusicViewType = MutableStateFlow(LibraryViewType.LIST)
    /** Layout used by the Recents shelf on Play; compact tracks are the default. */
    val librarySort = MutableStateFlow(LibrarySort.DEFAULT)

    /**
     * Each album/playlist page's track-list order, keyed by browse id —
     * Spotify-style, every page keeps its own. A page never touched reads as
     * [SongSort.DEFAULT].
     */
    val detailSongSorts = MutableStateFlow<Map<String, SongSort>>(emptyMap())

    /** Empty means every MediaStore folder; otherwise this is a persisted SAF tree URI. */
    val localMusicFolderUri = MutableStateFlow("")

    // ── WebDAV ────────────────────────────────────────────────────────────

    /**
     * Remote music library over WebDAV (e.g. Nextcloud's Music folder).
     *
     * The URL and username live in plain prefs like every other setting; the
     * password is mirrored out of [AuthStore] so it stays encrypted at rest
     * and out of backup exports — see [exportPrefs]. Empty URL means
     * unconfigured, and the library simply reads as empty.
     */
    val webdavUrl = MutableStateFlow("")
    val webdavUsername = MutableStateFlow("")
    val webdavPassword = MutableStateFlow("")

    // ── SMB ───────────────────────────────────────────────────────────────

    /**
     * Remote music library on an SMB file share (a NAS, a Windows box).
     *
     * Stored like the WebDAV settings: host, share, base folder and username
     * in plain prefs, the password mirrored out of [AuthStore] so it stays
     * encrypted at rest and out of backup exports. Empty host or share means
     * unconfigured, and the library simply reads as empty.
     */
    val smbHost = MutableStateFlow("")
    val smbShare = MutableStateFlow("")
    val smbBasePath = MutableStateFlow("")
    val smbUsername = MutableStateFlow("")
    val smbPassword = MutableStateFlow("")

    // ── Jellyfin ──────────────────────────────────────────────────────────

    /**
     * Remote music library on a Jellyfin server.
     *
     * Address and username in plain prefs; the password and the session
     * token in [AuthStore], like the WebDAV and SMB secrets. The token comes
     * from signing in with the password (see JellyfinRepository) and is kept
     * so a restart doesn't sign in again. A new login drops it. An empty
     * address means unconfigured, and the library simply reads as empty.
     */
    val jellyfinUrl = MutableStateFlow("")
    val jellyfinUsername = MutableStateFlow("")
    val jellyfinPassword = MutableStateFlow("")

    /** The signed-in account's id, which listings ask for. Blank until the first sign-in after a save. */
    val jellyfinUserId = MutableStateFlow("")
    private var jellyfinToken = ""

    // ── Subsonic ──────────────────────────────────────────────────────────

    /**
     * Remote music library on a Subsonic server: Navidrome, Gonic, Airsonic
     * and the rest. Stored like the WebDAV settings. [subsonicPlainPassword]
     * records that the server turned token sign-in down, see
     * [SubsonicAuth][com.music.bitchord.data.mediaserver.SubsonicAuth].
     */
    val subsonicUrl = MutableStateFlow("")
    val subsonicUsername = MutableStateFlow("")
    val subsonicPassword = MutableStateFlow("")
    val subsonicPlainPassword = MutableStateFlow(false)

    /**
     * Browse ids of the playlists pinned to the top of the Library tab, in the
     * order they were pinned.
     *
     * A [List] rather than a [Set]: pin order is part of what a pin means here —
     * the whole point is a small, hand-picked front row, and a set would leave
     * that order to hash iteration. Capped at [MAX_PINNED_PLAYLISTS] by
     * [togglePinnedPlaylist], the only way this is ever written.
     */
    val pinnedPlaylists = MutableStateFlow<List<String>>(emptyList())

    /** How many playlists [pinnedPlaylists] can hold at once. */
    const val MAX_PINNED_PLAYLISTS = 5

    /**
     * The listener's own tags for their playlists, and which playlists have
     * them: the chips over the Library's playlists. Kept on this device only.
     * Written by [updatePlaylistTags]. (As in ArchiveTune,
     * github.com/rukamori/ArchiveTune, GPL-3.0.)
     */
    val playlistTags = MutableStateFlow(PlaylistTags.EMPTY)

    // ── Scrobbling ──────────────────────────────────────────────────────

    /** One release gate shared by the settings UI and the playback service. */
    val scrobblingAvailable = true

    val lastfmEnabled = MutableStateFlow(false)
    val lastfmUsername = MutableStateFlow("")
    val lastfmSessionKey = MutableStateFlow("")
    val lastfmApiKey = MutableStateFlow("")
    val lastfmSecret = MutableStateFlow("")
    val lastfmEndpoint = MutableStateFlow("")
    val lastfmScrobbleEnabled = MutableStateFlow(false)
    val lastfmNowPlaying = MutableStateFlow(false)
    val lastfmPrimaryArtistOnly = MutableStateFlow(false)
    val scrobbleMinDuration = MutableStateFlow(30)
    val scrobbleDelayPercent = MutableStateFlow(0.5f)
    val scrobbleDelaySeconds = MutableStateFlow(180)
    val listenBrainzEnabled = MutableStateFlow(false)
    val listenBrainzToken = MutableStateFlow("")
    val listenBrainzPrimaryArtistOnly = MutableStateFlow(false)
    val spotifySpdcToken = MutableStateFlow("")
    val tidalToken = MutableStateFlow("")
    val tidalUserId = MutableStateFlow("")
    val tidalCountryCode = MutableStateFlow("")
    val monochromeServers = MutableStateFlow<List<String>>(emptyList())

    // ── Discord Rich Presence ───────────────────────────────────────────

    /**
     * The connected Discord account's token, mirrored out of [AuthStore] so
     * [PlaybackService][com.music.bitchord.playback.PlaybackService] can pick
     * up a login without polling for one. Empty means not connected.
     *
     * Only the mirror is here — the persisted copy is encrypted, because unlike
     * a scrobbler key this one is the account itself.
     */
    val discordToken = MutableStateFlow("")

    /**
     * Who the token belongs to, cached at login. Kept so the settings screen
     * can show the account without a round trip every time it opens, and can
     * still show it offline.
     */
    val discordUsername = MutableStateFlow("")
    val discordName = MutableStateFlow("")
    val discordAvatar = MutableStateFlow("")

    val discordRpcEnabled = MutableStateFlow(true)

    /** Put the track title on the bold profile line, in place of the artist. */
    val discordUseDetails = MutableStateFlow(false)

    /** Show measured Hi-Res, Lossless, or Dolby specs on the presence card. */
    val discordShowAudioQuality = MutableStateFlow(true)

    /** Reveals the presence-shape controls: status, activity type/name, buttons. */
    val discordAdvancedMode = MutableStateFlow(false)

    val discordStatus = MutableStateFlow("online")
    val discordActivityType = MutableStateFlow("listening")

    /** Overrides the "Listening to ___" line; empty means the app's own name. */
    val discordActivityName = MutableStateFlow("")

    val discordButton1Text = MutableStateFlow("")
    val discordButton1Visible = MutableStateFlow(true)
    val discordButton2Text = MutableStateFlow("")
    val discordButton2Visible = MutableStateFlow(true)

    /** The notice about what connecting an account actually does has been read. */
    val discordInfoDismissed = MutableStateFlow(false)

    /** Published by PlaybackService so the UI can open the system equalizer. */
    val audioSessionId = MutableStateFlow(0)

    /**
     * True only while a Automix transition that is actually *mixing* is
     * audible — one that beat-matched, cued the incoming track into its
     * arrangement, or rode a filter.
     *
     * Deliberately not "a crossfade is running". The fallback case, where
     * neither track was analysed in time and the incoming one starts from 0:00
     * under a plain equal-power fade, is exactly what this must stay dark for:
     * the whole point is that seeing it means the analysis landed and did
     * something a plain crossfade could not.
     */
    val smartMixInProgress = MutableStateFlow(false)

    /**
     * The Automix blend in flight — its progress and the beat it runs on — or
     * null between blends. Published by the crossfade controller every fade
     * tick; read it in draw, not in composition.
     */
    val smartMixBlend = MutableStateFlow<MixBlend?>(null)

    /** The Automix blend in flight laid out for the mix popup, or null between blends. */
    val smartMixView = MutableStateFlow<MixTransitionView?>(null)

    /** How far through [smartMixView]'s blend playback is, 0..1. Read it in draw. */
    val smartMixProgress = MutableStateFlow(0f)

    /**
     * The *next* Automix transition laid out for the mix popup, as the plan
     * stands right now — for a popup opened by hand from the player's menu
     * between blends. Only published while [mixViewOpen], and null whenever
     * [smartMixView] has a blend to show instead.
     */
    val smartMixPreview = MutableStateFlow<MixTransitionView?>(null)

    /** The mix popup is up. Written by the player; tells the crossfade controller someone is looking. */
    val mixViewOpen = MutableStateFlow(false)

    /**
     * True while a version switch is fetching and analysing the other cut
     * before playback actually moves. Drains into the loading bar drawn along
     * the scrubber itself — `ThinSlider.loading` — so the wait reads as work
     * in progress rather than as a player frozen on a version that is about to
     * change, and lights the toggle button's spinner through the half of the
     * switch that has nothing else showing.
     */
    val versionAlignmentInProgress = MutableStateFlow(false)

    /**
     * How much of the *upcoming* transition has been analysed, for stats for
     * nerds. Published by the crossfade controller, which is the only thing
     * that knows which two tracks the next transition is between.
     */
    val smartAnalysis = MutableStateFlow(SmartAnalysis())

    /**
     * Automix's detailed line for stats for nerds: each song's analysis while
     * it waits, then the planned mix (a loop mix's loops and tempo ramp, a
     * blend's length and stretch, or why the pair isn't beatmatched). Published
     * by the crossfade controller; null while Automix is off.
     */
    val automixDetail = MutableStateFlow<String?>(null)

    /**
     * Where on the *playing* track the next transition is planned to happen, as
     * fractions of its duration, or null when there is nothing worth drawing.
     *
     * Only published once both tracks are measured. Before that the planner is
     * still working from a fallback window that moves as evidence arrives, and
     * a marker that slides around the bar would be worse than no marker.
     */
    val smartTransitionWindow = MutableStateFlow<TransitionWindow?>(null)

    /**
     * A temporary cap on [effectiveAudioQuality], for as long as something other
     * than this phone's own speaker is playing — the BitChord watch app, whose
     * audio goes over a Bluetooth link that cannot keep up with lossless. Never
     * persisted, never shown: the listener's own settings are untouched, and
     * apply again the moment the phone takes the music back.
     */
    val streamCeilingOverride = MutableStateFlow<AudioQuality?>(null)

    /** How long a network may be gone before the player stops streaming. */
    private const val NETWORK_LOST_GRACE_MS = 750L
    private val streamingAvailableFlow = MutableStateFlow(true)

    /** Owns the delayed offline verdict; see [watchConnection]. */
    private val networkScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The one answer the player asks: are we offline?
     * True when no network has been there for the grace period.
     */
    val effectiveOffline: StateFlow<Boolean> =
        streamingAvailableFlow
            .map { !it }
            .stateIn(networkScope, SharingStarted.Eagerly, false)

    val streamingAvailable: StateFlow<Boolean> = streamingAvailableFlow.asStateFlow()

    /** The ceiling that applies to a stream started right now. */
    val effectiveAudioQuality: AudioQuality
        get() = ceilingFor(
            wifi = audioQualityWifi.value,
            cellular = audioQualityCellular.value,
            metered = meteredConnection.value,
            override = streamCeilingOverride.value,
        )

    /**
     * [effectiveAudioQuality] from values a caller already holds — a screen
     * that collected the four flows so it recomposes when any of them moves.
     */
    fun ceilingFor(
        wifi: AudioQuality,
        cellular: AudioQuality,
        metered: Boolean?,
        override: AudioQuality?,
    ): AudioQuality {
        val chosen = if (metered == true) cellular else wifi
        val cap = override ?: return chosen
        return if (chosen.ordinal > cap.ordinal) cap else chosen
    }

    /**
     * Whether a download may start on the connection in hand.
     *
     * A null [meteredConnection] means there is no active network, and that is
     * deliberately allowed through: a download with nothing to download over
     * fails on the network and says so, which is true, where refusing it here
     * would blame a Wi-Fi setting for an outage.
     */
    val downloadsAllowedNow: Boolean
        get() = !wifiOnlyDownloads.value || meteredConnection.value != true

    /**
     * [authStore] is the application's own, passed in rather than opened again:
     * each open of the encrypted store is a keystore round trip, and a second
     * one here was a measurable slice of cold start.
     */
    fun init(context: Context, authStore: AuthStore) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        this.authStore = authStore
        com.music.bitchord.data.spotify.LocalPlaylistStore.init(context)
        com.music.bitchord.data.OfflinePlaylists.init(
            context,
            likedTitle = context.getString(com.music.bitchord.R.string.auto_liked),
        )
        // Installs the bundled IRs/DDCs/Liveprog scripts and loads the DSP
        // preferences. Kept separate from this class because the namespaces
        // and keys are RootlessJamesDSP's, so its preset archives load
        // unchanged. Adapted from Auris
        // (https://github.com/OreoMuncher45/Auris, GNU GPL v3).
        com.music.bitchord.dsp.JamesDspPrefs.init(context)
        com.music.bitchord.dsp.JamesDspProfiles.init(context)
        readAll()
        watchConnection(context)
        watchPowerSave(context)
    }

    /**
     * Re-reads every setting off disk.
     *
     * The one caller is an import ([Backup][com.music.bitchord.data.stats.Backup]),
     * which writes the whole preference file underneath these flows. Nothing
     * else in the app changes a preference without going through the setter
     * beside it, so nothing else has a reason to ask.
     *
     * Deliberately not re-registering the network callback: that watches the
     * device, not the preferences, and a second one would have both firing.
     */
    fun reload() {
        if (!this::prefs.isInitialized) return
        readAll()
    }

    private fun readAll() {
        migrateSingleQuality()
        forgetOfflineSwitch()
        audioQualityWifi.value = readQuality(KEY_QUALITY_WIFI)
        audioQualityCellular.value = readQuality(KEY_QUALITY_CELLULAR)
        upgradeLengthSlackSeconds.value = prefs.getInt(
            KEY_UPGRADE_LENGTH_SLACK_SECONDS,
            DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS,
        ).coerceIn(MIN_UPGRADE_LENGTH_SLACK_SECONDS, MAX_UPGRADE_LENGTH_SLACK_SECONDS)
        migrateDownloadQuality()
        downloadQuality.value = readDownloadQuality()
        askDownloadQuality.value = prefs.getBoolean(KEY_ASK_DOWNLOAD_QUALITY, false)
        wifiOnlyDownloads.value = prefs.getBoolean(KEY_WIFI_ONLY_DOWNLOADS, true)
        exportDownloads.value = prefs.getBoolean(KEY_EXPORT_DOWNLOADS, false)
        syncDownloadedPlaylists.value = prefs.getBoolean(KEY_SYNC_DOWNLOADED_PLAYLISTS, false)
        downloadLikedSongs.value = prefs.getBoolean(KEY_DOWNLOAD_LIKED_SONGS, false)
        crossfadeSeconds.value = prefs.getInt(KEY_CROSSFADE, 0)
        smartFadeEnabled.value = prefs.getBoolean(KEY_SMART_FADE, false)
        automixPerformanceMode.value = runCatching {
            AutomixPerformanceMode.valueOf(
                prefs.getString(KEY_AUTOMIX_PERFORMANCE_MODE, null) ?: AutomixPerformanceMode.BALANCED.name,
            )
        }.getOrDefault(AutomixPerformanceMode.BALANCED)
        skipSilence.value = prefs.getBoolean(KEY_SKIP_SILENCE, false)
        pauseOnZeroVolume.value = prefs.getBoolean(KEY_PAUSE_ON_ZERO_VOLUME, false)
        resumeOnBluetooth.value = prefs.getBoolean(KEY_RESUME_ON_BLUETOOTH, false)
        outputPcmMode.value = runCatching {
            OutputPcmMode.valueOf(
                prefs.getString(KEY_OUTPUT_PCM_MODE, OutputPcmMode.PCM_16.name)
                    ?: OutputPcmMode.PCM_16.name,
            )
        }.getOrDefault(OutputPcmMode.PCM_16)
        preferUsbDac.value = prefs.getBoolean(KEY_PREFER_USB_DAC, false)
        bitPerfectMode.value = runCatching {
            BitPerfectMode.valueOf(prefs.getString(KEY_BIT_PERFECT_MODE, null) ?: BitPerfectMode.OFF.name)
        }.getOrDefault(BitPerfectMode.OFF)
        usbAllowFixedVolume.value = prefs.getBoolean(KEY_USB_ALLOW_FIXED_VOLUME, false)
        bitPerfectSoftVolume.value = prefs.getBoolean(KEY_BIT_PERFECT_SOFT_VOLUME, true)
        convertForLimitedDac.value = prefs.getBoolean(KEY_CONVERT_FOR_LIMITED_DAC, false)
        loudnessNormalization.value = prefs.getBoolean(KEY_LOUDNESS_NORMALIZATION, true)
        loudnessOffOnSpeaker.value = prefs.getBoolean(KEY_LOUDNESS_OFF_ON_SPEAKER, true)
        dolbyAtmos.value = prefs.getBoolean(KEY_DOLBY_ATMOS, true)
        directSourceStream.value = prefs.getBoolean(KEY_DIRECT_SOURCE_STREAM, false)
        spatialAudio.value = prefs.getBoolean(KEY_SPATIAL_AUDIO, false)
        equalizerEnabled.value = prefs.getBoolean(KEY_EQ_ENABLED, false)
        equalizerMode.value = runCatching {
            EqualizerMode.valueOf(prefs.getString(KEY_EQ_MODE, null) ?: EqualizerMode.DYNAMIC.name)
        }.getOrDefault(EqualizerMode.DYNAMIC)
        equalizerToneX.value = prefs.getInt(KEY_EQ_TONE_X, 0).coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
        equalizerToneY.value = prefs.getInt(KEY_EQ_TONE_Y, 0).coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
        equalizerFocused.value = prefs.getBoolean(KEY_EQ_FOCUSED, false)
        equalizerBalance.value = prefs.getFloat(KEY_EQ_BALANCE, 0f).coerceIn(-1f, 1f)
        equalizerBands.value = readEqualizerBands()
        equalizerPreset.value = EqualizerPreset.matching(equalizerBands.value)
        equalizerHeadphone.value = prefs.getString(KEY_EQ_HEADPHONE, null)
        playbackSpeed.value = prefs.getFloat(KEY_SPEED, 1.0f)
        playbackPreservePitch.value = prefs.getBoolean(KEY_PRESERVE_PITCH, true)
        playbackPitchSemitones.value = prefs.getFloat(KEY_PITCH_SEMITONES, 0f)

        eightDEnabled.value = prefs.getBoolean(KEY_EIGHT_D_ENABLED, false)
        eightDRotationSpeed.value = prefs.getFloat(KEY_EIGHT_D_SPEED, 0.15f)
        eightDDepth.value = prefs.getFloat(KEY_EIGHT_D_DEPTH, 0.85f)
        eightDReverbLevel.value = prefs.getFloat(KEY_EIGHT_D_REVERB, 0.40f)

        reverbEnabled.value = prefs.getBoolean(KEY_REVERB_ENABLED, false)
        reverbMix.value = prefs.getFloat(KEY_REVERB_MIX, 0.5f)
        reverbRoomSize.value = prefs.getFloat(KEY_REVERB_ROOM_SIZE, 0.55f)
        reverbDamping.value = prefs.getFloat(KEY_REVERB_DAMPING, 0.45f)
        reverbWet.value = prefs.getFloat(KEY_REVERB_WET, 0.6f)
        reverbDry.value = prefs.getFloat(KEY_REVERB_DRY, 1.0f)
        reverbWidth.value = prefs.getFloat(KEY_REVERB_WIDTH, 1.0f)
        reverbPreDelayMs.value = prefs.getFloat(KEY_REVERB_PRE_DELAY, 12f)
        reverbLowCutHz.value = prefs.getFloat(KEY_REVERB_LOW_CUT, 180f)
        reverbPresetId.value = prefs.getString(KEY_REVERB_PRESET_ID, "room") ?: "room"

        volumeCurveEnabled.value = prefs.getBoolean(KEY_VOLUME_CURVE_ENABLED, false)
        volumeCurveLimit.value = prefs.getFloat(KEY_VOLUME_CURVE_LIMIT, 1.0f)
        themeMode.value = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME, null) ?: "SYSTEM")
        }.getOrDefault(ThemeMode.SYSTEM)
        autoplay.value = prefs.getBoolean(KEY_AUTOPLAY, true)
        shuffleEnabled.value = prefs.getBoolean(KEY_SHUFFLE_ENABLED, false)
        repeatMode.value = prefs.getInt(KEY_REPEAT_MODE, Player.REPEAT_MODE_OFF)
        showNerdStats.value = prefs.getBoolean(KEY_NERD_STATS, false)
        showBestPart.value = prefs.getBoolean(KEY_BEST_PART, true)
        autoCheckUpdates.value = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        skippedUpdateVersion.value = prefs.getString(KEY_SKIPPED_UPDATE_VERSION, "").orEmpty()
        pendingWhatsNew.value = prefs.getString(KEY_PENDING_WHATS_NEW, "").orEmpty()
        pauseListeningHistory.value = prefs.getBoolean(KEY_PAUSE_LISTENING_HISTORY, false)
        pauseSearchHistory.value = prefs.getBoolean(KEY_PAUSE_SEARCH_HISTORY, false)
        blockScreenshots.value = prefs.getBoolean(KEY_BLOCK_SCREENSHOTS, false)
        showListenTogetherButton.value = prefs.getBoolean(KEY_LISTEN_TOGETHER_BUTTON, false)
        reduceAnimation.value = prefs.getBoolean(KEY_REDUCE_ANIMATION, false)
        bedsideDimmed.value = prefs.getBoolean(KEY_BEDSIDE_DIMMED, false)
        hapticFeedbackEnabled.value = prefs.getBoolean(KEY_HAPTIC_FEEDBACK, true)
        com.music.bitchord.ui.haptics.HapticSettings.enabled = hapticFeedbackEnabled.value
        onboardingComplete.value = prefs.getBoolean(KEY_ONBOARDING_COMPLETE, false)
        highPerformanceMode.value = prefs.getBoolean(KEY_HIGH_PERFORMANCE_MODE, false)
        performanceRefreshRate.value = normalizePerformanceRefreshRate(
            prefs.getInt(KEY_PERFORMANCE_REFRESH_RATE, DEFAULT_PERFORMANCE_REFRESH_RATE),
        )
        stopOnTaskRemoved.value = prefs.getBoolean(KEY_STOP_ON_TASK_REMOVED, true)
        hideVolumeBar.value = prefs.getBoolean(KEY_HIDE_VOLUME_BAR, false)
        hideStatusBarInPlayer.value = prefs.getBoolean(KEY_HIDE_STATUS_BAR_IN_PLAYER, false)
        keepScreenOnInPlayer.value = prefs.getBoolean(KEY_KEEP_SCREEN_ON_IN_PLAYER, false)
        networkProxy.value = prefs.getString(KEY_NETWORK_PROXY, "").orEmpty()
        hideSongStatus.value = prefs.getBoolean(KEY_HIDE_SONG_STATUS, false)
        hideLyricsPreview.value = prefs.getBoolean(KEY_HIDE_LYRICS_PREVIEW, false)
        lyricsCardLogo.value = prefs.getBoolean(KEY_LYRICS_CARD_LOGO, true)
        colorOsLockScreenLyrics.value = prefs.getBoolean(KEY_COLOROS_LOCK_SCREEN_LYRICS, false)
        showQueueHistory.value = prefs.getBoolean(KEY_SHOW_QUEUE_HISTORY, false)
        swipeToPlayNext.value = prefs.getBoolean(KEY_SWIPE_TO_PLAY_NEXT, false)
        dontRepeatSuggestions.value = prefs.getBoolean(KEY_DONT_REPEAT_SUGGESTIONS, false)
        preferMusicOnly.value = prefs.getBoolean(KEY_PREFER_MUSIC_ONLY, false)
        hideRecents.value = prefs.getBoolean(KEY_HIDE_RECENTS, false)
        hideExplicit.value = prefs.getBoolean(KEY_HIDE_EXPLICIT, false)
        hideAiMusic.value = prefs.getBoolean(KEY_HIDE_AI_MUSIC, false)
        hideLikelyAiMusic.value = prefs.getBoolean(KEY_HIDE_LIKELY_AI_MUSIC, false)
        hideHomeVideos.value = prefs.getBoolean(KEY_HIDE_HOME_VIDEOS, false)
        hideTopPicks.value = prefs.getBoolean(KEY_HIDE_TOP_PICKS, false)
        hideHomeMoods.value = prefs.getBoolean(KEY_HIDE_HOME_MOODS, false)
        sponsorBlockEnabled.value = prefs.getBoolean(KEY_SPONSOR_BLOCK_ENABLED, true)
        sponsorBlockSkipNonMusic.value = prefs.getBoolean(KEY_SPONSOR_BLOCK_SKIP_NON_MUSIC, true)
        sponsorBlockSkipSponsors.value = prefs.getBoolean(KEY_SPONSOR_BLOCK_SKIP_SPONSORS, true)
        sponsorBlockSkipSelfPromo.value = prefs.getBoolean(KEY_SPONSOR_BLOCK_SKIP_SELF_PROMO, true)
        sponsorBlockSkipIntroOutro.value = prefs.getBoolean(KEY_SPONSOR_BLOCK_SKIP_INTRO_OUTRO, true)
        sponsorBlockShowToast.value = prefs.getBoolean(KEY_SPONSOR_BLOCK_SHOW_TOAST, true)

        squareVideoThumbnails.value = prefs.getBoolean(KEY_SQUARE_VIDEO_THUMBNAILS, false)
        VideoThumbnails.square = squareVideoThumbnails.value
        smartVersionAlignment.value = prefs.getBoolean(KEY_SMART_VERSION_ALIGNMENT, true)
        liquidGlassIntensity.value = prefs.getFloat(KEY_LIQUID_GLASS_INTENSITY, 1f)
            .coerceIn(MIN_LIQUID_GLASS_INTENSITY, MAX_LIQUID_GLASS_INTENSITY)
        singLevel.value = prefs.getFloat(KEY_SING_LEVEL, 0f).coerceIn(0f, 1f)
        singMethod.value = SingMethod.fromName(prefs.getString(KEY_SING_METHOD, null))
        reduceDynamicBlurSetting.value = prefs.getBoolean(KEY_REDUCE_BLUR, false)
        disableBlendEffects.value = prefs.getBoolean(KEY_DISABLE_BLEND_EFFECTS, false)
        liquidGlass.value = prefs.getBoolean(KEY_LIQUID_GLASS, false)
        glassPerformance.value = prefs.getBoolean(KEY_GLASS_PERFORMANCE, false)
        progressiveBlur.value = prefs.getBoolean(KEY_PROGRESSIVE_BLUR, false)
        liquidGlassHaptics.value = prefs.getBoolean(KEY_LIQUID_GLASS_HAPTICS, true)
        lyricsBlur.value = prefs.getBoolean(KEY_LYRICS_BLUR, true)
        romanizedLyrics.value = prefs.getBoolean(KEY_ROMANIZED_LYRICS, false)
        lyricsOffsetMs.value = prefs.getInt(KEY_LYRICS_OFFSET_MS, 0)
            .coerceIn(MIN_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)
        translationLanguage.value = prefs.getString(KEY_TRANSLATION_LANGUAGE, "").orEmpty()
        lyricsTranslator.value = prefs.getString(KEY_LYRICS_TRANSLATOR, null)
            ?.let { saved -> LyricsTranslation.Provider.entries.firstOrNull { it.name == saved } }
            ?: LyricsTranslation.Provider.GOOGLE
        translatorKeys.value = LyricsTranslation.Provider.entries
            .mapNotNull { provider -> translatorKeyPref(provider)?.let { provider to readSecret(it) } }
            .toMap()
        translatorModels.value = LyricsTranslation.Provider.entries
            .mapNotNull { provider ->
                translatorModelPref(provider)?.let { provider to prefs.getString(it, "").orEmpty() }
            }
            .toMap()
        if (highPerformanceMode.value) {
            reduceAnimation.value = false
            reduceDynamicBlurSetting.value = false
        }
        refreshDynamicBlur()
        animatedCanvas.value = prefs.getBoolean(KEY_ANIMATED_CANVAS, true)
        disableArtistVideo.value = prefs.getBoolean(KEY_DISABLE_ARTIST_VIDEO, false)
        canvasOverCellular.value = prefs.getBoolean(KEY_CANVAS_OVER_CELLULAR, false)
        spotifyCanvasAutoHide.value = prefs.getBoolean(KEY_SPOTIFY_CANVAS_AUTO_HIDE, true)
        prioritizeSpotifyCanvas.value = prefs.getBoolean(KEY_PRIORITIZE_SPOTIFY_CANVAS, false)
        signatureApiEnabled.value = prefs.getBoolean(KEY_SIGNATURE_API_ENABLED, false)
        signatureApiUrl.value = normalizeSignatureApiUrl(prefs.getString(KEY_SIGNATURE_API_URL, "").orEmpty())
        fullBleedArtwork.value = prefs.getBoolean(KEY_FULL_BLEED_ARTWORK, true)
        fullBleedDetailArtwork.value = prefs.getBoolean(KEY_FULL_BLEED_DETAIL_ARTWORK, false)
        showTotalDuration.value = prefs.getBoolean(KEY_SHOW_TOTAL_DURATION, false)
        waveformSeekBar.value = prefs.getBoolean(KEY_WAVEFORM_SEEK_BAR, false)
        likeAnimation.value = prefs.getBoolean(KEY_LIKE_ANIMATION, true)
        // The old legacy mesh switch answers until a theme has been picked.
        playerTheme.value = runCatching {
            PlayerTheme.valueOf(prefs.getString(KEY_PLAYER_THEME, null).orEmpty())
        }.getOrElse {
            if (prefs.getBoolean(KEY_LEGACY_MESH_GRADIENT, false)) PlayerTheme.LEGACY else PlayerTheme.DEFAULT
        }
        lastPlayerScreen.value = runCatching {
            LastPlayerScreen.valueOf(
                prefs.getString(KEY_LAST_PLAYER_SCREEN, null) ?: LastPlayerScreen.MAIN.name,
            )
        }.getOrDefault(LastPlayerScreen.MAIN)
        syncedLyrics.value = prefs.getBoolean(KEY_SYNCED_LYRICS, true)
        lyricsSources.value = readLyricsSources()
        lyricsSourceOrder.value = readLyricsSourceOrder()
        prioritizeSyllableSync.value = prefs.getBoolean(KEY_PRIORITIZE_SYLLABLE_SYNC, false)
        paxSenixApiKey.value = readSecret(KEY_PAXSENIX_API_KEY)
        com.music.bitchord.data.lyrics.PaxSenix.setApiKey(paxSenixApiKey.value)
        audioCacheLimitBytes.value = clampCacheLimit(prefs.getLong(KEY_CACHE_LIMIT, DEFAULT_CACHE_LIMIT_BYTES))
        showCacheFolder.value = prefs.getBoolean(KEY_SHOW_CACHE_FOLDER, false)
        lastfmEnabled.value = prefs.getBoolean(KEY_LASTFM_ENABLED, false)
        lastfmUsername.value = prefs.getString(KEY_LASTFM_USERNAME, "").orEmpty()
        lastfmSessionKey.value = readSecret(KEY_LASTFM_SESSION_KEY)
        lastfmApiKey.value = readSecret(KEY_LASTFM_API_KEY).ifBlank { BuildConfig.LASTFM_API_KEY }
        lastfmSecret.value = readSecret(KEY_LASTFM_SECRET).ifBlank { BuildConfig.LASTFM_SECRET }
        lastfmEndpoint.value = prefs.getString(KEY_LASTFM_ENDPOINT, "").orEmpty()
        lastfmScrobbleEnabled.value = prefs.getBoolean(KEY_LASTFM_SCROBBLE_ENABLED, false)
        lastfmNowPlaying.value = prefs.getBoolean(KEY_LASTFM_NOW_PLAYING, false) && lastfmScrobbleEnabled.value
        lastfmPrimaryArtistOnly.value = prefs.getBoolean(KEY_LASTFM_PRIMARY_ARTIST_ONLY, false)
        scrobbleMinDuration.value = prefs.getInt(KEY_SCROBBLE_MIN_DURATION, 30)
        scrobbleDelayPercent.value = prefs.getFloat(KEY_SCROBBLE_DELAY_PERCENT, 0.5f)
        scrobbleDelaySeconds.value = prefs.getInt(KEY_SCROBBLE_DELAY_SECONDS, 180)
        listenBrainzEnabled.value = prefs.getBoolean(KEY_LISTENBRAINZ_ENABLED, false)
        listenBrainzToken.value = readSecret(KEY_LISTENBRAINZ_TOKEN)
        listenBrainzPrimaryArtistOnly.value = prefs.getBoolean(KEY_LISTENBRAINZ_PRIMARY_ARTIST_ONLY, false)
        spotifySpdcToken.value = readSecret(KEY_SPOTIFY_SPDC_TOKEN)
        tidalToken.value = readSecret(KEY_TIDAL_TOKEN)
        tidalUserId.value = prefs.getString(KEY_TIDAL_USER_ID, "").orEmpty()
        tidalCountryCode.value = prefs.getString(KEY_TIDAL_COUNTRY_CODE, "US").orEmpty()
        monochromeServers.value = prefs.getStringSet(KEY_MONOCHROME_SERVERS, emptySet())?.toList().orEmpty()
            .filterNot { it.contains("monochrome.tf") || it.contains("lossless.wtf") }
        replayGenres.value = prefs.getBoolean(KEY_REPLAY_GENRES, true)
        filterNonMusicAudio.value = prefs.getBoolean(KEY_FILTER_NON_MUSIC_AUDIO, true)
        localMusicSort.value = readLocalMusicSort(KEY_LOCAL_MUSIC_SORT)
        downloadedMusicSort.value = readLocalMusicSort(KEY_DOWNLOADED_MUSIC_SORT)
        localMusicViewType.value = readLibraryViewType(KEY_LOCAL_MUSIC_VIEW_TYPE)
        downloadedMusicViewType.value = readLibraryViewType(KEY_DOWNLOADED_MUSIC_VIEW_TYPE)
        librarySort.value = prefs.getString(KEY_LIBRARY_SORT, null)
            ?.let { saved -> LibrarySort.entries.firstOrNull { it.name == saved } }
            ?: LibrarySort.DEFAULT
        detailSongSorts.value = readDetailSongSorts()
        localMusicFolderUri.value = prefs.getString(KEY_LOCAL_MUSIC_FOLDER_URI, "").orEmpty()
        webdavUrl.value = prefs.getString(KEY_WEBDAV_URL, "").orEmpty()
        webdavUsername.value = prefs.getString(KEY_WEBDAV_USERNAME, "").orEmpty()
        webdavPassword.value = authStore.webdavPassword.orEmpty()
        smbHost.value = prefs.getString(KEY_SMB_HOST, "").orEmpty()
        smbShare.value = prefs.getString(KEY_SMB_SHARE, "").orEmpty()
        smbBasePath.value = prefs.getString(KEY_SMB_BASE_PATH, "").orEmpty()
        smbUsername.value = prefs.getString(KEY_SMB_USERNAME, "").orEmpty()
        smbPassword.value = authStore.smbPassword.orEmpty()
        com.music.bitchord.data.smb.SmbAuth.update(
            smbHost.value,
            smbShare.value,
            smbBasePath.value,
            smbUsername.value,
            smbPassword.value,
        )
        com.music.bitchord.data.webdav.WebDavAuth.update(
            webdavUrl.value,
            webdavUsername.value,
            webdavPassword.value,
        )
        jellyfinUrl.value = prefs.getString(KEY_JELLYFIN_URL, "").orEmpty()
        jellyfinUsername.value = prefs.getString(KEY_JELLYFIN_USERNAME, "").orEmpty()
        jellyfinPassword.value = readSecret(KEY_JELLYFIN_PASSWORD)
        jellyfinUserId.value = prefs.getString(KEY_JELLYFIN_USER_ID, "").orEmpty()
        jellyfinToken = readSecret(KEY_JELLYFIN_TOKEN)
        publishJellyfinAuth()
        subsonicUrl.value = prefs.getString(KEY_SUBSONIC_URL, "").orEmpty()
        subsonicUsername.value = prefs.getString(KEY_SUBSONIC_USERNAME, "").orEmpty()
        subsonicPassword.value = readSecret(KEY_SUBSONIC_PASSWORD)
        subsonicPlainPassword.value = prefs.getBoolean(KEY_SUBSONIC_PLAIN_PASSWORD, false)
        publishSubsonicAuth()
        pinnedPlaylists.value = readPinnedPlaylists()
        playlistTags.value = PlaylistTags.decode(prefs.getString(KEY_PLAYLIST_TAGS, null))
        discordToken.value = authStore.discordToken.orEmpty()
        discordUsername.value = prefs.getString(KEY_DISCORD_USERNAME, "").orEmpty()
        discordName.value = prefs.getString(KEY_DISCORD_NAME, "").orEmpty()
        discordAvatar.value = prefs.getString(KEY_DISCORD_AVATAR, "").orEmpty()
        discordRpcEnabled.value = prefs.getBoolean(KEY_DISCORD_RPC_ENABLED, true)
        discordUseDetails.value = prefs.getBoolean(KEY_DISCORD_USE_DETAILS, false)
        discordShowAudioQuality.value = prefs.getBoolean(KEY_DISCORD_SHOW_AUDIO_QUALITY, true)
        discordAdvancedMode.value = prefs.getBoolean(KEY_DISCORD_ADVANCED_MODE, false)
        discordStatus.value = prefs.getString(KEY_DISCORD_STATUS, "online").orEmpty()
        discordActivityType.value = prefs.getString(KEY_DISCORD_ACTIVITY_TYPE, "listening").orEmpty()
        discordActivityName.value = prefs.getString(KEY_DISCORD_ACTIVITY_NAME, "").orEmpty()
        discordButton1Text.value = prefs.getString(KEY_DISCORD_BUTTON_1_TEXT, "").orEmpty()
        discordButton1Visible.value = prefs.getBoolean(KEY_DISCORD_BUTTON_1_VISIBLE, true)
        discordButton2Text.value = prefs.getString(KEY_DISCORD_BUTTON_2_TEXT, "").orEmpty()
        discordButton2Visible.value = prefs.getBoolean(KEY_DISCORD_BUTTON_2_VISIBLE, true)
        discordInfoDismissed.value = prefs.getBoolean(KEY_DISCORD_INFO_DISMISSED, false)
    }

    /**
     * True the first time this is called after [currentVersionCode] rises above
     * whatever was last recorded — i.e. once per update, on the first launch
     * after it installs. A fresh install has nothing to compare against, so
     * the very first call seeds the stored value from [currentVersionCode]
     * rather than reporting an update.
     *
     * BitChord ships sideloaded (see [com.music.bitchord.data.AppUpdateChecker]),
     * so installing a new APK over the old one is the only "update" there is —
     * app data, this pref included, survives it exactly like a Play Store
     * update. Call once per process start, before anything reads a cache that
     * an update should invalidate.
     */
    fun consumeVersionUpdate(currentVersionCode: Int): Boolean {
        val last = prefs.getInt(KEY_LAST_VERSION_CODE, currentVersionCode)
        // Written when absent too: a value never seeded reads as the current
        // code on every launch, and no update would ever be noticed.
        if (last != currentVersionCode || !prefs.contains(KEY_LAST_VERSION_CODE)) {
            prefs.edit().putInt(KEY_LAST_VERSION_CODE, currentVersionCode).apply()
        }
        return currentVersionCode > last
    }

    /**
     * True on the first launch of a [versionName] other than the last one
     * recorded: when the release notes for it are worth offering. A fresh
     * install has seen no version before and gets nothing; someone updating
     * from a build that didn't record its name yet has finished the welcome
     * pages, and that is what marks them out.
     */
    fun consumeVersionNameChange(versionName: String): Boolean {
        val last = prefs.getString(KEY_LAST_VERSION_NAME, null)
        if (last == versionName) return false
        prefs.edit().putString(KEY_LAST_VERSION_NAME, versionName).apply()
        return last != null || prefs.getBoolean(KEY_ONBOARDING_COMPLETE, false)
    }

    /**
     * A ceiling saved when there was only one applies to both connections.
     * Someone who picked Low to protect a data plan would not thank us for
     * quietly putting Wi-Fi *and* mobile back on High.
     */
    private fun migrateSingleQuality() {
        val legacy = prefs.getString(KEY_QUALITY_LEGACY, null) ?: return
        prefs.edit()
            .putString(KEY_QUALITY_WIFI, legacy)
            .putString(KEY_QUALITY_CELLULAR, legacy)
            .remove(KEY_QUALITY_LEGACY)
            .apply()
    }

    /**
     * There used to be an offline switch beside the network detector. Nothing
     * turned it on or read it, so it is gone, and being offline is the
     * detector's call alone: see [effectiveOffline]. A value an older build
     * saved for it is dropped here, or every export would keep carrying it.
     */
    private fun forgetOfflineSwitch() {
        if (prefs.contains(KEY_RETIRED_OFFLINE_MODE)) {
            prefs.edit().remove(KEY_RETIRED_OFFLINE_MODE).apply()
        }
    }

    private fun readQuality(key: String): AudioQuality {
        val stored = prefs.getString(key, null) ?: return AudioQuality.LOSSLESS
        return runCatching { AudioQuality.valueOf(stored) }.getOrDefault(AudioQuality.LOSSLESS)
    }

    /**
     * Write down what the download path was already doing, before it starts
     * being asked instead.
     *
     * Download quality used to be derived rather than chosen: a lossless copy
     * was kept when `SourceResolver.requestForNow()` said Lossless, which meant
     * a download quietly turned on the lossless preference and off again with
     * it. Someone who switched that off on the Sources screen was getting AAC
     * downloads on purpose, and defaulting them to Lossless now would answer a
     * question they had already answered — with thirty-five megabytes a track.
     *
     * The ceilings are deliberately *not* consulted. They were only in that
     * derivation because there was nowhere else to say "not on mobile data",
     * and [wifiOnlyDownloads] is now where that is said.
     */
    private fun migrateDownloadQuality() {
        if (prefs.contains(KEY_QUALITY_DOWNLOAD)) return
        // Was derived from the old `losslessAudio` switch, which defaulted to
        // on; LOSSLESS is what that produced for all but the few installs that
        // had turned it off, and is the default a fresh install gets anyway.
        prefs.edit().putString(KEY_QUALITY_DOWNLOAD, DownloadQuality.LOSSLESS.name).apply()
    }

    private fun readDownloadQuality(): DownloadQuality {
        val stored = prefs.getString(KEY_QUALITY_DOWNLOAD, null) ?: return DownloadQuality.LOSSLESS
        return runCatching { DownloadQuality.valueOf(stored) }.getOrDefault(DownloadQuality.LOSSLESS)
    }

    /**
     * Track the active network so [effectiveAudioQuality] can answer without
     * touching ConnectivityManager. Stream resolution happens off the main
     * thread mid-playback; a callback keeps that lookup off the hot path and
     * lets the settings page show which ceiling is currently in force.
     */
    private var powerSaveWatched = false

    /**
     * Follow Battery Saver so blur steps down with the rest of the system:
     * the haze passes are the most expensive thing the UI draws every frame.
     */
    private fun watchPowerSave(context: Context) {
        if (powerSaveWatched) return
        val app = context.applicationContext
        val power = app.getSystemService(PowerManager::class.java) ?: return
        val refresh = {
            powerSaveMode.value = runCatching { power.isPowerSaveMode }.getOrDefault(false)
            refreshDynamicBlur()
        }
        refresh()
        runCatching {
            ContextCompat.registerReceiver(
                app,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) = refresh()
                },
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            powerSaveWatched = true
        }
    }

    private fun refreshDynamicBlur() {
        effectiveReduceBlur.value = dynamicBlurReduced(
            setting = reduceDynamicBlurSetting.value,
            powerSave = powerSaveMode.value,
            highPerformance = highPerformanceMode.value,
        )
    }


    private fun watchConnection(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        var pendingCheck: Job? = null

        // A connected network is not the same thing as a working one. Wi-Fi
        // with no internet behind it — the router is up, the line is down —
        // keeps `activeNetwork` non-null, and a verdict that only asks "is
        // there a network" calls that online. Streams then fail one by one
        // while the detector insists it is fine. The system's own probe is the
        // first answer: VALIDATED is set only after it got an answer from the
        // internet, so a captive portal and a dead line both read as offline.
        //
        // It is not the only answer, because that probe asks Google and some
        // working networks block exactly that. A network the system has not
        // vouched for is asked directly instead — see [Reachability].
        val probeLock = Any()
        var probe: Job? = null
        var probedNetwork: Network? = null
        var probedReachable: Boolean? = null

        val actuallyUp = {
            runCatching {
                val network = manager.activeNetwork ?: return@runCatching false
                val capabilities = manager.getNetworkCapabilities(network)
                    ?: return@runCatching false
                Reachability.online(
                    internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    captivePortal = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                    reachable = synchronized(probeLock) { probedReachable.takeIf { probedNetwork == network } },
                )
            }.getOrDefault(false)
        }

        // Believed immediately when a network is there; believed gone only after
        // the grace period, and only if it is *still* gone by then. `activeNetwork`
        // is null for a moment on every handover, and the player reads this to
        // choose between a downloaded file and a stream — a verdict that
        // flickers for 200ms mid-handover is how one queue came out as files and
        // the next as streams.
        //
        // The wait has to be *scheduled*, not read from the clock inside the
        // callback. Reading it there meant the verdict was only ever computed at
        // the instant the callback ran, which is always inside the grace: with
        // no network at all the only callback is the initial one, so the app
        // believed it could stream forever and no downloaded file ever played.
        val markStreaming = {
            pendingCheck?.cancel()
            pendingCheck = null
            streamingAvailableFlow.value = true
        }

        val verdict = {
            if (actuallyUp()) {
                markStreaming()
            } else {
                pendingCheck?.cancel()
                pendingCheck = networkScope.launch {
                    delay(NETWORK_LOST_GRACE_MS)
                    if (!actuallyUp()) streamingAvailableFlow.value = false
                    pendingCheck = null
                }
            }
        }

        // Starts, keeps or drops the direct probe to match the active network.
        // One loop per unvalidated network: it stops at the first connection
        // that succeeds and otherwise asks again every [Reachability.RETRY_MS],
        // since a line that comes up behind such a network changes no
        // capability and so fires no callback.
        val watchReachability = {
            synchronized(probeLock) {
                val network = runCatching { manager.activeNetwork }.getOrNull()
                val capabilities = network?.let { runCatching { manager.getNetworkCapabilities(it) }.getOrNull() }
                val wanted = network != null && capabilities != null && Reachability.needsProbe(
                    internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    captivePortal = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                )
                if (!wanted) {
                    probe?.cancel()
                    probe = null
                    probedNetwork = null
                    probedReachable = null
                } else if (probedNetwork != network) {
                    probe?.cancel()
                    probedNetwork = network
                    probedReachable = null
                    probe = networkScope.launch(Dispatchers.IO) {
                        while (isActive) {
                            val reachable = Reachability.probe(network)
                            val current = synchronized(probeLock) {
                                (probedNetwork == network).also { if (it) probedReachable = reachable }
                            }
                            if (!current) return@launch
                            verdict()
                            if (reachable) return@launch
                            delay(Reachability.RETRY_MS)
                        }
                    }
                }
            }
        }

        val refresh = {
            watchReachability()
            verdict()
            meteredConnection.value = runCatching {
                if (manager.activeNetwork == null) null else manager.isActiveNetworkMetered
            }.getOrNull()
        }
        refresh()
        runCatching {
            manager.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = refresh()
                    override fun onLost(network: Network) = refresh()
                    override fun onCapabilitiesChanged(
                        network: Network,
                        capabilities: NetworkCapabilities,
                    ) = refresh()
                },
            )
        }
    }




    fun setAutoplay(value: Boolean) {
        autoplay.value = value
        prefs.edit().putBoolean(KEY_AUTOPLAY, value).apply()
    }

    fun setShuffleEnabled(value: Boolean) {
        shuffleEnabled.value = value
        prefs.edit().putBoolean(KEY_SHUFFLE_ENABLED, value).apply()
    }

    fun setRepeatMode(value: Int) {
        repeatMode.value = value
        prefs.edit().putInt(KEY_REPEAT_MODE, value).apply()
    }

    fun setAudioQualityWifi(value: AudioQuality) {
        audioQualityWifi.value = value
        prefs.edit().putString(KEY_QUALITY_WIFI, value.name).apply()
    }

    fun setAudioQualityCellular(value: AudioQuality) {
        audioQualityCellular.value = value
        prefs.edit().putString(KEY_QUALITY_CELLULAR, value.name).apply()
    }

    fun setUpgradeLengthSlackSeconds(value: Int) {
        val normalized = value.coerceIn(
            MIN_UPGRADE_LENGTH_SLACK_SECONDS,
            MAX_UPGRADE_LENGTH_SLACK_SECONDS,
        )
        upgradeLengthSlackSeconds.value = normalized
        prefs.edit().putInt(KEY_UPGRADE_LENGTH_SLACK_SECONDS, normalized).apply()
    }

    fun setDownloadQuality(value: DownloadQuality) {
        downloadQuality.value = value
        prefs.edit().putString(KEY_QUALITY_DOWNLOAD, value.name).apply()
    }

    fun setAskDownloadQuality(value: Boolean) {
        askDownloadQuality.value = value
        prefs.edit().putBoolean(KEY_ASK_DOWNLOAD_QUALITY, value).apply()
    }

    fun setWifiOnlyDownloads(value: Boolean) {
        wifiOnlyDownloads.value = value
        prefs.edit().putBoolean(KEY_WIFI_ONLY_DOWNLOADS, value).apply()
    }

    fun setCrossfadeSeconds(value: Int) {
        crossfadeSeconds.value = value
        prefs.edit().putInt(KEY_CROSSFADE, value).apply()
    }

    fun setSmartFadeEnabled(value: Boolean) {
        smartFadeEnabled.value = value
        prefs.edit().putBoolean(KEY_SMART_FADE, value).apply()
    }

    fun setAutomixPerformanceMode(value: AutomixPerformanceMode) {
        automixPerformanceMode.value = value
        prefs.edit().putString(KEY_AUTOMIX_PERFORMANCE_MODE, value.name).apply()
    }

    fun setSkipSilence(value: Boolean) {
        skipSilence.value = value
        prefs.edit().putBoolean(KEY_SKIP_SILENCE, value).apply()
    }

    fun setPauseOnZeroVolume(value: Boolean) {
        pauseOnZeroVolume.value = value
        prefs.edit().putBoolean(KEY_PAUSE_ON_ZERO_VOLUME, value).apply()
    }

    fun setDolbyAtmos(value: Boolean) {
        dolbyAtmos.value = value
        prefs.edit().putBoolean(KEY_DOLBY_ATMOS, value).apply()
    }

    fun setDirectSourceStream(value: Boolean) {
        directSourceStream.value = value
        prefs.edit().putBoolean(KEY_DIRECT_SOURCE_STREAM, value).apply()
    }

    fun setSpatialAudio(value: Boolean) {
        spatialAudio.value = value
        prefs.edit().putBoolean(KEY_SPATIAL_AUDIO, value).apply()
    }

    fun setEqualizerEnabled(value: Boolean) {
        equalizerEnabled.value = value
        prefs.edit().putBoolean(KEY_EQ_ENABLED, value).apply()
    }

    fun setEqualizerMode(value: EqualizerMode) {
        equalizerMode.value = value
        prefs.edit().putString(KEY_EQ_MODE, value.name).apply()
    }

    fun setEqualizerTone(x: Int, y: Int) {
        val steps = EqLayout.TONE_STEPS
        val clampedX = x.coerceIn(-steps, steps)
        val clampedY = y.coerceIn(-steps, steps)
        equalizerToneX.value = clampedX
        equalizerToneY.value = clampedY
        prefs.edit().putInt(KEY_EQ_TONE_X, clampedX).putInt(KEY_EQ_TONE_Y, clampedY).apply()
    }

    fun setEqualizerFocused(value: Boolean) {
        equalizerFocused.value = value
        prefs.edit().putBoolean(KEY_EQ_FOCUSED, value).apply()
    }

    fun setEqualizerBalance(value: Float) {
        val clamped = value.coerceIn(-1f, 1f)
        equalizerBalance.value = clamped
        prefs.edit().putFloat(KEY_EQ_BALANCE, clamped).apply()
    }

    /**
     * Writes the manual tab's seven gains, and renames the preset row to suit.
     *
     * Stored as text rather than seven keys of their own so that a backup
     * carries them: [exportPrefs] copies the preference file as it stands, and
     * one string is one thing to keep in step rather than seven.
     */
    fun setEqualizerBands(values: List<Float>) = writeEqualizerBands(values, headphone = null)

    /**
     * The bands from a headphone's AutoEQ correction, remembered by [label]
     * until anything moves them — see [equalizerHeadphone].
     */
    fun applyEqualizerHeadphone(label: String, values: List<Float>) = writeEqualizerBands(values, label)

    private fun writeEqualizerBands(values: List<Float>, headphone: String?) {
        val clamped = List(EqLayout.MANUAL_COUNT) {
            values.getOrElse(it) { 0f }.coerceIn(-EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB)
        }
        equalizerBands.value = clamped
        equalizerPreset.value = EqualizerPreset.matching(clamped)
        equalizerHeadphone.value = headphone
        prefs.edit()
            .putString(KEY_EQ_BANDS, clamped.joinToString(","))
            .putString(KEY_EQ_HEADPHONE, headphone)
            .apply()
    }

    /** Applies a preset's curve. [EqualizerPreset.CUSTOM] carries none, so it does nothing. */
    fun setEqualizerPreset(preset: EqualizerPreset) {
        if (preset == EqualizerPreset.CUSTOM) return
        setEqualizerBands(preset.bands)
    }

    private fun readEqualizerBands(): List<Float> {
        val stored = prefs.getString(KEY_EQ_BANDS, null)
            ?.split(",")
            ?.mapNotNull { it.trim().toFloatOrNull() }
            .orEmpty()
        // Padded rather than rejected: a backup written by a build with a
        // different number of bands should restore the ones it does have.
        return List(EqLayout.MANUAL_COUNT) {
            stored.getOrElse(it) { 0f }.coerceIn(-EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB)
        }
    }

    fun setPlaybackSpeed(value: Float) {
        playbackSpeed.value = value
        prefs.edit().putFloat(KEY_SPEED, value).apply()
    }

    fun setPlaybackPreservePitch(value: Boolean) {
        playbackPreservePitch.value = value
        prefs.edit().putBoolean(KEY_PRESERVE_PITCH, value).apply()
    }

    fun setPlaybackPitchSemitones(value: Float) {
        val clamped = value.coerceIn(-12f, 12f)
        playbackPitchSemitones.value = clamped
        prefs.edit().putFloat(KEY_PITCH_SEMITONES, clamped).apply()
    }

    fun resetPlaybackSpeedAndPitch() {
        setPlaybackSpeed(1.0f)
        setPlaybackPreservePitch(true)
        setPlaybackPitchSemitones(0f)
    }

    fun setEightDEnabled(value: Boolean) {
        eightDEnabled.value = value
        prefs.edit().putBoolean(KEY_EIGHT_D_ENABLED, value).apply()
    }

    fun setEightDRotationSpeed(value: Float) {
        val clamped = value.coerceIn(0.05f, 0.50f)
        eightDRotationSpeed.value = clamped
        prefs.edit().putFloat(KEY_EIGHT_D_SPEED, clamped).apply()
    }

    fun setEightDDepth(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        eightDDepth.value = clamped
        prefs.edit().putFloat(KEY_EIGHT_D_DEPTH, clamped).apply()
    }

    fun setEightDReverbLevel(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        eightDReverbLevel.value = clamped
        prefs.edit().putFloat(KEY_EIGHT_D_REVERB, clamped).apply()
    }

    fun resetEightD() {
        setEightDRotationSpeed(0.15f)
        setEightDDepth(0.85f)
        setEightDReverbLevel(0.40f)
    }

    fun setReverbEnabled(value: Boolean) {
        reverbEnabled.value = value
        prefs.edit().putBoolean(KEY_REVERB_ENABLED, value).apply()
    }

    fun setReverbMix(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        reverbMix.value = clamped
        reverbPresetId.value = "custom"
        prefs.edit().putFloat(KEY_REVERB_MIX, clamped).putString(KEY_REVERB_PRESET_ID, "custom").apply()
    }

    fun setReverbRoomSize(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        reverbRoomSize.value = clamped
        reverbPresetId.value = "custom"
        prefs.edit().putFloat(KEY_REVERB_ROOM_SIZE, clamped).putString(KEY_REVERB_PRESET_ID, "custom").apply()
    }

    fun setReverbDamping(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        reverbDamping.value = clamped
        reverbPresetId.value = "custom"
        prefs.edit().putFloat(KEY_REVERB_DAMPING, clamped).putString(KEY_REVERB_PRESET_ID, "custom").apply()
    }

    fun setReverbWet(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        reverbWet.value = clamped
        reverbPresetId.value = "custom"
        prefs.edit().putFloat(KEY_REVERB_WET, clamped).putString(KEY_REVERB_PRESET_ID, "custom").apply()
    }

    fun setReverbDry(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        reverbDry.value = clamped
        reverbPresetId.value = "custom"
        prefs.edit().putFloat(KEY_REVERB_DRY, clamped).putString(KEY_REVERB_PRESET_ID, "custom").apply()
    }

    fun setReverbWidth(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        reverbWidth.value = clamped
        reverbPresetId.value = "custom"
        prefs.edit().putFloat(KEY_REVERB_WIDTH, clamped).putString(KEY_REVERB_PRESET_ID, "custom").apply()
    }

    fun setReverbPreDelayMs(value: Float) {
        val clamped = value.coerceIn(0f, 120f)
        reverbPreDelayMs.value = clamped
        reverbPresetId.value = "custom"
        prefs.edit().putFloat(KEY_REVERB_PRE_DELAY, clamped).putString(KEY_REVERB_PRESET_ID, "custom").apply()
    }

    fun setReverbLowCutHz(value: Float) {
        val clamped = value.coerceIn(20f, 1000f)
        reverbLowCutHz.value = clamped
        reverbPresetId.value = "custom"
        prefs.edit().putFloat(KEY_REVERB_LOW_CUT, clamped).putString(KEY_REVERB_PRESET_ID, "custom").apply()
    }

    fun applyReverbPreset(
        presetId: String,
        mix: Float,
        roomSize: Float,
        damping: Float,
        wet: Float,
        width: Float,
        preDelayMs: Float,
        lowCutHz: Float,
    ) {
        reverbPresetId.value = presetId
        reverbMix.value = mix
        reverbRoomSize.value = roomSize
        reverbDamping.value = damping
        reverbWet.value = wet
        reverbDry.value = 1.0f
        reverbWidth.value = width
        reverbPreDelayMs.value = preDelayMs
        reverbLowCutHz.value = lowCutHz
        prefs.edit()
            .putString(KEY_REVERB_PRESET_ID, presetId)
            .putFloat(KEY_REVERB_MIX, mix)
            .putFloat(KEY_REVERB_ROOM_SIZE, roomSize)
            .putFloat(KEY_REVERB_DAMPING, damping)
            .putFloat(KEY_REVERB_WET, wet)
            .putFloat(KEY_REVERB_DRY, 1.0f)
            .putFloat(KEY_REVERB_WIDTH, width)
            .putFloat(KEY_REVERB_PRE_DELAY, preDelayMs)
            .putFloat(KEY_REVERB_LOW_CUT, lowCutHz)
            .apply()
    }

    fun setVolumeCurveEnabled(value: Boolean) {
        volumeCurveEnabled.value = value
        prefs.edit().putBoolean(KEY_VOLUME_CURVE_ENABLED, value).apply()
    }

    fun setVolumeCurveLimit(value: Float) {
        val clamped = value.coerceIn(0.20f, 1.0f)
        volumeCurveLimit.value = clamped
        prefs.edit().putFloat(KEY_VOLUME_CURVE_LIMIT, clamped).apply()
    }

    /**
     * The most the app's output may reach: 1 for no limit. The sink multiplies
     * the player's own volume by it, so fades and crossfades keep their shape
     * and only end lower.
     */
    fun volumeCeiling(): Float =
        if (volumeCurveEnabled.value) volumeCurveLimit.value.coerceIn(0.05f, 1f) else 1f

    fun setShowNerdStats(value: Boolean) {
        showNerdStats.value = value
        prefs.edit().putBoolean(KEY_NERD_STATS, value).apply()
    }

    fun setShowBestPart(value: Boolean) {
        showBestPart.value = value
        prefs.edit().putBoolean(KEY_BEST_PART, value).apply()
    }

    fun setAutoCheckUpdates(value: Boolean) {
        autoCheckUpdates.value = value
        prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, value).apply()
    }

    fun setSkippedUpdateVersion(version: String) {
        skippedUpdateVersion.value = version
        prefs.edit().putString(KEY_SKIPPED_UPDATE_VERSION, version).apply()
    }

    /** "" once the notes for the version have been shown or found missing; see [pendingWhatsNew]. */
    fun setPendingWhatsNew(version: String) {
        pendingWhatsNew.value = version
        prefs.edit().putString(KEY_PENDING_WHATS_NEW, version).apply()
    }

    fun setPauseListeningHistory(value: Boolean) {
        pauseListeningHistory.value = value
        prefs.edit().putBoolean(KEY_PAUSE_LISTENING_HISTORY, value).apply()
    }

    fun setPauseSearchHistory(value: Boolean) {
        pauseSearchHistory.value = value
        prefs.edit().putBoolean(KEY_PAUSE_SEARCH_HISTORY, value).apply()
    }

    fun setBlockScreenshots(value: Boolean) {
        blockScreenshots.value = value
        prefs.edit().putBoolean(KEY_BLOCK_SCREENSHOTS, value).apply()
    }

    fun setHideExplicit(value: Boolean) {
        hideExplicit.value = value
        prefs.edit().putBoolean(KEY_HIDE_EXPLICIT, value).apply()
    }

    fun setHideAiMusic(value: Boolean) {
        hideAiMusic.value = value
        prefs.edit().putBoolean(KEY_HIDE_AI_MUSIC, value).apply()
    }

    fun setHideLikelyAiMusic(value: Boolean) {
        hideLikelyAiMusic.value = value
        prefs.edit().putBoolean(KEY_HIDE_LIKELY_AI_MUSIC, value).apply()
    }

    fun setResumeOnBluetooth(value: Boolean) {
        resumeOnBluetooth.value = value
        prefs.edit().putBoolean(KEY_RESUME_ON_BLUETOOTH, value).apply()
    }

    fun setKeepScreenOnInPlayer(value: Boolean) {
        keepScreenOnInPlayer.value = value
        prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON_IN_PLAYER, value).apply()
    }

    /**
     * [value] as typed, trimmed; "" turns the proxy off. Takes effect for
     * the next connection made, see [com.music.bitchord.data.NetworkProxy.set].
     */
    fun setNetworkProxy(value: String) {
        val address = value.trim()
        networkProxy.value = address
        prefs.edit().putString(KEY_NETWORK_PROXY, address).apply()
        com.music.bitchord.data.NetworkProxy.set(address)
    }

    fun setLyricsTranslator(value: LyricsTranslation.Provider) {
        lyricsTranslator.value = value
        prefs.edit().putString(KEY_LYRICS_TRANSLATOR, value.name).apply()
    }

    /** Saves [provider]'s key, and its model where it has one; a blank model is its default. */
    fun setTranslatorCredentials(provider: LyricsTranslation.Provider, apiKey: String, model: String) {
        val keyPref = translatorKeyPref(provider) ?: return
        val key = apiKey.trim()
        writeSecret(keyPref, key)
        translatorKeys.value = translatorKeys.value + (provider to key)
        translatorModelPref(provider)?.let { modelPref ->
            val name = model.trim()
            prefs.edit().putString(modelPref, name).apply()
            translatorModels.value = translatorModels.value + (provider to name)
        }
    }

    /** What lyrics are translated with right now; see [LyricsTranslation.translator]. */
    fun currentTranslator(): LyricsTranslation.Translator {
        val provider = lyricsTranslator.value
        return LyricsTranslation.Translator(
            provider = provider,
            apiKey = translatorKeys.value[provider].orEmpty(),
            model = translatorModels.value[provider].orEmpty(),
        )
    }

    private fun translatorKeyPref(provider: LyricsTranslation.Provider): String? = when (provider) {
        LyricsTranslation.Provider.GOOGLE -> null
        LyricsTranslation.Provider.DEEPL -> KEY_TRANSLATOR_KEY_DEEPL
        LyricsTranslation.Provider.OPENAI -> KEY_TRANSLATOR_KEY_OPENAI
        LyricsTranslation.Provider.CLAUDE -> KEY_TRANSLATOR_KEY_CLAUDE
        LyricsTranslation.Provider.GEMINI -> KEY_TRANSLATOR_KEY_GEMINI
    }

    private fun translatorModelPref(provider: LyricsTranslation.Provider): String? = when (provider) {
        LyricsTranslation.Provider.GOOGLE, LyricsTranslation.Provider.DEEPL -> null
        LyricsTranslation.Provider.OPENAI -> KEY_TRANSLATOR_MODEL_OPENAI
        LyricsTranslation.Provider.CLAUDE -> KEY_TRANSLATOR_MODEL_CLAUDE
        LyricsTranslation.Provider.GEMINI -> KEY_TRANSLATOR_MODEL_GEMINI
    }

    fun setShowListenTogetherButton(value: Boolean) {
        showListenTogetherButton.value = value
        prefs.edit().putBoolean(KEY_LISTEN_TOGETHER_BUTTON, value).apply()
    }

    fun setThemeMode(value: ThemeMode) {
        themeMode.value = value
        prefs.edit().putString(KEY_THEME, value.name).apply()
    }


    fun setHapticFeedbackEnabled(value: Boolean) {
        hapticFeedbackEnabled.value = value
        com.music.bitchord.ui.haptics.HapticSettings.enabled = value
        prefs.edit().putBoolean(KEY_HAPTIC_FEEDBACK, value).apply()
    }

    fun setBedsideDimmed(value: Boolean) {
        bedsideDimmed.value = value
        prefs.edit().putBoolean(KEY_BEDSIDE_DIMMED, value).apply()
    }

    fun setReduceAnimation(value: Boolean) {
        reduceAnimation.value = value
        if (value) highPerformanceMode.value = false
        refreshDynamicBlur()
        val editor = prefs.edit().putBoolean(KEY_REDUCE_ANIMATION, value)
        if (value) editor.putBoolean(KEY_HIGH_PERFORMANCE_MODE, false)
        editor.apply()
    }

    fun setOnboardingComplete() {
        onboardingComplete.value = true
        prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETE, true).apply()
    }

    fun setStopOnTaskRemoved(value: Boolean) {
        stopOnTaskRemoved.value = value
        prefs.edit().putBoolean(KEY_STOP_ON_TASK_REMOVED, value).apply()
    }

    fun setHideVolumeBar(value: Boolean) {
        hideVolumeBar.value = value
        prefs.edit().putBoolean(KEY_HIDE_VOLUME_BAR, value).apply()
    }

    fun setHideStatusBarInPlayer(value: Boolean) {
        hideStatusBarInPlayer.value = value
        prefs.edit().putBoolean(KEY_HIDE_STATUS_BAR_IN_PLAYER, value).apply()
    }

    fun setHideSongStatus(value: Boolean) {
        hideSongStatus.value = value
        prefs.edit().putBoolean(KEY_HIDE_SONG_STATUS, value).apply()
    }

    fun setHideLyricsPreview(value: Boolean) {
        hideLyricsPreview.value = value
        prefs.edit().putBoolean(KEY_HIDE_LYRICS_PREVIEW, value).apply()
    }

    fun setLyricsCardLogo(value: Boolean) {
        lyricsCardLogo.value = value
        prefs.edit().putBoolean(KEY_LYRICS_CARD_LOGO, value).apply()
    }

    fun setColorOsLockScreenLyrics(value: Boolean) {
        colorOsLockScreenLyrics.value = value
        prefs.edit().putBoolean(KEY_COLOROS_LOCK_SCREEN_LYRICS, value).apply()
    }

    fun setShowQueueHistory(value: Boolean) {
        showQueueHistory.value = value
        prefs.edit().putBoolean(KEY_SHOW_QUEUE_HISTORY, value).apply()
    }

    fun setSwipeToPlayNext(value: Boolean) {
        swipeToPlayNext.value = value
        prefs.edit().putBoolean(KEY_SWIPE_TO_PLAY_NEXT, value).apply()
    }

    fun setDontRepeatSuggestions(value: Boolean) {
        dontRepeatSuggestions.value = value
        prefs.edit().putBoolean(KEY_DONT_REPEAT_SUGGESTIONS, value).apply()
    }

    fun setPreferMusicOnly(value: Boolean) {
        preferMusicOnly.value = value
        prefs.edit().putBoolean(KEY_PREFER_MUSIC_ONLY, value).apply()
    }

    fun setHideRecents(value: Boolean) {
        hideRecents.value = value
        prefs.edit().putBoolean(KEY_HIDE_RECENTS, value).apply()
    }

    fun setHideHomeVideos(value: Boolean) {
        hideHomeVideos.value = value
        prefs.edit().putBoolean(KEY_HIDE_HOME_VIDEOS, value).apply()
    }

    fun setHideTopPicks(value: Boolean) {
        hideTopPicks.value = value
        prefs.edit().putBoolean(KEY_HIDE_TOP_PICKS, value).apply()
    }

    fun setHideHomeMoods(value: Boolean) {
        hideHomeMoods.value = value
        prefs.edit().putBoolean(KEY_HIDE_HOME_MOODS, value).apply()
    }

    fun setSquareVideoThumbnails(value: Boolean) {
        squareVideoThumbnails.value = value
        VideoThumbnails.square = value
        prefs.edit().putBoolean(KEY_SQUARE_VIDEO_THUMBNAILS, value).apply()
    }

    fun setSmartVersionAlignment(value: Boolean) {
        smartVersionAlignment.value = value
        prefs.edit().putBoolean(KEY_SMART_VERSION_ALIGNMENT, value).apply()
    }

    fun setDisableBlendEffects(value: Boolean) {
        disableBlendEffects.value = value
        prefs.edit().putBoolean(KEY_DISABLE_BLEND_EFFECTS, value).apply()
    }

    fun setReduceDynamicBlur(value: Boolean) {
        reduceDynamicBlurSetting.value = value
        if (value) highPerformanceMode.value = false
        refreshDynamicBlur()
        val editor = prefs.edit().putBoolean(KEY_REDUCE_BLUR, value)
        if (value) editor.putBoolean(KEY_HIGH_PERFORMANCE_MODE, false)
        editor.apply()
    }

    fun setLiquidGlass(value: Boolean) {
        liquidGlass.value = value
        prefs.edit().putBoolean(KEY_LIQUID_GLASS, value).apply()
    }

    fun setGlassPerformance(value: Boolean) {
        glassPerformance.value = value
        prefs.edit().putBoolean(KEY_GLASS_PERFORMANCE, value).apply()
    }

    fun setProgressiveBlur(value: Boolean) {
        progressiveBlur.value = value
        prefs.edit().putBoolean(KEY_PROGRESSIVE_BLUR, value).apply()
    }

    fun setLiquidGlassHaptics(value: Boolean) {
        liquidGlassHaptics.value = value
        prefs.edit().putBoolean(KEY_LIQUID_GLASS_HAPTICS, value).apply()
    }

    fun setHighPerformanceMode(value: Boolean) {
        highPerformanceMode.value = value
        if (value) {
            reduceAnimation.value = false
            reduceDynamicBlurSetting.value = false
        }
        refreshDynamicBlur()
        val editor = prefs.edit().putBoolean(KEY_HIGH_PERFORMANCE_MODE, value)
        if (value) {
            editor.putBoolean(KEY_REDUCE_ANIMATION, false)
            editor.putBoolean(KEY_REDUCE_BLUR, false)
        }
        editor.apply()
    }

    fun setPerformanceRefreshRate(value: Int) {
        val normalized = normalizePerformanceRefreshRate(value)
        performanceRefreshRate.value = normalized
        prefs.edit().putInt(KEY_PERFORMANCE_REFRESH_RATE, normalized).apply()
    }

    fun setLyricsBlur(value: Boolean) {
        lyricsBlur.value = value
        prefs.edit().putBoolean(KEY_LYRICS_BLUR, value).apply()
    }

    fun setRomanizedLyrics(value: Boolean) {
        romanizedLyrics.value = value
        prefs.edit().putBoolean(KEY_ROMANIZED_LYRICS, value).apply()
    }

    fun setLyricsOffsetMs(value: Int) {
        val normalized = value.coerceIn(MIN_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)
        if (lyricsOffsetMs.value == normalized) return
        lyricsOffsetMs.value = normalized
        prefs.edit().putInt(KEY_LYRICS_OFFSET_MS, normalized).apply()
    }

    /** Blank restores "follow the app language"; see [translationLanguage]. */
    fun setTranslationLanguage(value: String) {
        translationLanguage.value = value
        prefs.edit().putString(KEY_TRANSLATION_LANGUAGE, value).apply()
    }

    fun setSyncedLyrics(value: Boolean) {
        syncedLyrics.value = value
        prefs.edit().putBoolean(KEY_SYNCED_LYRICS, value).apply()
    }

    fun setLyricsSources(value: Set<LyricsSource>) {
        lyricsSources.value = value
        prefs.edit()
            .putString(KEY_LYRICS_SOURCES, value.joinToString(",") { it.name })
            // Everything that was on the list this choice was made from, so a
            // later build can tell a source the user turned off from one they
            // have never been shown. See [readLyricsSources].
            .putString(KEY_LYRICS_SOURCES_SEEN, LyricsSource.offered.joinToString(",") { it.name })
            .apply()
    }

    /**
     * Stored as a joined list of names rather than a string set: a name that
     * no longer exists — a source dropped in a later build — has to fall out
     * quietly, and the default when nothing has been saved is "all of them",
     * which a missing key and an empty set would otherwise be unable to tell
     * apart.
     *
     * A source *added* by an upgrade is enabled rather than left out. Absence
     * from a saved list is a decision only about the sources that list was
     * chosen from; a new one was never on it, so its absence says nothing, and
     * treating it as "off" would ship a source nobody could discover without
     * first going and looking for it. [KEY_LYRICS_SOURCES_SEEN] is what makes
     * the two cases distinguishable — before it existed, [LEGACY_SOURCES]
     * stands in as the list of everything there was to have an opinion about.
     */
    private fun readLyricsSources(): Set<LyricsSource> {
        val stored = prefs.getString(KEY_LYRICS_SOURCES, null)
            ?: return LyricsSource.offered.toSet()
        val chosen = stored.split(",").toSources()
        val seen = prefs.getString(KEY_LYRICS_SOURCES_SEEN, null)
            ?.split(",")?.toSources()
            ?: LEGACY_SOURCES
        return (chosen + LyricsSource.entries.filter { it !in seen }).filterNot { it.hidden }.toSet()
    }

    private fun List<String>.toSources(): Set<LyricsSource> =
        mapNotNull { name -> LyricsSource.entries.firstOrNull { it.name == name } }.toSet()

    /**
     * The sources that existed before [KEY_LYRICS_SOURCES_SEEN] was written.
     * Fixed forever: it describes what an old build could have saved, so it
     * does not grow when [LyricsSource] does.
     */
    private val LEGACY_SOURCES = setOf(
        LyricsSource.LYRICS_PLUS,
        LyricsSource.PAXSENIX,
        LyricsSource.BETTER_LYRICS,
        LyricsSource.SIMP_MUSIC,
        LyricsSource.KUGOU,
        LyricsSource.LRCLIB,
        LyricsSource.MUSIXMATCH,
        LyricsSource.GENIUS,
    )

    fun setLyricsSourceOrder(value: List<LyricsSource>) {
        lyricsSourceOrder.value = value
        prefs.edit().putString(KEY_LYRICS_SOURCE_ORDER, value.joinToString(",") { it.name }).apply()
    }

    /**
     * A named source dropped from the stored order — an upgrade removed or
     * hid it since it was saved — falls out on read; one added since slots in
     * after its declared neighbour (see [LyricsSource.ordered]), so a fresh
     * install and an upgraded one agree on where a new source lands until the
     * user says otherwise.
     */
    private fun readLyricsSourceOrder(): List<LyricsSource> {
        val stored = prefs.getString(KEY_LYRICS_SOURCE_ORDER, null)
            ?: return LyricsSource.offered
        val saved = stored.split(",")
            .mapNotNull { name -> LyricsSource.entries.firstOrNull { it.name == name } }
        return LyricsSource.ordered(saved)
    }

    fun setPrioritizeSyllableSync(value: Boolean) {
        prioritizeSyllableSync.value = value
        prefs.edit().putBoolean(KEY_PRIORITIZE_SYLLABLE_SYNC, value).apply()
    }

    fun setPaxSenixApiKey(value: String) {
        val normalized = com.music.bitchord.data.lyrics.normalizePaxSenixApiKey(value)
        paxSenixApiKey.value = normalized
        writeSecret(KEY_PAXSENIX_API_KEY, normalized)
        com.music.bitchord.data.lyrics.PaxSenix.setApiKey(normalized)
    }

    /**
     * Puts the source list, its order and [prioritizeSyllableSync] back the
     * way a fresh install finds them. [syncedLyrics] itself is left alone —
     * this is "start over on *which* lyrics", not "turn lyrics off".
     */
    fun resetLyricsSourceSettings() {
        setLyricsSources(LyricsSource.offered.toSet())
        setLyricsSourceOrder(LyricsSource.offered)
        setPrioritizeSyllableSync(false)
    }

    fun setAnimatedCanvas(value: Boolean) {
        animatedCanvas.value = value
        prefs.edit().putBoolean(KEY_ANIMATED_CANVAS, value).apply()
    }

    fun setDisableArtistVideo(value: Boolean) {
        disableArtistVideo.value = value
        prefs.edit().putBoolean(KEY_DISABLE_ARTIST_VIDEO, value).apply()
    }

    fun setCanvasOverCellular(value: Boolean) {
        canvasOverCellular.value = value
        prefs.edit().putBoolean(KEY_CANVAS_OVER_CELLULAR, value).apply()
    }

    fun setSpotifyCanvasAutoHide(value: Boolean) {
        spotifyCanvasAutoHide.value = value
        prefs.edit().putBoolean(KEY_SPOTIFY_CANVAS_AUTO_HIDE, value).apply()
    }

    fun setPrioritizeSpotifyCanvas(value: Boolean) {
        prioritizeSpotifyCanvas.value = value
        prefs.edit().putBoolean(KEY_PRIORITIZE_SPOTIFY_CANVAS, value).apply()
    }

    fun setSignatureApiEnabled(value: Boolean) {
        signatureApiEnabled.value = value
        prefs.edit().putBoolean(KEY_SIGNATURE_API_ENABLED, value).apply()
    }

    /** Normalizes (trim + strip trailing slash); blank forgets the provider. */
    fun setSignatureApiUrl(value: String) {
        val normalized = normalizeSignatureApiUrl(value)
        signatureApiUrl.value = normalized
        prefs.edit().putString(KEY_SIGNATURE_API_URL, normalized).apply()
    }

    fun setFullBleedArtwork(value: Boolean) {
        fullBleedArtwork.value = value
        prefs.edit().putBoolean(KEY_FULL_BLEED_ARTWORK, value).apply()
    }

    fun setFullBleedDetailArtwork(value: Boolean) {
        fullBleedDetailArtwork.value = value
        prefs.edit().putBoolean(KEY_FULL_BLEED_DETAIL_ARTWORK, value).apply()
    }

    fun setShowTotalDuration(value: Boolean) {
        showTotalDuration.value = value
        prefs.edit().putBoolean(KEY_SHOW_TOTAL_DURATION, value).apply()
    }

    fun setWaveformSeekBar(value: Boolean) {
        waveformSeekBar.value = value
        prefs.edit().putBoolean(KEY_WAVEFORM_SEEK_BAR, value).apply()
    }

    fun setLikeAnimation(value: Boolean) {
        likeAnimation.value = value
        prefs.edit().putBoolean(KEY_LIKE_ANIMATION, value).apply()
    }

    fun setPlayerTheme(value: PlayerTheme) {
        playerTheme.value = value
        prefs.edit().putString(KEY_PLAYER_THEME, value.name).apply()
    }

    fun setLastPlayerScreen(value: LastPlayerScreen) {
        if (lastPlayerScreen.value == value) return
        lastPlayerScreen.value = value
        prefs.edit().putString(KEY_LAST_PLAYER_SCREEN, value.name).apply()
    }

    /**
     * Clamped to [DEFAULT_CACHE_LIMIT_BYTES]..[MAX_CACHE_LIMIT_BYTES] — the floor is the default, not zero.
     * Anything past [MAX_CACHE_LIMIT_BYTES] is [UNLIMITED_CACHE_LIMIT_BYTES].
     */
    fun setAudioCacheLimitBytes(value: Long) {
        val clamped = clampCacheLimit(value)
        audioCacheLimitBytes.value = clamped
        prefs.edit().putLong(KEY_CACHE_LIMIT, clamped).apply()
    }

    private fun clampCacheLimit(value: Long): Long =
        if (value > MAX_CACHE_LIMIT_BYTES) UNLIMITED_CACHE_LIMIT_BYTES
        else value.coerceAtLeast(DEFAULT_CACHE_LIMIT_BYTES)

    fun setShowCacheFolder(value: Boolean) {
        showCacheFolder.value = value
        prefs.edit().putBoolean(KEY_SHOW_CACHE_FOLDER, value).apply()
    }

    fun setLastfmEnabled(value: Boolean) {
        lastfmEnabled.value = value
        prefs.edit().putBoolean(KEY_LASTFM_ENABLED, value).apply()
    }

    fun setLastfmUsername(value: String) {
        lastfmUsername.value = value
        prefs.edit().putString(KEY_LASTFM_USERNAME, value).apply()
    }

    fun setLastfmSessionKey(value: String) {
        lastfmSessionKey.value = value
        writeSecret(KEY_LASTFM_SESSION_KEY, value)
        // Disconnecting is a sign-out: the listens waiting to be delivered
        // belong to the account that just left and must not be sent under the
        // next one, nor left on disk for it to find.
        // (Ported from BitChord, github.com/kushagrasinghx/BitChord, GPL-3.0.)
        if (value.isBlank()) ScrobbleRetry.clearLastFm()
    }

    fun setLastfmApiKey(value: String) {
        lastfmApiKey.value = value
        writeSecret(KEY_LASTFM_API_KEY, value)
    }

    fun setLastfmSecret(value: String) {
        lastfmSecret.value = value
        writeSecret(KEY_LASTFM_SECRET, value)
    }

    fun setLastfmEndpoint(value: String) {
        lastfmEndpoint.value = value
        prefs.edit().putString(KEY_LASTFM_ENDPOINT, value).apply()
    }

    fun setSpotifySpdcToken(value: String) {
        spotifySpdcToken.value = value
        writeSecret(KEY_SPOTIFY_SPDC_TOKEN, value)
        SpotifyToken.invalidate()
    }

    fun setTidalSession(token: String, userId: String, countryCode: String) {
        tidalToken.value = token
        tidalUserId.value = userId
        tidalCountryCode.value = countryCode
        writeSecret(KEY_TIDAL_TOKEN, token)
        prefs.edit()
            .putString(KEY_TIDAL_USER_ID, userId)
            .putString(KEY_TIDAL_COUNTRY_CODE, countryCode)
            .apply()
    }

    fun clearTidalSession() {
        tidalToken.value = ""
        tidalUserId.value = ""
        tidalCountryCode.value = ""
        writeSecret(KEY_TIDAL_TOKEN, "")
        prefs.edit()
            .remove(KEY_TIDAL_USER_ID)
            .remove(KEY_TIDAL_COUNTRY_CODE)
            .apply()
    }

    fun setMonochromeServers(servers: List<String>) {
        monochromeServers.value = servers
        prefs.edit().putStringSet(KEY_MONOCHROME_SERVERS, servers.toSet()).apply()
    }

    fun setLastfmScrobbleEnabled(value: Boolean) {
        lastfmScrobbleEnabled.value = value
        if (!value) lastfmNowPlaying.value = false
        prefs.edit()
            .putBoolean(KEY_LASTFM_SCROBBLE_ENABLED, value)
            .putBoolean(KEY_LASTFM_NOW_PLAYING, if (value) lastfmNowPlaying.value else false)
            .apply()
    }

    fun setLastfmNowPlaying(value: Boolean) {
        if (!lastfmScrobbleEnabled.value && value) return
        lastfmNowPlaying.value = value
        prefs.edit().putBoolean(KEY_LASTFM_NOW_PLAYING, value).apply()
    }

    fun setOutputPcmMode(value: OutputPcmMode) {
        outputPcmMode.value = value
        prefs.edit().putString(KEY_OUTPUT_PCM_MODE, value.name).apply()
    }

    fun setPreferUsbDac(value: Boolean) {
        preferUsbDac.value = value
        prefs.edit().putBoolean(KEY_PREFER_USB_DAC, value).apply()
    }

    fun setBitPerfectMode(value: BitPerfectMode) {
        bitPerfectMode.value = value
        prefs.edit().putString(KEY_BIT_PERFECT_MODE, value.name).apply()
    }

    fun setUsbAllowFixedVolume(value: Boolean) {
        usbAllowFixedVolume.value = value
        prefs.edit().putBoolean(KEY_USB_ALLOW_FIXED_VOLUME, value).apply()
    }

    fun setBitPerfectSoftVolume(value: Boolean) {
        bitPerfectSoftVolume.value = value
        prefs.edit().putBoolean(KEY_BIT_PERFECT_SOFT_VOLUME, value).apply()
    }

    fun setConvertForLimitedDac(value: Boolean) {
        convertForLimitedDac.value = value
        prefs.edit().putBoolean(KEY_CONVERT_FOR_LIMITED_DAC, value).apply()
    }

    fun setLoudnessOffOnSpeaker(value: Boolean) {
        loudnessOffOnSpeaker.value = value
        prefs.edit().putBoolean(KEY_LOUDNESS_OFF_ON_SPEAKER, value).apply()
    }

    fun setLoudnessNormalization(value: Boolean) {
        loudnessNormalization.value = value
        prefs.edit().putBoolean(KEY_LOUDNESS_NORMALIZATION, value).apply()
    }

    fun setExportDownloads(value: Boolean) {
        exportDownloads.value = value
        prefs.edit().putBoolean(KEY_EXPORT_DOWNLOADS, value).apply()
    }

    fun setSyncDownloadedPlaylists(value: Boolean) {
        syncDownloadedPlaylists.value = value
        prefs.edit().putBoolean(KEY_SYNC_DOWNLOADED_PLAYLISTS, value).apply()
    }

    fun setDownloadLikedSongs(value: Boolean) {
        downloadLikedSongs.value = value
        prefs.edit().putBoolean(KEY_DOWNLOAD_LIKED_SONGS, value).apply()
    }

    fun setLastfmPrimaryArtistOnly(value: Boolean) {
        lastfmPrimaryArtistOnly.value = value
        prefs.edit().putBoolean(KEY_LASTFM_PRIMARY_ARTIST_ONLY, value).apply()
    }

    fun setScrobbleMinDuration(value: Int) {
        scrobbleMinDuration.value = value
        prefs.edit().putInt(KEY_SCROBBLE_MIN_DURATION, value).apply()
    }

    fun setScrobbleDelayPercent(value: Float) {
        scrobbleDelayPercent.value = value
        prefs.edit().putFloat(KEY_SCROBBLE_DELAY_PERCENT, value).apply()
    }

    fun setScrobbleDelaySeconds(value: Int) {
        scrobbleDelaySeconds.value = value
        prefs.edit().putInt(KEY_SCROBBLE_DELAY_SECONDS, value).apply()
    }

    fun setListenBrainzEnabled(value: Boolean) {
        listenBrainzEnabled.value = value
        prefs.edit().putBoolean(KEY_LISTENBRAINZ_ENABLED, value).apply()
    }

    fun setListenBrainzToken(value: String) {
        listenBrainzToken.value = value
        writeSecret(KEY_LISTENBRAINZ_TOKEN, value)
        if (value.isBlank()) ScrobbleRetry.clearListenBrainz()
    }

    fun setListenBrainzPrimaryArtistOnly(value: Boolean) {
        listenBrainzPrimaryArtistOnly.value = value
        prefs.edit().putBoolean(KEY_LISTENBRAINZ_PRIMARY_ARTIST_ONLY, value).apply()
    }

    /** Writes through to the encrypted store; pass "" to disconnect. */
    fun setDiscordToken(value: String) {
        discordToken.value = value
        authStore.discordToken = value.ifEmpty { null }
    }

    fun setDiscordAccount(username: String, name: String, avatar: String?) {
        discordUsername.value = username
        discordName.value = name
        discordAvatar.value = avatar.orEmpty()
        prefs.edit()
            .putString(KEY_DISCORD_USERNAME, username)
            .putString(KEY_DISCORD_NAME, name)
            .putString(KEY_DISCORD_AVATAR, avatar.orEmpty())
            .apply()
    }

    fun setDiscordRpcEnabled(value: Boolean) {
        discordRpcEnabled.value = value
        prefs.edit().putBoolean(KEY_DISCORD_RPC_ENABLED, value).apply()
    }

    fun setDiscordUseDetails(value: Boolean) {
        discordUseDetails.value = value
        prefs.edit().putBoolean(KEY_DISCORD_USE_DETAILS, value).apply()
    }

    fun setDiscordShowAudioQuality(value: Boolean) {
        discordShowAudioQuality.value = value
        prefs.edit().putBoolean(KEY_DISCORD_SHOW_AUDIO_QUALITY, value).apply()
    }

    fun setDiscordAdvancedMode(value: Boolean) {
        discordAdvancedMode.value = value
        prefs.edit().putBoolean(KEY_DISCORD_ADVANCED_MODE, value).apply()
    }

    fun setDiscordStatus(value: String) {
        discordStatus.value = value
        prefs.edit().putString(KEY_DISCORD_STATUS, value).apply()
    }

    fun setDiscordActivityType(value: String) {
        discordActivityType.value = value
        prefs.edit().putString(KEY_DISCORD_ACTIVITY_TYPE, value).apply()
    }

    fun setDiscordActivityName(value: String) {
        discordActivityName.value = value
        prefs.edit().putString(KEY_DISCORD_ACTIVITY_NAME, value).apply()
    }

    fun setDiscordButton1Text(value: String) {
        discordButton1Text.value = value
        prefs.edit().putString(KEY_DISCORD_BUTTON_1_TEXT, value).apply()
    }

    fun setDiscordButton1Visible(value: Boolean) {
        discordButton1Visible.value = value
        prefs.edit().putBoolean(KEY_DISCORD_BUTTON_1_VISIBLE, value).apply()
    }

    fun setDiscordButton2Text(value: String) {
        discordButton2Text.value = value
        prefs.edit().putString(KEY_DISCORD_BUTTON_2_TEXT, value).apply()
    }

    fun setDiscordButton2Visible(value: Boolean) {
        discordButton2Visible.value = value
        prefs.edit().putBoolean(KEY_DISCORD_BUTTON_2_VISIBLE, value).apply()
    }

    fun setDiscordInfoDismissed(value: Boolean) {
        discordInfoDismissed.value = value
        prefs.edit().putBoolean(KEY_DISCORD_INFO_DISMISSED, value).apply()
    }

    fun setReplayGenres(value: Boolean) {
        replayGenres.value = value
        prefs.edit().putBoolean(KEY_REPLAY_GENRES, value).apply()
    }

    fun setFilterNonMusicAudio(value: Boolean) {
        filterNonMusicAudio.value = value
        prefs.edit().putBoolean(KEY_FILTER_NON_MUSIC_AUDIO, value).apply()
    }

    fun setLocalMusicSort(value: LocalMusicSort) {
        localMusicSort.value = value
        prefs.edit().putString(KEY_LOCAL_MUSIC_SORT, value.name).apply()
    }

    fun setDownloadedMusicSort(value: LocalMusicSort) {
        downloadedMusicSort.value = value
        prefs.edit().putString(KEY_DOWNLOADED_MUSIC_SORT, value.name).apply()
    }

    fun setLibrarySort(value: LibrarySort) {
        librarySort.value = value
        prefs.edit().putString(KEY_LIBRARY_SORT, value.name).apply()
    }

    fun setDetailSongSort(browseId: String, value: SongSort) {
        detailSongSorts.value = detailSongSorts.value + (browseId to value)
        prefs.edit().putString(
            KEY_DETAIL_SONG_SORTS,
            detailSongSorts.value.entries.joinToString(",") { (id, sort) -> "$id=${sort.name}" },
        ).apply()
    }

    fun setLocalMusicViewType(value: LibraryViewType) {
        localMusicViewType.value = value
        prefs.edit().putString(KEY_LOCAL_MUSIC_VIEW_TYPE, value.name).apply()
    }

    fun setDownloadedMusicViewType(value: LibraryViewType) {
        downloadedMusicViewType.value = value
        prefs.edit().putString(KEY_DOWNLOADED_MUSIC_VIEW_TYPE, value.name).apply()
    }

    fun setLocalMusicFolderUri(value: String) {
        localMusicFolderUri.value = value
        prefs.edit().putString(KEY_LOCAL_MUSIC_FOLDER_URI, value).apply()
    }

    fun setWebDavUrl(value: String) {
        val normalized = value.trim().trimEnd('/')
        webdavUrl.value = normalized
        prefs.edit().putString(KEY_WEBDAV_URL, normalized).apply()
        publishWebDavAuth()
    }

    fun setWebDavUsername(value: String) {
        val normalized = value.trim()
        webdavUsername.value = normalized
        prefs.edit().putString(KEY_WEBDAV_USERNAME, normalized).apply()
        publishWebDavAuth()
    }

    /** Writes through to the encrypted store; pass "" to forget. */
    fun setWebDavPassword(value: String) {
        webdavPassword.value = value
        authStore.webdavPassword = value.ifEmpty { null }
        publishWebDavAuth()
    }

    fun clearWebDav() {
        setWebDavUrl("")
        setWebDavUsername("")
        setWebDavPassword("")
    }

    fun setSmbHost(value: String) {
        val normalized = value.trim()
        smbHost.value = normalized
        prefs.edit().putString(KEY_SMB_HOST, normalized).apply()
        publishSmbAuth()
    }

    fun setSmbShare(value: String) {
        val normalized = value.trim().trim('/')
        smbShare.value = normalized
        prefs.edit().putString(KEY_SMB_SHARE, normalized).apply()
        publishSmbAuth()
    }

    fun setSmbBasePath(value: String) {
        val normalized = value.trim().trim('/')
        smbBasePath.value = normalized
        prefs.edit().putString(KEY_SMB_BASE_PATH, normalized).apply()
        publishSmbAuth()
    }

    fun setSmbUsername(value: String) {
        val normalized = value.trim()
        smbUsername.value = normalized
        prefs.edit().putString(KEY_SMB_USERNAME, normalized).apply()
        publishSmbAuth()
    }

    /** Writes through to the encrypted store; pass "" to forget. */
    fun setSmbPassword(value: String) {
        smbPassword.value = value
        authStore.smbPassword = value.ifEmpty { null }
        publishSmbAuth()
    }

    fun clearSmb() {
        setSmbHost("")
        setSmbShare("")
        setSmbBasePath("")
        setSmbUsername("")
        setSmbPassword("")
    }

    /**
     * Saves a Jellyfin login. The session from the last one is dropped, and
     * the next listing signs in. Normally reached through
     * JellyfinRepository.save, which also signs the old session out.
     */
    fun setJellyfinServer(url: String, username: String, password: String) {
        val normalizedUrl = url.trim().trimEnd('/')
        val normalizedUser = username.trim()
        jellyfinUrl.value = normalizedUrl
        jellyfinUsername.value = normalizedUser
        jellyfinPassword.value = password
        prefs.edit()
            .putString(KEY_JELLYFIN_URL, normalizedUrl)
            .putString(KEY_JELLYFIN_USERNAME, normalizedUser)
            .apply()
        writeSecret(KEY_JELLYFIN_PASSWORD, password)
        setJellyfinSession("", "")
    }

    /** The session a sign-in returned, or blanks to drop it. The token goes to the encrypted store. */
    fun setJellyfinSession(userId: String, token: String) {
        jellyfinUserId.value = userId
        jellyfinToken = token
        prefs.edit().putString(KEY_JELLYFIN_USER_ID, userId).apply()
        writeSecret(KEY_JELLYFIN_TOKEN, token)
        publishJellyfinAuth()
    }

    fun clearJellyfin() = setJellyfinServer("", "", "")

    /**
     * The device id Jellyfin knows this install and [username] by; see
     * JellyfinConfig.deviceId. The install half is made once and kept.
     */
    fun jellyfinDeviceId(username: String = jellyfinUsername.value): String {
        val install = prefs.getString(KEY_JELLYFIN_INSTALL_ID, null)
            ?: java.util.UUID.randomUUID().toString().also {
                prefs.edit().putString(KEY_JELLYFIN_INSTALL_ID, it).apply()
            }
        return com.music.bitchord.data.jellyfin.JellyfinConfig.deviceId(install, username)
    }

    /** Saves a Subsonic login, starting over with token sign-in. */
    fun setSubsonicServer(url: String, username: String, password: String) {
        val normalizedUrl = url.trim().trimEnd('/')
        val normalizedUser = username.trim()
        subsonicUrl.value = normalizedUrl
        subsonicUsername.value = normalizedUser
        subsonicPassword.value = password
        subsonicPlainPassword.value = false
        prefs.edit()
            .putString(KEY_SUBSONIC_URL, normalizedUrl)
            .putString(KEY_SUBSONIC_USERNAME, normalizedUser)
            .putBoolean(KEY_SUBSONIC_PLAIN_PASSWORD, false)
            .apply()
        writeSecret(KEY_SUBSONIC_PASSWORD, password)
        publishSubsonicAuth()
    }

    /** Records that the server turned token sign-in down; see SubsonicAuth.plainPassword. */
    fun setSubsonicPlainPassword(value: Boolean) {
        if (subsonicPlainPassword.value == value) return
        subsonicPlainPassword.value = value
        prefs.edit().putBoolean(KEY_SUBSONIC_PLAIN_PASSWORD, value).apply()
        publishSubsonicAuth()
    }

    fun clearSubsonic() = setSubsonicServer("", "", "")

    /**
     * Reads a credential from the encrypted store, moving it there first if an
     * older build left it in the plain settings file. That file is in Android's
     * cloud backup and device transfer; the encrypted store is in neither.
     */
    private fun readSecret(key: String): String {
        val legacy = prefs.getString(key, null)
        if (legacy != null) {
            if (legacy.isNotEmpty()) authStore.setSecret(key, legacy)
            prefs.edit().remove(key).apply()
            return legacy
        }
        return authStore.secret(key).orEmpty()
    }

    private fun writeSecret(key: String, value: String) {
        authStore.setSecret(key, value)
        if (prefs.contains(key)) prefs.edit().remove(key).apply()
    }

    private fun publishSmbAuth() {
        if (!this::prefs.isInitialized || !this::authStore.isInitialized) return
        com.music.bitchord.data.smb.SmbAuth.update(
            smbHost.value,
            smbShare.value,
            smbBasePath.value,
            smbUsername.value,
            smbPassword.value,
        )
    }

    private fun publishWebDavAuth() {
        if (!this::prefs.isInitialized || !this::authStore.isInitialized) return
        com.music.bitchord.data.webdav.WebDavAuth.update(
            webdavUrl.value,
            webdavUsername.value,
            webdavPassword.value,
        )
    }

    private fun publishJellyfinAuth() {
        if (!this::prefs.isInitialized || !this::authStore.isInitialized) return
        // Installed here so a stream or a cover can sign in again on its own,
        // with the password only this object holds. See JellyfinAuth.refresh.
        com.music.bitchord.data.mediaserver.JellyfinAuth.signIn =
            com.music.bitchord.data.jellyfin.JellyfinRepository::signIn
        com.music.bitchord.data.mediaserver.JellyfinAuth.update(
            jellyfinUrl.value,
            jellyfinToken,
            // No install id is minted for someone who never set Jellyfin up.
            if (jellyfinUrl.value.isBlank()) "" else jellyfinDeviceId(),
            BuildConfig.VERSION_NAME,
        )
    }

    private fun publishSubsonicAuth() {
        if (!this::prefs.isInitialized || !this::authStore.isInitialized) return
        com.music.bitchord.data.mediaserver.SubsonicAuth.update(
            subsonicUrl.value,
            subsonicUsername.value,
            subsonicPassword.value,
            subsonicPlainPassword.value,
        )
    }

    private fun readLocalMusicSort(key: String): LocalMusicSort =
        prefs.getString(key, null)
            ?.let { saved -> LocalMusicSort.entries.firstOrNull { it.name == saved } }
            ?: LocalMusicSort.TITLE_ASC

    private fun readLibraryViewType(key: String): LibraryViewType =
        prefs.getString(key, null)
            ?.let { saved -> LibraryViewType.entries.firstOrNull { it.name == saved } }
            ?: LibraryViewType.LIST

    /**
     * Pins or unpins [browseId], returning whether it is pinned afterwards.
     *
     * Pinning past [MAX_PINNED_PLAYLISTS] is refused rather than evicting the
     * oldest pin: a silent swap would mean a playlist someone pinned on purpose
     * disappears from the row without them ever having touched it, the moment
     * they pin a sixth. Unpinning always succeeds.
     */
    fun togglePinnedPlaylist(browseId: String): Boolean {
        val current = pinnedPlaylists.value
        val updated = when {
            browseId in current -> current - browseId
            current.size >= MAX_PINNED_PLAYLISTS -> return false
            else -> current + browseId
        }
        pinnedPlaylists.value = updated
        prefs.edit().putString(KEY_PINNED_PLAYLISTS, updated.joinToString(",")).apply()
        return browseId in updated
    }

    /** Applies [change] to [playlistTags] and keeps the result. */
    fun updatePlaylistTags(change: (PlaylistTags) -> PlaylistTags) {
        val current = playlistTags.value
        val updated = change(current)
        if (updated == current) return
        playlistTags.value = updated
        prefs.edit().putString(KEY_PLAYLIST_TAGS, updated.encode()).apply()
    }

    private fun readDetailSongSorts(): Map<String, SongSort> =
        prefs.getString(KEY_DETAIL_SONG_SORTS, null)
            ?.split(",")
            ?.mapNotNull { entry ->
                val id = entry.substringBefore('=', "")
                val sort = SongSort.entries.firstOrNull { it.name == entry.substringAfter('=', "") }
                if (id.isBlank() || sort == null) null else id to sort
            }
            ?.toMap()
            ?: emptyMap()

    private fun readPinnedPlaylists(): List<String> {
        val stored = prefs.getString(KEY_PINNED_PLAYLISTS, null) ?: return emptyList()
        return stored.split(",").filter { it.isNotBlank() }
    }

    /** Forgets the account: token and cached profile. */
    fun clearDiscordAccount() {
        setDiscordToken("")
        setDiscordAccount("", "", null)
    }

    // ── Backup ──────────────────────────────────────────────────────────────

    /**
     * Every stored preference, for an export.
     *
     * Read off the preference file wholesale rather than assembled from the
     * flows above, so a setting added in a later build is in the backup the day
     * it is added instead of the day somebody remembers to list it here. What is
     * *left out* is therefore the part worth stating explicitly, and it is
     * [SECRETS]: an export is a file the user is about to put in Drive or a
     * chat, and a scrobbler session key or an API secret in it is a credential
     * that has left the device in plain text. Signing back in after a restore is
     * a minute; a leaked session key is not recoverable at all.
     *
     * The Discord token is not here for the same reason and one more: it never
     * reaches this file. It lives in the encrypted store — see [AuthStore] — and
     * so does the YouTube cookie, which means neither can be exported by
     * accident.
     */
    fun exportPrefs(): Map<String, Any?> {
        if (!this::prefs.isInitialized) return emptyMap()
        return prefs.all.filterKeys { it !in SECRETS && it !in DEVICE_LOCAL }
    }

    /**
     * Replaces the preference file with [values] and re-reads it.
     *
     * A replace, not a merge: a partial restore leaves a device holding half of
     * one configuration and half of another, which is the one outcome nobody
     * asked for. Keys in [SECRETS] survive untouched — they were never in the
     * file being restored from, and clearing them would sign the user out of
     * services the backup has nothing to say about.
     */
    fun importPrefs(values: Map<String, Any?>) {
        if (!this::prefs.isInitialized) return
        val kept = prefs.all.filterKeys { it in SECRETS || it in DEVICE_LOCAL }
        prefs.edit().apply {
            clear()
            val incoming = values.filterKeys { it !in SECRETS && it !in DEVICE_LOCAL }
            (kept + incoming).forEach { (key, value) ->
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is String -> putString(key, value)
                    is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> Unit
                }
            }
        }.apply()
        reload()
    }

    /**
     * Preferences an export must not carry — credentials, not configuration.
     * See [exportPrefs].
     */
    private val SECRETS = setOf(
        KEY_LASTFM_SESSION_KEY,
        KEY_LASTFM_API_KEY,
        KEY_LASTFM_SECRET,
        KEY_LISTENBRAINZ_TOKEN,
        KEY_SPOTIFY_SPDC_TOKEN,
        KEY_TIDAL_TOKEN,
        KEY_PAXSENIX_API_KEY,
        KEY_TRANSLATOR_KEY_DEEPL,
        KEY_TRANSLATOR_KEY_OPENAI,
        KEY_TRANSLATOR_KEY_CLAUDE,
        KEY_TRANSLATOR_KEY_GEMINI,
    )

    /**
     * Preferences that describe *this device* rather than this configuration,
     * and so are neither exported nor overwritten by an import.
     *
     * [Downloads][com.music.bitchord.download.Downloads] keeps its record of
     * what is saved in this same preference file, and that record is a list of
     * files on this phone's storage. Carrying it into a backup would restore a
     * folder full of tracks that are not here; clearing it on import would leave
     * the files on disk with nothing pointing at them, which is worse — the
     * Downloads page would read as empty while the space stayed used.
     */
    private val DEVICE_LOCAL = setOf(
        "downloaded_tracks",
        "downloaded_tracks_metadata",
        "downloaded_collections",
        KEY_LOCAL_MUSIC_FOLDER_URI,
        KEY_LAST_VERSION_CODE,
        KEY_ONBOARDING_COMPLETE,
        KEY_LAST_VERSION_NAME,
        KEY_PENDING_WHATS_NEW,
        KEY_NETWORK_PROXY,
    )

    const val DEFAULT_CACHE_LIMIT_BYTES = 512L * 1024 * 1024
    const val MAX_CACHE_LIMIT_BYTES = 10L * 1024 * 1024 * 1024

    /** The cache limit with no ceiling: only free storage bounds it. */
    const val UNLIMITED_CACHE_LIMIT_BYTES = Long.MAX_VALUE

    const val MIN_LYRICS_OFFSET_MS = -5_000
    const val MAX_LYRICS_OFFSET_MS = 5_000

    const val DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS = 5
    const val MIN_UPGRADE_LENGTH_SLACK_SECONDS = 0
    const val MAX_UPGRADE_LENGTH_SLACK_SECONDS = 10

    private const val DEFAULT_PERFORMANCE_REFRESH_RATE = 120

    private fun normalizePerformanceRefreshRate(value: Int): Int =
        value.takeIf { it in 50..240 } ?: DEFAULT_PERFORMANCE_REFRESH_RATE

    fun normalizeSignatureApiUrl(raw: String): String =
        raw.trim().trimEnd('/').take(500)

    private const val KEY_QUALITY_LEGACY = "audio_quality"
    private const val KEY_QUALITY_WIFI = "audio_quality_wifi"
    private const val KEY_QUALITY_CELLULAR = "audio_quality_cellular"
    private const val KEY_UPGRADE_LENGTH_SLACK_SECONDS = "upgrade_length_slack_seconds"
    private const val KEY_QUALITY_DOWNLOAD = "audio_quality_download"
    private const val KEY_ASK_DOWNLOAD_QUALITY = "ask_download_quality"
    private const val KEY_WIFI_ONLY_DOWNLOADS = "wifi_only_downloads"
    private const val KEY_EXPORT_DOWNLOADS = "export_downloads"
    private const val KEY_SYNC_DOWNLOADED_PLAYLISTS = "sync_downloaded_playlists"
    private const val KEY_DOWNLOAD_LIKED_SONGS = "download_liked_songs"
    private const val KEY_CROSSFADE = "crossfade_seconds"
    private const val KEY_SMART_FADE = "smart_fade_enabled"
    private const val KEY_AUTOMIX_PERFORMANCE_MODE = "automix_performance_mode"
    private const val KEY_SKIP_SILENCE = "skip_silence"
    private const val KEY_PAUSE_ON_ZERO_VOLUME = "pause_on_zero_volume"
    private const val KEY_OUTPUT_PCM_MODE = "output_pcm_mode"
    private const val KEY_PREFER_USB_DAC = "prefer_usb_dac"
    private const val KEY_BIT_PERFECT_MODE = "bit_perfect_mode"
    private const val KEY_USB_ALLOW_FIXED_VOLUME = "usb_allow_fixed_volume"
    private const val KEY_BIT_PERFECT_SOFT_VOLUME = "bit_perfect_soft_volume"
    private const val KEY_CONVERT_FOR_LIMITED_DAC = "convert_for_limited_dac"
    private const val KEY_LOUDNESS_NORMALIZATION = "loudness_normalization"
    private const val KEY_LOUDNESS_OFF_ON_SPEAKER = "loudness_off_on_speaker"
    private const val KEY_DOLBY_ATMOS = "dolby_atmos"
    private const val KEY_DIRECT_SOURCE_STREAM = "direct_source_stream"
    private const val KEY_SPATIAL_AUDIO = "spatial_audio"
    private const val KEY_EQ_ENABLED = "equalizer_enabled"
    private const val KEY_EQ_MODE = "equalizer_mode"
    private const val KEY_EQ_TONE_X = "equalizer_tone_x"
    private const val KEY_EQ_TONE_Y = "equalizer_tone_y"
    private const val KEY_EQ_FOCUSED = "equalizer_focused"
    private const val KEY_EQ_BALANCE = "equalizer_balance"
    private const val KEY_EQ_BANDS = "equalizer_bands"
    private const val KEY_EQ_HEADPHONE = "equalizer_headphone"
    private const val KEY_SPEED = "playback_speed"
    private const val KEY_PRESERVE_PITCH = "playback_preserve_pitch"
    private const val KEY_PITCH_SEMITONES = "playback_pitch_semitones"

    private const val KEY_EIGHT_D_ENABLED = "eight_d_enabled"
    private const val KEY_EIGHT_D_SPEED = "eight_d_speed"
    private const val KEY_EIGHT_D_DEPTH = "eight_d_depth"
    private const val KEY_EIGHT_D_REVERB = "eight_d_reverb"

    private const val KEY_REVERB_ENABLED = "reverb_enabled"
    private const val KEY_REVERB_MIX = "reverb_mix"
    private const val KEY_REVERB_ROOM_SIZE = "reverb_room_size"
    private const val KEY_REVERB_DAMPING = "reverb_damping"
    private const val KEY_REVERB_WET = "reverb_wet"
    private const val KEY_REVERB_DRY = "reverb_dry"
    private const val KEY_REVERB_WIDTH = "reverb_width"
    private const val KEY_REVERB_PRE_DELAY = "reverb_pre_delay"
    private const val KEY_REVERB_LOW_CUT = "reverb_low_cut"
    private const val KEY_REVERB_PRESET_ID = "reverb_preset_id"

    private const val KEY_VOLUME_CURVE_ENABLED = "volume_curve_enabled"
    private const val KEY_VOLUME_CURVE_LIMIT = "volume_curve_limit"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_AUTOPLAY = "autoplay"
    private const val KEY_SHUFFLE_ENABLED = "shuffle_enabled"
    private const val KEY_REPEAT_MODE = "repeat_mode"
    private const val KEY_NERD_STATS = "show_nerd_stats"
    private const val KEY_BEST_PART = "show_best_part"
    private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
    private const val KEY_SKIPPED_UPDATE_VERSION = "skipped_update_version"
    private const val KEY_LISTEN_TOGETHER_BUTTON = "show_listen_together_button"
    private const val KEY_CACHE_LIMIT = "audio_cache_limit_bytes"
    private const val KEY_REDUCE_ANIMATION = "reduce_animation"
    private const val KEY_BEDSIDE_DIMMED = "bedside_dimmed"
    private const val KEY_HAPTIC_FEEDBACK = "haptic_feedback"
    private const val KEY_ONBOARDING_COMPLETE = "onboarding_complete"
    private const val KEY_HIGH_PERFORMANCE_MODE = "high_performance_mode"
    private const val KEY_PERFORMANCE_REFRESH_RATE = "performance_refresh_rate"
    private const val KEY_STOP_ON_TASK_REMOVED = "stop_on_task_removed"
    private const val KEY_HIDE_VOLUME_BAR = "hide_volume_bar"
    private const val KEY_HIDE_STATUS_BAR_IN_PLAYER = "hide_status_bar_in_player"
    private const val KEY_HIDE_SONG_STATUS = "hide_song_status"
    private const val KEY_HIDE_LYRICS_PREVIEW = "hide_lyrics_preview"
    private const val KEY_LYRICS_CARD_LOGO = "lyrics_card_logo"
    private const val KEY_COLOROS_LOCK_SCREEN_LYRICS = "coloros_lock_screen_lyrics"
    private const val KEY_SHOW_QUEUE_HISTORY = "show_queue_history"
    private const val KEY_SWIPE_TO_PLAY_NEXT = "swipe_to_play_next"
    private const val KEY_DONT_REPEAT_SUGGESTIONS = "dont_repeat_suggestions"
    private const val KEY_PREFER_MUSIC_ONLY = "prefer_music_only"
    private const val KEY_HIDE_RECENTS = "hide_recents"
    private const val KEY_HIDE_HOME_VIDEOS = "hide_home_videos"
    private const val KEY_HIDE_TOP_PICKS = "hide_top_picks"
    private const val KEY_HIDE_HOME_MOODS = "hide_home_moods"
    private const val KEY_SPONSOR_BLOCK_ENABLED = "sponsor_block_enabled"
    private const val KEY_SPONSOR_BLOCK_SKIP_NON_MUSIC = "sponsor_block_skip_non_music"
    private const val KEY_SPONSOR_BLOCK_SKIP_SPONSORS = "sponsor_block_skip_sponsors"
    private const val KEY_SPONSOR_BLOCK_SKIP_SELF_PROMO = "sponsor_block_skip_self_promo"
    private const val KEY_SPONSOR_BLOCK_SKIP_INTRO_OUTRO = "sponsor_block_skip_intro_outro"
    private const val KEY_SPONSOR_BLOCK_SHOW_TOAST = "sponsor_block_show_toast"

    private const val KEY_SQUARE_VIDEO_THUMBNAILS = "square_video_thumbnails"
    private const val KEY_SMART_VERSION_ALIGNMENT = "smart_version_alignment"
    private const val KEY_REDUCE_BLUR = "reduce_dynamic_blur"
    private const val KEY_DISABLE_BLEND_EFFECTS = "disable_blend_effects"
    /** Only ever removed now: see [forgetOfflineSwitch]. */
    private const val KEY_RETIRED_OFFLINE_MODE = "offline_mode"
    private const val KEY_SING_METHOD = "sing_method"
    private const val KEY_SING_LEVEL = "sing_level"
    private const val KEY_LIQUID_GLASS_INTENSITY = "liquid_glass_intensity"
    const val MIN_LIQUID_GLASS_INTENSITY = 0.1f
    const val MAX_LIQUID_GLASS_INTENSITY = 1f

    fun normalizeLiquidGlassIntensity(value: Float): Float =
        value.coerceIn(MIN_LIQUID_GLASS_INTENSITY, MAX_LIQUID_GLASS_INTENSITY)

    private const val KEY_LIQUID_GLASS = "liquid_glass"
    private const val KEY_GLASS_PERFORMANCE = "glass_performance"
    private const val KEY_PROGRESSIVE_BLUR = "progressive_blur"
    private const val KEY_LIQUID_GLASS_HAPTICS = "liquid_glass_haptics"
    private const val KEY_LYRICS_BLUR = "lyrics_blur"
    private const val KEY_ROMANIZED_LYRICS = "romanized_lyrics"
    private const val KEY_LYRICS_OFFSET_MS = "lyrics_offset_ms"
    private const val KEY_TRANSLATION_LANGUAGE = "translation_language"
    private const val KEY_ANIMATED_CANVAS = "animated_canvas"
    private const val KEY_DISABLE_ARTIST_VIDEO = "disable_artist_video"
    private const val KEY_CANVAS_OVER_CELLULAR = "canvas_over_cellular"
    private const val KEY_SPOTIFY_CANVAS_AUTO_HIDE = "spotify_canvas_auto_hide"
    private const val KEY_PRIORITIZE_SPOTIFY_CANVAS = "prioritize_spotify_canvas"
    private const val KEY_SIGNATURE_API_ENABLED = "signature_api_enabled"
    private const val KEY_SIGNATURE_API_URL = "signature_api_url"
    private const val KEY_FULL_BLEED_ARTWORK = "full_bleed_artwork"
    private const val KEY_FULL_BLEED_DETAIL_ARTWORK = "full_bleed_detail_artwork"
    private const val KEY_SHOW_TOTAL_DURATION = "show_total_duration"
    private const val KEY_WAVEFORM_SEEK_BAR = "waveform_seek_bar"
    private const val KEY_LIKE_ANIMATION = "like_animation"
    private const val KEY_PLAYER_THEME = "player_theme"
    private const val KEY_LEGACY_MESH_GRADIENT = "legacy_mesh_gradient"
    private const val KEY_LAST_PLAYER_SCREEN = "last_player_screen"
    private const val KEY_SYNCED_LYRICS = "synced_lyrics"
    private const val KEY_LYRICS_SOURCES = "lyrics_sources"
    private const val KEY_LYRICS_SOURCES_SEEN = "lyrics_sources_seen"
    private const val KEY_LYRICS_SOURCE_ORDER = "lyrics_source_order"
    private const val KEY_PRIORITIZE_SYLLABLE_SYNC = "prioritize_syllable_sync"
    private const val KEY_PAXSENIX_API_KEY = "paxsenix_api_key"
    private const val KEY_REPLAY_GENRES = "replay_genres"
    private const val KEY_FILTER_NON_MUSIC_AUDIO = "filter_non_music_audio"
    private const val KEY_SHOW_CACHE_FOLDER = "show_cache_folder"
    private const val KEY_LOCAL_MUSIC_SORT = "local_music_sort"
    private const val KEY_DOWNLOADED_MUSIC_SORT = "downloaded_music_sort"
    private const val KEY_LIBRARY_SORT = "library_sort"
    private const val KEY_DETAIL_SONG_SORTS = "detail_song_sorts"
    private const val KEY_LOCAL_MUSIC_VIEW_TYPE = "local_music_view_type"
    private const val KEY_DOWNLOADED_MUSIC_VIEW_TYPE = "downloaded_music_view_type"
    private const val KEY_LOCAL_MUSIC_FOLDER_URI = "local_music_folder_uri"
    private const val KEY_WEBDAV_URL = "webdav_url"
    private const val KEY_WEBDAV_USERNAME = "webdav_username"
    private const val KEY_SMB_HOST = "smb_host"
    private const val KEY_SMB_SHARE = "smb_share"
    private const val KEY_SMB_BASE_PATH = "smb_base_path"
    private const val KEY_SMB_USERNAME = "smb_username"
    private const val KEY_JELLYFIN_URL = "jellyfin_url"
    private const val KEY_JELLYFIN_USERNAME = "jellyfin_username"
    private const val KEY_JELLYFIN_PASSWORD = "jellyfin_password"
    private const val KEY_JELLYFIN_USER_ID = "jellyfin_user_id"
    private const val KEY_JELLYFIN_TOKEN = "jellyfin_token"
    private const val KEY_JELLYFIN_INSTALL_ID = "jellyfin_install_id"
    private const val KEY_SUBSONIC_URL = "subsonic_url"
    private const val KEY_SUBSONIC_USERNAME = "subsonic_username"
    private const val KEY_SUBSONIC_PASSWORD = "subsonic_password"
    private const val KEY_SUBSONIC_PLAIN_PASSWORD = "subsonic_plain_password"
    private const val KEY_PINNED_PLAYLISTS = "pinned_playlists"
    private const val KEY_PLAYLIST_TAGS = "playlist_tags"

    private const val KEY_LASTFM_ENABLED = "lastfm_enabled"
    private const val KEY_LASTFM_USERNAME = "lastfm_username"
    private const val KEY_LASTFM_SESSION_KEY = "lastfm_session_key"
    private const val KEY_LASTFM_API_KEY = "lastfm_api_key"
    private const val KEY_LASTFM_SECRET = "lastfm_secret"
    private const val KEY_LASTFM_ENDPOINT = "lastfm_endpoint"
    private const val KEY_LASTFM_SCROBBLE_ENABLED = "lastfm_scrobble_enabled"
    private const val KEY_LASTFM_NOW_PLAYING = "lastfm_now_playing"
    private const val KEY_LASTFM_PRIMARY_ARTIST_ONLY = "lastfm_primary_artist_only"
    private const val KEY_SCROBBLE_MIN_DURATION = "scrobble_min_duration"
    private const val KEY_SCROBBLE_DELAY_PERCENT = "scrobble_delay_percent"
    private const val KEY_SCROBBLE_DELAY_SECONDS = "scrobble_delay_seconds"
    private const val KEY_LISTENBRAINZ_ENABLED = "listenbrainz_enabled"
    private const val KEY_LISTENBRAINZ_TOKEN = "listenbrainz_token"
    private const val KEY_LISTENBRAINZ_PRIMARY_ARTIST_ONLY = "listenbrainz_primary_artist_only"
    private const val KEY_SPOTIFY_SPDC_TOKEN = "spotify_spdc_token"
    private const val KEY_TIDAL_TOKEN = "tidal_token"
    private const val KEY_TIDAL_USER_ID = "tidal_user_id"
    private const val KEY_TIDAL_COUNTRY_CODE = "tidal_country_code"
    private const val KEY_MONOCHROME_SERVERS = "monochrome_servers"

    private const val KEY_DISCORD_USERNAME = "discord_username"
    private const val KEY_DISCORD_NAME = "discord_name"
    private const val KEY_DISCORD_AVATAR = "discord_avatar"
    private const val KEY_DISCORD_RPC_ENABLED = "discord_rpc_enabled"
    private const val KEY_DISCORD_USE_DETAILS = "discord_use_details"
    private const val KEY_DISCORD_SHOW_AUDIO_QUALITY = "discord_show_audio_quality"
    private const val KEY_DISCORD_ADVANCED_MODE = "discord_advanced_mode"
    private const val KEY_DISCORD_STATUS = "discord_status"
    private const val KEY_DISCORD_ACTIVITY_TYPE = "discord_activity_type"
    private const val KEY_DISCORD_ACTIVITY_NAME = "discord_activity_name"
    private const val KEY_DISCORD_BUTTON_1_TEXT = "discord_button_1_text"
    private const val KEY_DISCORD_BUTTON_1_VISIBLE = "discord_button_1_visible"
    private const val KEY_DISCORD_BUTTON_2_TEXT = "discord_button_2_text"
    private const val KEY_DISCORD_BUTTON_2_VISIBLE = "discord_button_2_visible"
    private const val KEY_DISCORD_INFO_DISMISSED = "discord_info_dismissed"
    private const val KEY_LAST_VERSION_CODE = "last_version_code"
    private const val KEY_LAST_VERSION_NAME = "last_version_name"
    private const val KEY_PENDING_WHATS_NEW = "pending_whats_new"
    private const val KEY_PAUSE_LISTENING_HISTORY = "pause_listening_history"
    private const val KEY_PAUSE_SEARCH_HISTORY = "pause_search_history"
    /** Read before AppSettings is, by the crash screen in its own process too. */
    internal const val KEY_BLOCK_SCREENSHOTS = "block_screenshots"
    private const val KEY_HIDE_EXPLICIT = "hide_explicit"
    private const val KEY_HIDE_AI_MUSIC = "hide_ai_music"
    private const val KEY_HIDE_LIKELY_AI_MUSIC = "hide_likely_ai_music"
    private const val KEY_RESUME_ON_BLUETOOTH = "resume_on_bluetooth"
    private const val KEY_KEEP_SCREEN_ON_IN_PLAYER = "keep_screen_on_in_player"

    /** Read before AppSettings is, by [com.music.bitchord.data.NetworkProxy.install]. */
    internal const val KEY_NETWORK_PROXY = "network_proxy"

    /** The settings file, for the few readers that run before [init] or without it. */
    internal const val PREFS_NAME = "bitchord_settings"

    private const val KEY_LYRICS_TRANSLATOR = "lyrics_translator"
    private const val KEY_TRANSLATOR_KEY_DEEPL = "translator_key_deepl"
    private const val KEY_TRANSLATOR_KEY_OPENAI = "translator_key_openai"
    private const val KEY_TRANSLATOR_KEY_CLAUDE = "translator_key_claude"
    private const val KEY_TRANSLATOR_KEY_GEMINI = "translator_key_gemini"
    private const val KEY_TRANSLATOR_MODEL_OPENAI = "translator_model_openai"
    private const val KEY_TRANSLATOR_MODEL_CLAUDE = "translator_model_claude"
    private const val KEY_TRANSLATOR_MODEL_GEMINI = "translator_model_gemini"
}

/**
 * Whether dynamic blur is drawn as solid fills: when the listener asks for it,
 * or while Battery Saver is on. High performance mode is the explicit request
 * for every effect at full cost, so it overrides both.
 */
internal fun dynamicBlurReduced(setting: Boolean, powerSave: Boolean, highPerformance: Boolean): Boolean =
    !highPerformance && (setting || powerSave)
