package com.music.bitchord.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R

/**
 * The crash screen: the last crash's report, to copy, share or take to a new
 * GitHub issue. See [CrashReporter], which opens it in its own process.
 *
 * Deliberately plain Material, on the system's colours: it leans on nothing
 * the app sets up, since whatever the app sets up is what may have failed.
 */
class CrashActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (CrashReporter.screenshotsBlocked(this)) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Opened from the app's notice about an earlier crash, rather than by a
        // crash: the app is still running underneath, so there is nothing to restart.
        val fromApp = intent.getBooleanExtra(EXTRA_FROM_APP, false)
        val report = CrashReporter.readReport(this).orEmpty()
        CrashReporter.markSeen(this)
        setContent {
            val context = LocalContext.current
            val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            MaterialTheme(colorScheme = colors) {
                BackHandler { close(fromApp) }
                CrashScreen(
                    report = report,
                    fromApp = fromApp,
                    onCopy = { copy(report, announce = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) },
                    onShare = { share(report) },
                    onReportIssue = { reportIssue(report) },
                    onRestart = { restart() },
                    onClose = { close(fromApp) },
                )
            }
        }
    }

    /** Android 13 and later confirm a copy themselves; [announce] does it before that. */
    private fun copy(report: String, announce: Boolean) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.crash_report), report))
        if (announce) Toast.makeText(this, R.string.crash_copied, Toast.LENGTH_SHORT).show()
    }

    private fun share(report: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, report.lineSequence().firstOrNull().orEmpty())
            .putExtra(Intent.EXTRA_TEXT, report)
        runCatching { startActivity(Intent.createChooser(send, null)) }
    }

    /**
     * Copies the report and opens a new issue on GitHub to paste it into.
     * Nothing of the report goes in the link: it is the listener's to read
     * before it goes anywhere.
     */
    private fun reportIssue(report: String) {
        copy(report, announce = false)
        Toast.makeText(this, R.string.crash_copied_for_issue, Toast.LENGTH_LONG).show()
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(NEW_ISSUE_URL))) }
            // No browser, as on some TVs: the address at least.
            .onFailure { Toast.makeText(this, NEW_ISSUE_URL, Toast.LENGTH_LONG).show() }
    }

    private fun restart() {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
            ?: packageManager.getLeanbackLaunchIntentForPackage(packageName)
        if (launch != null) {
            runCatching {
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        }
        finish()
    }

    private fun close(fromApp: Boolean) {
        if (fromApp) finish() else finishAndRemoveTask()
    }

    companion object {
        const val EXTRA_FROM_APP = "com.music.bitchord.crash.FROM_APP"
        private const val NEW_ISSUE_URL = "https://github.com/a1b2d56/Plonker/issues/new"
    }
}

@Composable
private fun CrashScreen(
    report: String,
    fromApp: Boolean,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onReportIssue: () -> Unit,
    onRestart: () -> Unit,
    onClose: () -> Unit,
) {
    val hasReport = report.isNotBlank()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.crash_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(R.string.crash_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                SelectionContainer {
                    Text(
                        text = if (hasReport) report else stringResource(R.string.crash_report_missing),
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onCopy, enabled = hasReport, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.crash_copy))
                }
                FilledTonalButton(onClick = onShare, enabled = hasReport, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.share))
                }
            }
            OutlinedButton(onClick = onReportIssue, enabled = hasReport, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.crash_report_issue))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onClose, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.close))
                }
                if (!fromApp) {
                    Button(onClick = onRestart, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.crash_restart))
                    }
                }
            }
        }
    }
}
