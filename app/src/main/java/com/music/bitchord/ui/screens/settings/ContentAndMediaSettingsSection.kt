package com.music.bitchord.ui.screens.settings

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Column
import com.music.bitchord.ui.components.IosMotion
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.AiChannelFilter
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.icons.SfIcons
import java.text.NumberFormat

@Composable
internal fun ContentPreferencesSettingsGroup(
    search: SettingsSearch,
) {
    val preferMusicOnly by AppSettings.preferMusicOnly.collectAsStateWithLifecycle()
    val hideRecents by AppSettings.hideRecents.collectAsStateWithLifecycle()
    val hideHomeVideos by AppSettings.hideHomeVideos.collectAsStateWithLifecycle()
    val hideTopPicks by AppSettings.hideTopPicks.collectAsStateWithLifecycle()
    val hideHomeMoods by AppSettings.hideHomeMoods.collectAsStateWithLifecycle()
    val squareVideoThumbnails by AppSettings.squareVideoThumbnails.collectAsStateWithLifecycle()
    val hideExplicit by AppSettings.hideExplicit.collectAsStateWithLifecycle()
    val hideAiMusic by AppSettings.hideAiMusic.collectAsStateWithLifecycle()
    val hideLikelyAiMusic by AppSettings.hideLikelyAiMusic.collectAsStateWithLifecycle()
    val aiListsStatus by AiChannelFilter.status.collectAsStateWithLifecycle()
    val context = LocalContext.current

    SearchableSettingsGroup(search, header = stringResource(R.string.content_preferences)) {
        val preferMusicOnlyTitle = stringResource(R.string.prefer_music_only)
        row(preferMusicOnlyTitle, "video", "audio", "music video", "convert", "song", "replace", "track", "addon") {
            SettingsRow(
                icon = SfIcons.Video,
                title = preferMusicOnlyTitle,
                subtitle = stringResource(R.string.prefer_music_only_subtitle),
                trailing = {
                    IosSwitch(
                        checked = preferMusicOnly,
                        onCheckedChange = AppSettings::setPreferMusicOnly,
                    )
                },
                onClick = { AppSettings.setPreferMusicOnly(!preferMusicOnly) },
            )
        }
        val hideExplicitTitle = stringResource(R.string.hide_explicit)
        row(hideExplicitTitle, "explicit", "clean", "parental", "profanity", "family", "kids") {
            SettingsRow(
                icon = SfIcons.FilterAlt,
                title = hideExplicitTitle,
                subtitle = stringResource(R.string.hide_explicit_subtitle),
                trailing = {
                    IosSwitch(
                        checked = hideExplicit,
                        onCheckedChange = AppSettings::setHideExplicit,
                    )
                },
                onClick = { AppSettings.setHideExplicit(!hideExplicit) },
            )
        }
        // Hide AI-generated music, and under it, while it is on, what it hides
        // by: the likely channels too or not, the lists themselves, and the
        // community that keeps them. (As in ArchiveTune,
        // github.com/rukamori/ArchiveTune, GPL-3.0.)
        val hideAiMusicTitle = stringResource(R.string.hide_ai_music)
        row(hideAiMusicTitle, "ai", "artificial", "generated", "slop", "aislist", "channel", "filter") {
            SettingsRow(
                icon = SfIcons.AutoAwesome,
                title = hideAiMusicTitle,
                subtitle = stringResource(R.string.hide_ai_music_subtitle),
                trailing = {
                    IosSwitch(
                        checked = hideAiMusic,
                        onCheckedChange = AppSettings::setHideAiMusic,
                    )
                },
                onClick = { AppSettings.setHideAiMusic(!hideAiMusic) },
            )
        }
        val hideLikelyAiMusicTitle = stringResource(R.string.hide_likely_ai_music)
        row(hideLikelyAiMusicTitle, "ai", "generated", "likely", "aislist", "channel", "update", divided = false) {
            AnimatedVisibility(
                visible = hideAiMusic,
                enter = expandVertically(IosMotion.cardSpring()) + fadeIn(),
                exit = shrinkVertically(IosMotion.cardSpring()) + fadeOut(),
            ) {
                Column {
                    SettingsSubRow(
                        title = hideLikelyAiMusicTitle,
                        subtitle = stringResource(R.string.hide_likely_ai_music_subtitle),
                        checked = hideLikelyAiMusic,
                        onCheckedChange = AppSettings::setHideLikelyAiMusic,
                    )
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.Cached,
                        title = stringResource(R.string.ai_channel_lists),
                        subtitle = aiChannelListsSubtitle(aiListsStatus),
                        enabled = !aiListsStatus.updating,
                        onClick = AiChannelFilter::updateNow,
                    )
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.Info,
                        title = stringResource(R.string.about_aislist),
                        subtitle = AiChannelFilter.ABOUT_URL.removePrefix("https://"),
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AiChannelFilter.ABOUT_URL)))
                            }
                        },
                    )
                }
            }
        }
        val hideRecentsTitle = stringResource(R.string.hide_recents)
        row(hideRecentsTitle, "recents", "recent", "history", "feed", "home") {
            SettingsRow(
                icon = SfIcons.VisibilityOff,
                title = hideRecentsTitle,
                trailing = {
                    IosSwitch(
                        checked = hideRecents,
                        onCheckedChange = AppSettings::setHideRecents,
                    )
                },
                onClick = { AppSettings.setHideRecents(!hideRecents) },
            )
        }
        val hideHomeVideosTitle = stringResource(R.string.hide_home_videos)
        row(hideHomeVideosTitle, "video", "music video", "feed", "home") {
            SettingsRow(
                icon = SfIcons.VisibilityOff,
                title = hideHomeVideosTitle,
                subtitle = stringResource(R.string.hide_home_videos_subtitle),
                trailing = {
                    IosSwitch(
                        checked = hideHomeVideos,
                        onCheckedChange = AppSettings::setHideHomeVideos,
                    )
                },
                onClick = { AppSettings.setHideHomeVideos(!hideHomeVideos) },
            )
        }
        val hideTopPicksTitle = stringResource(R.string.hide_top_picks)
        row(hideTopPicksTitle, "top picks", "recommendations", "feed", "home") {
            SettingsRow(
                icon = SfIcons.AutoAwesome,
                title = hideTopPicksTitle,
                trailing = {
                    IosSwitch(
                        checked = hideTopPicks,
                        onCheckedChange = AppSettings::setHideTopPicks,
                    )
                },
                onClick = { AppSettings.setHideTopPicks(!hideTopPicks) },
            )
        }
        val hideHomeMoodsTitle = stringResource(R.string.hide_home_moods)
        row(hideHomeMoodsTitle, "mood", "moods", "find your mood", "feed", "home") {
            SettingsRow(
                icon = SfIcons.Star,
                title = hideHomeMoodsTitle,
                trailing = {
                    IosSwitch(
                        checked = hideHomeMoods,
                        onCheckedChange = AppSettings::setHideHomeMoods,
                    )
                },
                onClick = { AppSettings.setHideHomeMoods(!hideHomeMoods) },
            )
        }
        val squareVideoThumbnailsTitle = stringResource(R.string.square_video_thumbnails)
        row(squareVideoThumbnailsTitle, "video", "thumbnail", "cover", "artwork", "player") {
            SettingsRow(
                icon = SfIcons.Apps,
                title = squareVideoThumbnailsTitle,
                subtitle = stringResource(R.string.square_video_thumbnails_subtitle),
                trailing = {
                    IosSwitch(
                        checked = squareVideoThumbnails,
                        onCheckedChange = AppSettings::setSquareVideoThumbnails,
                    )
                },
                onClick = { AppSettings.setSquareVideoThumbnails(!squareVideoThumbnails) },
            )
        }
    }
}

