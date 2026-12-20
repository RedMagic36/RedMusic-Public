package com.music.bitchord.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.settings.AppSettings

/** The main page's list of categories: a glyph and a name each, and a chevron into it. */
@Composable
fun SettingsCategoryList(onOpen: (SettingsCategory) -> Unit) {
    // Software Update wears a badge while a release is waiting, as the top
    // bar's icon does — and, like it, not for a version the user skipped.
    val update by AppUpdateChecker.available.collectAsStateWithLifecycle()
    val skippedVersion by AppSettings.skippedUpdateVersion.collectAsStateWithLifecycle()
    val updateWaiting = update?.takeUnless { it.version == skippedVersion } != null
    SettingsGroup {
        SettingsCategory.entries.forEachIndexed { index, category ->
            if (index > 0) RowDivider()
            SettingsRow(
                icon = category.icon,
                title = stringResource(category.title),
                badge = "1".takeIf { category == SettingsCategory.SOFTWARE_UPDATE && updateWaiting },
                onClick = { onOpen(category) },
            )
        }
    }
}
