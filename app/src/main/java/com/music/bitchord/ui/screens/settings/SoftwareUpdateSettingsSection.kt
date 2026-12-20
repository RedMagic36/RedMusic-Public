package com.music.bitchord.ui.screens.settings

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.BuildConfig
import com.music.bitchord.R
import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.AppUpdateChecker.CheckFailure
import com.music.bitchord.data.AppUpdateChecker.CheckState
import com.music.bitchord.data.AppUpdateChecker.DownloadState
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.icons.SfIcons

/**
 * Settings → Software Update: the check against GitHub's releases that runs
 * at launch, on demand, and what it found. A newer release opens the same
 * alert the launch check does, which downloads and installs it.
 *
 * A version skipped from that alert is still listed here — skipping only
 * stops it being announced — so this is also the way back to it.
 *
 * [onOpenChangelog] opens the notes of every release, the installed one marked.
 */
@Composable
internal fun SoftwareUpdateSettingsGroup(search: SettingsSearch, onOpenChangelog: () -> Unit) {
    val context = LocalContext.current
    val checkState by AppUpdateChecker.checkState.collectAsStateWithLifecycle()
    val update by AppUpdateChecker.available.collectAsStateWithLifecycle()
    val download by AppUpdateChecker.download.collectAsStateWithLifecycle()
    val autoCheck by AppSettings.autoCheckUpdates.collectAsStateWithLifecycle()
    val version = BuildConfig.VERSION_NAME

    SearchableSettingsGroup(
        search,
        header = stringResource(R.string.software_update),
        footer = stringResource(R.string.software_update_footer),
    ) {
        val checkTitle = stringResource(R.string.update_check_now)
        row(checkTitle, "update", "version", "upgrade", "github", "release") {
            SettingsRow(
                icon = SfIcons.Cached,
                title = checkTitle,
                subtitle = when (val state = checkState) {
                    CheckState.Checking -> stringResource(R.string.update_checking)
                    CheckState.UpToDate -> stringResource(R.string.update_up_to_date, version)
                    is CheckState.Failed -> stringResource(state.reason.message())
                    CheckState.Found, CheckState.Idle -> stringResource(R.string.update_current_version, version)
                },
                // A second tap while one is running joins it rather than
                // starting another, so the row stays live.
                trailing = if (checkState == CheckState.Checking) {
                    { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
                } else {
                    null
                },
                onClick = AppUpdateChecker::checkNow,
            )
        }

        val found = update
        if (found != null) {
            val updateTitle = stringResource(R.string.update_available, found.version)
            row(updateTitle, "update", "download", "install", "upgrade") {
                SettingsRow(
                    icon = SfIcons.Download,
                    title = updateTitle,
                    subtitle = when (val state = download) {
                        is DownloadState.Downloading -> stringResource(
                            R.string.update_downloading_percent,
                            (state.fraction * 100).toInt(),
                        )
                        is DownloadState.Ready -> when {
                            state.installing -> stringResource(R.string.update_installing)
                            state.error != null -> state.error
                            else -> stringResource(R.string.update_ready_body, found.version)
                        }
                        is DownloadState.Failed -> state.message
                        DownloadState.Idle -> found.apkName?.let { name ->
                            if (found.apkSize > 0) {
                                "$name · ${Formatter.formatShortFileSize(context, found.apkSize)}"
                            } else {
                                name
                            }
                        } ?: stringResource(R.string.open_releases_page)
                    },
                    onClick = AppUpdateChecker::showDialog,
                )
            }
        }

        val changelogTitle = stringResource(R.string.changelog)
        row(changelogTitle, "changelog", "release notes", "what's new", "whats new", "history", "version") {
            SettingsRow(
                icon = SfIcons.Notes,
                title = changelogTitle,
                subtitle = stringResource(R.string.changelog_subtitle),
                onClick = onOpenChangelog,
            )
        }

        val autoCheckTitle = stringResource(R.string.update_auto_check)
        row(autoCheckTitle, "update", "automatic", "startup", "launch") {
            SettingsRow(
                icon = SfIcons.Clock,
                title = autoCheckTitle,
                subtitle = stringResource(R.string.update_auto_check_subtitle),
                trailing = {
                    IosSwitch(
                        checked = autoCheck,
                        onCheckedChange = AppSettings::setAutoCheckUpdates,
                    )
                },
                onClick = { AppSettings.setAutoCheckUpdates(!autoCheck) },
            )
        }
    }
}

/** What a failed check says; [changelog] for the Changelog page's fetch rather than the update check. */
@StringRes
internal fun CheckFailure.message(changelog: Boolean = false): Int = when (this) {
    CheckFailure.OFFLINE -> R.string.update_check_offline
    CheckFailure.NO_RELEASES -> R.string.update_check_no_releases
    CheckFailure.RATE_LIMITED -> R.string.update_check_rate_limited
    CheckFailure.SERVER -> if (changelog) R.string.changelog_failed else R.string.update_check_failed
}
