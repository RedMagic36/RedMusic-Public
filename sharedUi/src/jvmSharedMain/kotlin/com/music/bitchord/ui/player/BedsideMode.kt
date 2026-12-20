package com.music.bitchord.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.bedside_covered_hint
import com.music.bitchord.sharedui.resources.bedside_dim_low
import com.music.bitchord.sharedui.resources.bedside_dim_normal
import com.music.bitchord.sharedui.resources.bedside_night_dim
import com.music.bitchord.sharedui.resources.dismiss
import com.music.bitchord.sharedui.resources.ic_player_next
import com.music.bitchord.sharedui.resources.ic_player_pause
import com.music.bitchord.sharedui.resources.ic_player_play
import com.music.bitchord.sharedui.resources.ic_player_previous
import com.music.bitchord.sharedui.resources.pause
import com.music.bitchord.sharedui.resources.play
import com.music.bitchord.sharedui.resources.sleep_timer
import com.music.bitchord.sharedui.resources.turn_off_timer
import com.music.bitchord.sharedui.resources.widget_next
import com.music.bitchord.sharedui.resources.widget_previous
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How far Bedside mode's page walks from centre, how often, and how slowly. */
private val DRIFT_DP = 6.dp
private const val DRIFT_STEP_MS = 60_000L
private const val DRIFT_GLIDE_MS = 2_000

/** A ring of offsets in [DRIFT_DP] units, centre first; each step goes to a neighbour. */
private val DRIFT_PATH = listOf(0 to 0, 1 to 0, 1 to -1, 0 to -1, -1 to -1, -1 to 0, -1 to 1, 0 to 1, 1 to 1)

/**
 * How long the proximity sensor has to stay covered before the page goes dark:
 * a hand reaching for the phone passes over it on the way.
 */
private const val COVER_SETTLE_MS = 800L

/** How long the note on the dark page stays up after a tap. */
private const val COVERED_HINT_MS = 3_000L

/** Nearer than this, in centimetres, is covered, on a sensor that measures distance at all. */
private const val PROXIMITY_NEAR_CM = 5f

/**
 * Mochy-Music inspired Bedside Mode:
 *
 * An ambient, ultra-clean night display featuring a high-legibility OLED clock,
 * date, dimmed now-playing metadata, gentle transport controls, and an integrated
 * sleep timer pill. Built on true `#000000` to prevent night glare and optimize
 * battery efficiency.
 *
 * The screen stays on for as long as it shows: a clock that goes dark at the
 * display's idle timeout is no use on a nightstand. The clock follows the
 * reader's 12- or 24-hour setting and the date is written the way the app's
 * language writes one. While a party's host has the controls ([controlsLocked])
 * previous and next are greyed out, as they are on every other surface.
 *
 * Kept composed by its caller with [visible] following whether it is open, so
 * it fades in and out; while hidden it composes nothing. The page drifts a few
 * dp a minute so the clock's pixels don't burn in on an OLED panel.
 *
 * In a pocket or face down, with the proximity sensor covered, the page goes
 * black and the screen as dark as it goes, taking no touches. It stops holding
 * the screen on then, so a phone left in a pocket sleeps as it would anywhere
 * else. (As in ArchiveTune's screen saver, github.com/rukamori/ArchiveTune,
 * GPL-3.0.)
 */
