package com.music.bitchord.ui.screens

// Ported from BitChord (github.com/kushagrasinghx/BitChord, GPL-3.0).

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.music.bitchord.R
import com.music.bitchord.data.backup.DriveBackup
import com.music.bitchord.data.backup.RemoteDevice
import com.music.bitchord.ui.components.ConfirmationAlert
import com.music.bitchord.ui.components.IosModalContainer
import com.music.bitchord.ui.components.TextValueAlert
import dev.chrisbanes.haze.HazeState

/**
 * The questions Google Drive backup asks: disconnect, remove a device, restore
 * as one, rename this phone. One holder rather than four `remember`s, kept in
 * [com.music.bitchord.ui.navigation.AppAlertState] with the app's other
 * root-level alerts.
 */
@Stable
class DriveBackupAlerts {
    var disconnect by mutableStateOf(false)
    var remove by mutableStateOf<RemoteDevice?>(null)
    var restore by mutableStateOf<RemoteDevice?>(null)

    /** This phone's device name being edited, or null. */
    var renaming by mutableStateOf<String?>(null)
}

/**
 * Draws whichever of [alerts] is up, in the app's frosted alert like every
 * other confirmation, which is why it lives at the root, where [hazeState]
 * is, rather than on the pages that raise them.
 *
 * [onRestoreStarted] lets the root step back from the device chooser to the
 * backup page, where the progress bar shows the restore running.
 */
@Composable
fun DriveBackupAlertsHost(
    alerts: DriveBackupAlerts,
    hazeState: HazeState,
    onRestoreStarted: () -> Unit,
) {
    val context = LocalContext.current

    IosModalContainer(
        visible = alerts.disconnect,
        onDismiss = { alerts.disconnect = false },
    ) {
        ConfirmationAlert(
            hazeState = hazeState,
            title = stringResource(R.string.drive_disconnect_confirm_title),
            description = stringResource(R.string.drive_disconnect_confirm_body),
            confirmLabel = stringResource(R.string.disconnect),
            onConfirm = {
                DriveBackup.clearResult()
                DriveBackup.disconnect(context)
                alerts.disconnect = false
            },
            onDismiss = { alerts.disconnect = false },
        )
    }

    IosModalContainer(
        item = alerts.remove,
        onDismiss = { alerts.remove = null },
    ) { device ->
        val mine = device.deviceId == DriveBackup.settings.value.identity.deviceId
        ConfirmationAlert(
            hazeState = hazeState,
            title = stringResource(R.string.drive_remove_confirm_title, device.name),
            description = stringResource(
                if (mine) R.string.drive_delete_mine_body else R.string.drive_remove_confirm_body,
            ),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                DriveBackup.remove(context, device)
                alerts.remove = null
            },
            onDismiss = { alerts.remove = null },
        )
    }

    IosModalContainer(
        item = alerts.restore,
        onDismiss = { alerts.restore = null },
    ) { device ->
        ConfirmationAlert(
            hazeState = hazeState,
            title = stringResource(R.string.drive_restore_confirm_title, device.name),
            description = stringResource(R.string.drive_restore_confirm_body, device.name),
            confirmLabel = stringResource(R.string.drive_restore_action),
            onConfirm = {
                DriveBackup.clearResult()
                DriveBackup.restoreAs(context, device)
                alerts.restore = null
                onRestoreStarted()
            },
            onDismiss = { alerts.restore = null },
        )
    }

    IosModalContainer(
        item = alerts.renaming,
        onDismiss = { alerts.renaming = null },
    ) { name ->
        TextValueAlert(
            hazeState = hazeState,
            title = stringResource(R.string.drive_rename_title),
            message = stringResource(R.string.drive_rename_message),
            placeholder = DriveBackup.deviceName(),
            value = name,
            onValueChange = { alerts.renaming = it.take(60) },
            onSave = {
                DriveBackup.rename(name)
                alerts.renaming = null
            },
            onDismiss = { alerts.renaming = null },
            saveEnabled = name.isNotBlank(),
        )
    }
}
