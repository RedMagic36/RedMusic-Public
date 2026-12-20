package com.music.bitchord.ui.components

import android.view.ViewGroup
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.sources.WebCheckRunner

/**
 * A source's site check, shown over everything once it wants a tap: a small
 * panel dropped in at the top, holding the site's own check box. Until then
 * the page sits out of sight above the screen, still attached, so the check
 * keeps running. See [WebCheckRunner].
 * (Ported from Mochy-Music, github.com/realidkroo/Mochy-Music, GPL-3.0.)
 */
@Composable
fun WebCheckCardHost() {
    LifecycleStartEffect(Unit) {
        WebCheckRunner.screenShowing(true)
        onStopOrDispose { WebCheckRunner.screenShowing(false) }
    }
    val running by WebCheckRunner.running.collectAsStateWithLifecycle()
    val check = running ?: return
    val colors = iosMenuColors()
    val shown by animateFloatAsState(
        targetValue = if (check.needsTap) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 420f),
        label = "webCheckShown",
    )
    Box(Modifier.fillMaxSize()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 8.dp, start = 14.dp, end = 14.dp)
                .graphicsLayer {
                    alpha = shown
                    // Hidden, it is parked well above the screen, where it can't catch a touch meant for the app.
                    translationY = if (shown < 0.01f) -(size.height + 400.dp.toPx()) else (1f - shown) * -24.dp.toPx()
                }
                .clip(IosMenuShape)
                .background(colors.fill)
                .border(0.5.dp, colors.rim, IosMenuShape)
                .padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 12.dp),
        ) {
            Text(
                text = stringResource(R.string.web_check_title, check.check.site),
                color = colors.label,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
            )
            Text(
                text = stringResource(R.string.web_check_body, check.check.site),
                color = colors.secondaryLabel,
                fontSize = 13.sp,
            )
            key(check) {
                AndroidView(
                    factory = {
                        // A recreated screen takes the same view over, so the old one lets go of it first.
                        (check.view.parent as? ViewGroup)?.removeView(check.view)
                        check.view
                    },
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .size(WebCheckRunner.CARD_WIDTH_DP.dp, WebCheckRunner.CARD_HEIGHT_DP.dp),
                )
            }
        }
    }
}
