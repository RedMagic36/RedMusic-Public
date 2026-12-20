package com.music.bitchord.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat

/**
 * Where Android reports on the update [AppUpdateChecker.installApk] committed.
 * Reached only through that session's own PendingIntent, so not exported.
 */
class UpdateInstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        var status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // The system's "Do you want to update this app?" prompt, which is
            // the user's to answer. Its answer comes back here as a second status.
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            val shown = confirm != null && runCatching {
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (!shown) status = PackageInstaller.STATUS_FAILURE
        }
        AppUpdateChecker.onInstallResult(context.applicationContext, status)
    }
}
