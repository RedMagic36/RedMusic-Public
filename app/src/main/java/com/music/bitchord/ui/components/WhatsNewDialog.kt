package com.music.bitchord.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.RichTextStyle
import com.halilibo.richtext.ui.material3.RichText
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials

/** How much of the card the notes may fill before they scroll. */
private val WHATS_NEW_NOTES_MAX_HEIGHT = 320.dp

/**
 * The installed version's release notes, shown once on the first launch after
 * an update: the same frosted alert as [UpdateAvailableDialog], which is where
 * the same notes were offered before the download.
 *
 * Continue (or a tap on the scrim) closes it for good; See All Changes opens
 * Software Update's Changelog, with every release before this one too.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun WhatsNewDialog(
    version: String,
    /** The release's own name, when it has one other than its version. */
    releaseTitle: String?,
    notes: String,
    hazeState: HazeState,
    onDismiss: () -> Unit,
    onSeeAll: () -> Unit,
    modifier: Modifier = Modifier,
    animatedScope: AnimatedVisibilityScope? = null,
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val shape = RoundedCornerShape(ALERT_CORNER)

    val effectiveScope = animatedScope ?: LocalIosModalScope.current
    val animModifier = if (effectiveScope != null) {
        with(effectiveScope) {
            Modifier.animateEnterExit(
                enter = IosMotion.modalCardEnter(reduceAnimation),
                exit = IosMotion.modalCardExit(reduceAnimation),
            )
        }
    } else Modifier

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SCRIM_COLOR)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(ALERT_WIDTH)
                .then(animModifier)
                .clip(shape)
                .then(
                    if (reduceDynamicBlur) {
                        Modifier.background(MaterialTheme.colorScheme.surface)
                    } else {
                        Modifier.optimizedHazeEffect(
                            state = hazeState,
                            style = HazeMaterials.regular(MaterialTheme.colorScheme.surface),
                        )
                    },
                )
                // A tap on the card itself is not a tap on the scrim.
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 19.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.whats_new_title, version),
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.W600,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                if (!releaseTitle.isNullOrBlank()) {
                    Text(
                        text = releaseTitle,
                        modifier = Modifier.padding(top = 2.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        textAlign = TextAlign.Center,
                    )
                }
                AlertRule(modifier = Modifier.padding(top = 12.dp))
                Box(
                    modifier = Modifier
                        .padding(top = 10.dp)
                        .fillMaxWidth()
                        .heightIn(max = WHATS_NEW_NOTES_MAX_HEIGHT)
                        .verticalScroll(rememberScrollState()),
                ) {
                    // The card is a plain background, not a Surface: RichText's
                    // text colour has to be provided, as in UpdateAvailableDialog.
                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                        RichText(style = RichTextStyle.Default) {
                            Markdown(notes)
                        }
                    }
                }
            }
            AlertRule()
            AlertAction(label = stringResource(R.string.whats_new_continue), emphasised = true, onClick = onDismiss)
            AlertRule()
            AlertAction(label = stringResource(R.string.whats_new_see_all), emphasised = false, onClick = onSeeAll)
        }
    }
}
