package com.music.bitchord.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.RichTextStyle
import com.halilibo.richtext.ui.material3.RichText
import com.music.bitchord.BuildConfig
import com.music.bitchord.R
import com.music.bitchord.data.Changelog
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.screens.settings.message
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings → Software Update → Changelog: every release on GitHub, newest
 * first, with its notes as the release page has them. The installed one is
 * marked, so it's plain which of the notes are already on the phone and which
 * an update would bring.
 *
 * The last listing that came back is kept (see [Changelog]), so the page opens
 * on that at once and, when GitHub can't be reached, says how old it is.
 */
@Composable
fun ChangelogScreen(contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by Changelog.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { Changelog.refresh(context) }
    val locale = AppCompatDelegate.getApplicationLocales().get(0) ?: Locale.getDefault()
    val dates = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
    val openRelease: (String) -> Unit = { url ->
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    LazyColumn(modifier.fillMaxSize(), contentPadding = contentPadding) {
        item(key = "title") { SettingsPageTitle(stringResource(R.string.changelog)) }
        when (val current = state) {
            Changelog.State.Loading -> item(key = "loading") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            is Changelog.State.Failed -> item(key = "failed") {
                MessageState(
                    message = stringResource(current.reason.message(changelog = true)),
                    actionLabel = stringResource(R.string.try_again),
                    onAction = { Changelog.refresh(context, force = true) },
                )
            }

            is Changelog.State.Loaded -> {
                val failure = current.failure
                if (failure != null) {
                    item(key = "stale") {
                        StaleNotice(
                            reason = stringResource(failure.message(changelog = true)),
                            savedOn = dates.format(Date(current.savedAt)),
                            onRetry = { Changelog.refresh(context, force = true) },
                        )
                    }
                }
                if (current.entries.isEmpty()) {
                    item(key = "empty") { MessageState(stringResource(R.string.update_check_no_releases)) }
                }
                items(current.entries, key = { it.version }) { entry ->
                    ReleaseCard(
                        entry = entry,
                        date = entry.publishedAt?.let { dates.format(Date(it)) },
                        onOpen = { openRelease(entry.url) },
                    )
                }
            }
        }
        item(key = "end") { Spacer(Modifier.height(32.dp)) }
    }
}

/** Why the page shows an older copy, and how old: above the cards, not instead of them. */
@Composable
private fun StaleNotice(reason: String, savedOn: String, onRetry: () -> Unit) {
    Column(Modifier.padding(start = GROUP_INSET + 4.dp, end = GROUP_INSET + 4.dp, bottom = 4.dp)) {
        Text(
            text = "$reason ${stringResource(R.string.changelog_saved_copy, savedOn)}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.try_again),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.W600),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 2.dp)
                .clickable(onClick = onRetry)
                .padding(vertical = 6.dp),
        )
    }
}

/** One release: its version and date, its notes as Markdown, and a way to its page. */
@Composable
private fun ReleaseCard(entry: Changelog.Entry, date: String?, onOpen: () -> Unit) {
    val installed = entry.version == BuildConfig.VERSION_NAME
    Column(
        Modifier
            .padding(start = GROUP_INSET, end = GROUP_INSET, top = 14.dp)
            .fillMaxWidth()
            .clip(GroupShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = entry.version,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (installed) Badge(stringResource(R.string.changelog_installed))
            if (entry.preRelease) Badge(stringResource(R.string.changelog_pre_release))
        }
        val caption = listOfNotNull(entry.title, date).joinToString(" · ")
        if (caption.isNotEmpty()) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        val notes = entry.notes
        if (notes != null) {
            // The card is a plain background rather than a Surface, so the
            // colour RichText's text reads from has to be put there by hand.
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                RichText(style = RichTextStyle.Default) {
                    Markdown(notes)
                }
            }
        } else {
            Text(
                text = stringResource(R.string.changelog_no_notes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.changelog_view_on_github),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.W600),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 6.dp)
                .clickable(onClick = onOpen)
                .padding(vertical = 6.dp),
        )
    }
}