/** What the AI channel lists' row says under its title: how many, and when last checked. */
@Composable
private fun aiChannelListsSubtitle(status: AiChannelFilter.Status): String = when {
    status.updating -> stringResource(R.string.ai_channel_lists_updating)
    status.confirmed == 0 && !status.failed -> stringResource(R.string.ai_channel_lists_none)
    // Never checked whole: one list came and the other didn't, last time.
    status.failed || status.checkedAt == 0L -> stringResource(R.string.ai_channel_lists_failed)
    else -> {
        val count = NumberFormat.getIntegerInstance()
        val checked = DateUtils.getRelativeTimeSpanString(
            status.checkedAt,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        )
        stringResource(
            R.string.ai_channel_lists_status,
            count.format(status.confirmed),
            count.format(status.likely),
            checked,
        )
    }
}

@Composable
internal fun LocalMusicSettingsGroup(
    search: SettingsSearch,
    localMusicFolderUri: String,
    onPickLocalFolder: () -> Unit,
) {
    val filterNonMusicAudio by AppSettings.filterNonMusicAudio.collectAsStateWithLifecycle()

    SearchableSettingsGroup(search, header = stringResource(R.string.local_music)) {
        val localMusicFolderTitle = stringResource(R.string.local_music_folder)
        row(localMusicFolderTitle, "folder", "offline", "files") {
            SettingsRow(
                icon = SfIcons.Folder,
                title = localMusicFolderTitle,
                subtitle = LocalMediaRepository.selectedFolderLabel(localMusicFolderUri)
                    ?: stringResource(R.string.all_audio_folders),
                onClick = onPickLocalFolder,
            )
        }
        val useAllAudioFoldersTitle = stringResource(R.string.use_all_audio_folders)
        row(useAllAudioFoldersTitle, "folder", divided = false) {
            AnimatedVisibility(
                visible = localMusicFolderUri.isNotBlank(),
                enter = expandVertically(IosMotion.cardSpring()) + fadeIn(),
                exit = shrinkVertically(IosMotion.cardSpring()) + fadeOut(),
            ) {
                Column {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.LibraryMusic,
                        title = useAllAudioFoldersTitle,
                        subtitle = stringResource(R.string.use_all_audio_folders_subtitle),
                        onClick = { AppSettings.setLocalMusicFolderUri("") },
                    )
                }
            }
        }
        val filterNonMusicAudioTitle = stringResource(R.string.filter_non_music_audio)
        row(filterNonMusicAudioTitle, "podcast", "recording") {
            SettingsRow(
                icon = SfIcons.FilterAlt,
                title = filterNonMusicAudioTitle,
                subtitle = stringResource(R.string.filter_non_music_audio_subtitle),
                trailing = {
                    IosSwitch(
                        checked = filterNonMusicAudio,
                        onCheckedChange = AppSettings::setFilterNonMusicAudio,
                    )
                },
                onClick = { AppSettings.setFilterNonMusicAudio(!filterNonMusicAudio) },
            )
        }
    }
}
