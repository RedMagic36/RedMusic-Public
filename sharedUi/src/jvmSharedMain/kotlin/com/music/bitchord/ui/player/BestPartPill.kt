package com.music.bitchord.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.components.MenuFrostDark
import com.music.bitchord.ui.components.glyphPressBounce
import com.music.bitchord.ui.components.liveMenuFrost
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.icons.BitChordIcons
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource

/**
 * "Best Part": a glass pill on the artwork that skips to the part of the song
 * people replay most, or failing that to its chorus.
 *
 * Offered only while it is still ahead: once the playhead has reached the best
 * part, by the button or by just listening, it goes for the rest of the track.
 * A track with no best part known (no replay curve, no synced lyrics to find a
 * chorus in) never shows it, rather than guessing.
 *
 * Frosted like the ⋯ menu, blurring the cover under it, in a charcoal slab
 * under light ink and a pale one under the dark ink a bright cover gets, so
 * the label keeps its contrast either way.
 *
 * Ported from BitChord (github.com/kushagrasinghx/BitChord, GPL-3.0).
 */
@Composable
internal fun BestPartPill(
    song: Song,
    /** The synced lyrics the player already has, for finding the chorus. Null while it has none. */
    lines: List<LyricLine>?,
    position: PlaybackPosition,
    /** Blurred under the pill: the player's own haze. Null draws it flat. */
    hazeState: HazeState?,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * False while the pill's spot can't be seen — the controls hidden over a
     * Canvas, a panel open over a landscape cover — so it never takes a tap
     * nobody meant for it.
     */
    allowed: Boolean = true,
    /**
     * Whether a drawer or the ⋯ menu is up over the player. Those blur the
     * player live themselves, so the pill goes flat under them rather than
     * paying for a second live blur nobody can see.
     */
    overlayOpen: () -> Boolean = { false },
) {
    val enabled by PlayerSettings.showBestPart.collectAsStateWithLifecycle()
    if (!enabled) return
    // Tagged with the track it was worked out for: the state outlives a skip,
    // and the last song's start must never be offered on the next one. Asked
    // again when the lyrics land, which can only make the start better.
    val found by produceState<Pair<String, Long?>?>(null, song.videoId, lines) {
        val start = try {
            PlayerPlatform.host.bestPartMs(song, lines.orEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        value = song.videoId to start
    }
    val at = found?.takeIf { it.first == song.videoId }?.second
    // Remembered per track: having been heard is what puts the button away.
    var heard by remember(song.videoId) { mutableStateOf(false) }
    // Read through derivedStateOf, so the pill recomposes as the playhead
    // crosses the best part, not on every tick of it.
    val ahead by remember(at, position) {
        derivedStateOf { at != null && position.positionMs < at - AHEAD_SLACK_MS }
    }
    val reaching by remember(at, position) {
        // Only a playhead inside the best part counts as hearing it. Further on
        // is a reading left over from the last track, or a skip past it, and
        // the button should come back for a seek to before it.
        derivedStateOf { at != null && position.positionMs in (at - AHEAD_SLACK_MS)..(at + HEARD_WINDOW_MS) }
    }
    LaunchedEffect(reaching) { if (reaching) heard = true }

    // Not while Automix is mixing into the next track: what is ahead then is
    // the next song, not this one's best part.
    val mixing by PlayerSettings.smartMixInProgress.collectAsStateWithLifecycle()
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val reduceDynamicBlur by PlayerSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    AnimatedVisibility(
        visible = allowed && at != null && ahead && !heard && !mixing,
        // A fade either way. The room it takes opens and closes around the
        // fade, so the stats over it glide instead of jumping.
        enter = if (reduceAnimation) {
            EnterTransition.None
        } else {
            expandVertically(tween(BEST_PART_FADE_MS)) +
                fadeIn(tween(BEST_PART_FADE_MS, delayMillis = BEST_PART_FADE_MS / 2))
        },
        exit = if (reduceAnimation) {
            ExitTransition.None
        } else {
            fadeOut(tween(BEST_PART_FADE_MS)) +
                shrinkVertically(tween(BEST_PART_FADE_MS, delayMillis = BEST_PART_FADE_MS / 2))
        },
        modifier = modifier,
    ) {
        val ink = LocalPlayerInk.current
        val slab = if (ink.luminance() < 0.5f) Color.White else MenuFrostDark
        val label = stringResource(Res.string.best_part)
        val description = stringResource(Res.string.best_part_description)
        val interaction = remember { MutableInteractionSource() }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(top = 8.dp)
                .glyphPressBounce(interaction)
                .clip(CircleShape)
                .bestPartFrost(
                    hazeState,
                    slab,
                    flat = reduceDynamicBlur || !renderEffectBlurSupported || overlayOpen(),
                )
                .border(1.dp, GlassRim, CircleShape)
                .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                    val target = at ?: return@clickable
                    haptics.play(Haptic.Tap)
                    heard = true
                    onSeek(target)
                }
                .semantics { contentDescription = description }
                .padding(start = 12.dp, end = 15.dp, top = 7.dp, bottom = 7.dp),
        ) {
            Icon(
                imageVector = BitChordIcons.MusicNote,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.W700,
                color = ink,
                maxLines = 1,
            )
        }
    }
}

/**
 * The pill's body: the ⋯ menu's frost, blurring the cover live under a thin
 * [slab]. [flat] (dynamic blur reduced or unavailable, or a drawer or the ⋯
 * menu up over it) and a missing [hazeState] draw the slab alone, thicker,
 * and blur nothing.
 */
private fun Modifier.bestPartFrost(hazeState: HazeState?, slab: Color, flat: Boolean): Modifier =
    if (flat || hazeState == null) {
        background(slab.copy(alpha = GLASS_FLAT_ALPHA))
    } else {
        liveMenuFrost(hazeState, slab, alpha = GLASS_SLAB_ALPHA)
    }

/** A hairline rim, brighter along the top where the light would catch it. */
private val GlassRim = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.42f),
    1f to Color.White.copy(alpha = 0.14f),
)

/** Just short of the best part already counts as there, so the pill doesn't flash back on a late reading. */
private const val AHEAD_SLACK_MS = 400L

/** How far into the best part a playhead still counts as having heard it. */
private const val HEARD_WINDOW_MS = 20_000L

private const val BEST_PART_FADE_MS = 280

/** Thinner than the menu's slab, so the glass reads as glass over the artwork. */
private const val GLASS_SLAB_ALPHA = 0.38f

/** The slab alone, with no blur under it, thick enough to hold the label on any cover. */
private const val GLASS_FLAT_ALPHA = 0.72f