@Composable
fun BedsideMode(
    visible: Boolean,
    song: Song?,
    isPlaying: Boolean,
    /**
     * What the timer pill shows while a timer is armed (a live countdown, or
     * "after this song"), or null while none is. Read only while this shows,
     * so a countdown's tick recomposes nothing while it's closed.
     */
    sleepTimerStatus: @Composable () -> String?,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onDismiss: () -> Unit,
    /** Arms a timer from the pill, while none is running. */
    onStartSleepTimer: () -> Unit,
    /**
     * Turns the running timer off, on a second tap only: the pill sits where a
     * hand feeling for the phone in the dark lands, and one brush of it
     * shouldn't undo the timer.
     */
    onCancelSleepTimer: () -> Unit,
    modifier: Modifier = Modifier,
    controlsLocked: Boolean = false,
    /** Night dim, which the caller keeps from one opening to the next. */
    dimmed: Boolean = false,
    onDimmedChange: (Boolean) -> Unit = {},
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(400)),
        exit = fadeOut(tween(300)),
    ) {
        // Uncovered, the page comes straight back. A double-tap on the dark
        // page shows it anyway, for a sensor that reads near with nothing
        // there, until the sensor next reads far.
        val covered = rememberScreenCovered()
        var settledCovered by remember { mutableStateOf(false) }
        var shownAnyway by remember { mutableStateOf(false) }
        LaunchedEffect(covered) {
            if (covered) {
                delay(COVER_SETTLE_MS)
                settledCovered = true
            } else {
                settledCovered = false
                shownAnyway = false
            }
        }
        val blackedOut = settledCovered && !shownAnyway
        KeepScreenOn(enabled = !blackedOut)
        DarkenWindow(enabled = blackedOut)
        val sleepTimerText = sleepTimerStatus()

        var currentTime by remember { mutableStateOf("") }
        var currentDayPeriod by remember { mutableStateOf<String?>(null) }
        var currentDate by remember { mutableStateOf("") }
        val ambientBrightness = if (dimmed) 0.25f else 0.85f
        var showControls by remember { mutableStateOf(true) }
        // Set by a first tap on a running timer's pill, which then asks before
        // it turns the timer off. The question stands for a few seconds.
        var confirmingCancel by remember { mutableStateOf(false) }
        val dismiss by rememberUpdatedState(onDismiss)

        val use24Hour = is24HourClock()
        val locale = Locale.forLanguageTag(appLanguageTag())
        LaunchedEffect(use24Hour, locale) {
            // On a 12-hour clock AM/PM sits beside the time, smaller: "12:59 AM"
            // at the clock's size doesn't fit across a phone.
            val timeFormat = SimpleDateFormat(if (use24Hour) "HH:mm" else "h:mm", locale)
            val dayPeriodFormat = if (use24Hour) null else SimpleDateFormat("a", locale)
            val dateFormat = longDateFormatter(locale)
            while (isActive) {
                val now = Date()
                currentTime = timeFormat.format(now)
                currentDayPeriod = dayPeriodFormat?.format(now)
                currentDate = dateFormat(now)
                delay(1000)
            }
        }
        LaunchedEffect(confirmingCancel) {
            if (confirmingCancel) {
                delay(4_000)
                confirmingCancel = false
            }
        }
        // A timer that ran out, or was turned off somewhere else, leaves nothing to confirm.
        val askingToCancel = confirmingCancel && sleepTimerText != null

        // An OLED panel left on all night with the same white digits in the
        // same pixels keeps a ghost of them, so the page walks a ring of small
        // offsets, one step a minute, the way always-on displays move theirs.
        var driftStep by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            while (isActive) {
                delay(DRIFT_STEP_MS)
                driftStep = (driftStep + 1) % DRIFT_PATH.size
            }
        }
        val driftX by animateDpAsState(DRIFT_DP * DRIFT_PATH[driftStep].first, tween(DRIFT_GLIDE_MS), label = "bedsideDriftX")
        val driftY by animateDpAsState(DRIFT_DP * DRIFT_PATH[driftStep].second, tween(DRIFT_GLIDE_MS), label = "bedsideDriftY")

        val animatedAlpha by animateFloatAsState(
            targetValue = ambientBrightness,
            animationSpec = tween(200),
            label = "ambientBrightnessAlpha",
        )

        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    // The whole pull, not one frame of it: a slow swipe down is
                    // as much a swipe as a flick. Once per drag.
                    val dismissDistance = 96.dp.toPx()
                    var pulled = 0f
                    var dismissed = false
                    detectVerticalDragGestures(
                        onDragStart = {
                            pulled = 0f
                            dismissed = false
                        },
                    ) { change, dragAmount ->
                        change.consume()
                        pulled += dragAmount
                        if (!dismissed && pulled > dismissDistance) {
                            dismissed = true
                            dismiss()
                        }
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    showControls = !showControls
                }
                // Under the dark page, TalkBack reads only that.
                .then(if (blackedOut) Modifier.clearAndSetSemantics { } else Modifier),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp)
                    // Read while placing, so a step of the drift moves the page
                    // without recomposing it.
                    .offset { IntOffset(driftX.roundToPx(), driftY.roundToPx()) }
                    .alpha(animatedAlpha),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // Top bar: sleep timer pill & dismiss
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val timerLabel = stringResource(Res.string.sleep_timer)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(alpha = if (sleepTimerText != null) 0.12f else 0.08f))
                            .clickable(role = Role.Button) {
                                when {
                                    sleepTimerText == null -> {
                                        confirmingCancel = false
                                        onStartSleepTimer()
                                    }
                                    confirmingCancel -> {
                                        confirmingCancel = false
                                        onCancelSleepTimer()
                                    }
                                    else -> confirmingCancel = true
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        when {
                            askingToCancel -> Text(
                                text = stringResource(Res.string.turn_off_timer),
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            sleepTimerText != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                                // Read out as what the pill is; the hourglass is only its picture.
                                Text(
                                    text = "⏳ ",
                                    fontSize = 13.sp,
                                    modifier = Modifier.clearAndSetSemantics { contentDescription = timerLabel },
                                )
                                Text(
                                    text = sleepTimerText,
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            else -> Text(
                                text = timerLabel,
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Normal,
                            )
                        }
                    }

                    // The circle is drawn inside the button, not on it. Sized
                    // on the button, it was laid out at 36 dp and then drawn
                    // at the 48 dp every button gets for a finger, so the
                    // page's edge cut it off at the top and right.
                    val dismissLabel = stringResource(Res.string.dismiss)
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.semantics { contentDescription = dismissLabel },
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .background(Color.White.copy(alpha = 0.08f), CircleShape),
                        ) {
                            Text(
                                text = "✕",
                                color = Color.White.copy(alpha = 0.75f),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clearAndSetSemantics { },
                            )
                        }
                    }
                }

                // Center: Big digital clock & date
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(vertical = 32.dp),
                ) {
                    Row {
                        Text(
                            text = currentTime.ifEmpty { "--:--" },
                            color = Color.White,
                            fontSize = 84.sp,
                            fontWeight = FontWeight.Light,
                            fontFamily = FontFamily.SansSerif,
                            letterSpacing = (-1.5).sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.alignByBaseline(),
                        )
                        currentDayPeriod?.let { dayPeriod ->
                            Text(
                                text = dayPeriod,
                                color = Color.White.copy(alpha = 0.5f),
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Light,
                                fontFamily = FontFamily.SansSerif,
                                modifier = Modifier
                                    .alignByBaseline()
                                    .padding(start = 6.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = currentDate,
                        color = Color.White.copy(alpha = 0.5f),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.Center,
                    )
                }

                // Bottom: Track info, gentle transport controls, and dimmer
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (song != null) {
                        Text(
                            text = song.title,
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = song.artist,
                            color = Color.White.copy(alpha = 0.45f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }

                    Spacer(Modifier.height(20.dp))

                    // Faded rather than removed. Taken out of the layout, their
                    // space went with them and the clock jumped to the new
                    // centre on every tap. Hidden, they keep their place, take
                    // no taps (those fall through to the page's show-controls
                    // tap) and say nothing to TalkBack.
                    val controlsAlpha by animateFloatAsState(
                        targetValue = if (showControls) 1f else 0f,
                        animationSpec = tween(150),
                        label = "bedsideControlsAlpha",
                    )
                    Box(
                        modifier = Modifier
                            .graphicsLayer { alpha = controlsAlpha }
                            .then(if (showControls) Modifier else Modifier.clearAndSetSemantics { }),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            // Transport row. Skipping is the party host's while
                            // they hold the controls; play/pause stays, since it
                            // only stops and starts this device.
                            val skipTint = Color.White.copy(alpha = if (controlsLocked) 0.25f else 0.75f)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                IconButton(
                                    onClick = onPrevious,
                                    enabled = showControls && !controlsLocked,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(Res.drawable.ic_player_previous),
                                        contentDescription = stringResource(Res.string.widget_previous),
                                        tint = skipTint,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Spacer(Modifier.width(28.dp))
                                IconButton(
                                    onClick = onPlayPause,
                                    enabled = showControls,
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.12f)),
                                ) {
                                    Icon(
                                        painter = painterResource(
                                            if (isPlaying) Res.drawable.ic_player_pause else Res.drawable.ic_player_play,
                                        ),
                                        contentDescription = stringResource(
                                            if (isPlaying) Res.string.pause else Res.string.play,
                                        ),
                                        tint = Color.White,
                                        modifier = Modifier.size(30.dp),
                                    )
                                }
                                Spacer(Modifier.width(28.dp))
                                IconButton(
                                    onClick = onNext,
                                    enabled = showControls && !controlsLocked,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(Res.drawable.ic_player_next),
                                        contentDescription = stringResource(Res.string.widget_next),
                                        tint = skipTint,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }

                            Spacer(Modifier.height(18.dp))

                            // Dimmer pill: one switch, the whole pill. Its two
                            // words used to be two tap targets doing the same.
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .toggleable(value = dimmed, enabled = showControls, role = Role.Switch) { on ->
                                        onDimmedChange(on)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = stringResource(Res.string.bedside_night_dim),
                                    color = Color.White.copy(alpha = 0.4f),
                                    fontSize = 11.sp,
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = if (dimmed) {
                                        "🌙 " + stringResource(Res.string.bedside_dim_low)
                                    } else {
                                        "☀️ " + stringResource(Res.string.bedside_dim_normal)
                                    },
                                    color = Color.White.copy(alpha = 0.7f),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    // The switch's own on/off already says this.
                                    modifier = Modifier.clearAndSetSemantics { },
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                }
            }
        }
        // Over the page, not inside it, so not one touch reaches the page:
        // not its controls, and not the swipe that closes it.
        if (blackedOut) CoveredPage(onShow = { shownAnyway = true })
    }
}

/**
 * The page while the phone is covered: black, and taking every touch, so a
 * pocket can't press anything. A tap puts up a faint note saying why it's
 * dark; a double-tap shows the page again.
 */
@Composable
private fun CoveredPage(onShow: () -> Unit) {
    var hintTaps by remember { mutableIntStateOf(0) }
    var hintShown by remember { mutableStateOf(false) }
    LaunchedEffect(hintTaps) {
        if (hintTaps == 0) return@LaunchedEffect
        hintShown = true
        delay(COVERED_HINT_MS)
        hintShown = false
    }
    val show by rememberUpdatedState(onShow)
    val hint = stringResource(Res.string.bedside_covered_hint)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { hintTaps++ },
                    onDoubleTap = { show() },
                )
            }
            .clearAndSetSemantics {
                contentDescription = hint
                onClick {
                    show()
                    true
                }
            },
    ) {
        if (hintShown) {
            Text(
                text = hint,
                color = Color.White.copy(alpha = 0.35f),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 48.dp),
            )
        }
    }
}

/**
 * Whether a proximity reading means the screen is covered. Most sensors only
 * know near and far, and report them as 0 and their full range; a few report
 * centimetres. So near is closer than [PROXIMITY_NEAR_CM], or than the full
 * range on a sensor that reaches less far than that.
 */
internal fun proximityReadsNear(distance: Float, maximumRange: Float): Boolean =
    distance >= 0f && distance < minOf(maximumRange, PROXIMITY_NEAR_CM)
