package com.music.bitchord.crash

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import com.music.bitchord.BuildConfig
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

/**
 * Shows a crash instead of the app just vanishing: what went wrong is written
 * to a file, and [CrashActivity] puts it up with Copy and Share, ready to paste
 * into a GitHub issue.
 *
 * The screen runs in a process of its own, `:crash`, since the one that
 * crashed can't be trusted to draw anything, and BitChordApplication starts
 * nothing else there. Only a crash the listener is looking at, or one while
 * the app is opening, gets the screen. One in the background, the playback
 * service's with the screen off say, goes to Android as it always did, and the
 * report is offered once on the next launch instead.
 *
 * The report holds the app and Android versions, the device model, the time
 * and the stack trace, nothing else, and it stays on the device until the
 * listener copies or shares it.
 */
object CrashReporter {
    private const val TAG = "CrashReporter"
    private const val REPORT_FILE = "crash-report.txt"
    /** There, while a report hasn't been on screen yet. */
    private const val UNSEEN_FILE = "crash-report.unseen"
    private const val PROCESS_SUFFIX = ":crash"

    /** Past this the trace is cut: more than any real stack, and still small enough to paste. */
    private const val MAX_TRACE_CHARS = 64 * 1024

    /**
     * A crash this soon after the last report goes to Android instead of the
     * crash screen, so one that comes straight back can't go round in a loop.
     */
    private const val LOOP_WINDOW_MS = 3_000L

    /** Activities between onStart and onStop. Only the main thread changes it. */
    @Volatile
    private var startedActivities = 0

    /** Whether this is the crash screen's process, where the rest of the app must not start. */
    fun isCrashProcess(): Boolean = Application.getProcessName().endsWith(PROCESS_SUFFIX)

    /** Takes over uncaught exceptions for this process. Called first thing in Application.onCreate. */
    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities--
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Whatever goes wrong in here, the crash still has to end the process.
            runCatching { showReport(app, thread, error) }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
        }
    }

    /**
     * Writes the report and, when the listener can see the app, opens the crash
     * screen and ends the process. Returns when Android is to have the crash.
     */
    private fun showReport(app: Application, thread: Thread, error: Throwable) {
        val file = File(app.filesDir, REPORT_FILE)
        val looping = System.currentTimeMillis() - file.lastModified() < LOOP_WINDOW_MS
        val text = describe(app, thread, error)
        val partial = File(app.filesDir, "$REPORT_FILE.tmp")
        partial.writeText(text)
        if (!partial.renameTo(file)) file.writeText(text)
        // Before the screen is asked for, and cleared by it: if Android doesn't
        // let it open, the next launch still offers the report.
        File(app.filesDir, UNSEEN_FILE).createNewFile()
        if (looping || !(startedActivities > 0 || opening())) return
        // What Android would have logged, had it been handed the crash.
        Log.e(TAG, "FATAL EXCEPTION: ${thread.name}", error)
        app.startActivity(
            Intent(app, CrashActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        Process.killProcess(Process.myPid())
        exitProcess(10)
    }

    /** The app is coming up on screen: the process is the top one before any activity has started. */
    private fun opening(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun describe(context: Context, thread: Thread, error: Throwable): String {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val time = OffsetDateTime.now().withNano(0).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        return buildString {
            append(context.getString(R.string.app_name)).append(' ').append(BuildConfig.VERSION_NAME)
            append(" (").append(BuildConfig.VERSION_CODE).append(", ")
            append(BuildConfig.FLAVOR).append(' ').append(BuildConfig.BUILD_TYPE).append(")\n")
            append("Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            append("ABI: ").append(Build.SUPPORTED_ABIS.joinToString()).append('\n')
            append("Time: ").append(time).append('\n')
            append("Thread: ").append(thread.name).append("\n\n")
            if (trace.length > MAX_TRACE_CHARS) {
                append(trace, 0, MAX_TRACE_CHARS).append("\n… (cut)\n")
            } else {
                append(trace)
            }
        }
    }

    /** The last crash's report, or null when there has been none. */
    fun readReport(context: Context): String? =
        runCatching { File(context.filesDir, REPORT_FILE).takeIf { it.isFile }?.readText() }.getOrNull()

    /** A report the listener hasn't seen: a crash in the background, or a screen Android didn't open. */
    fun hasUnseenReport(context: Context): Boolean =
        File(context.filesDir, UNSEEN_FILE).exists() && File(context.filesDir, REPORT_FILE).isFile

    fun markSeen(context: Context) {
        File(context.filesDir, UNSEEN_FILE).delete()
    }

    /** The crash screen for the last report, opened from within the app rather than by a crash. */
    fun viewIntent(context: Context): Intent =
        Intent(context, CrashActivity::class.java).putExtra(CrashActivity.EXTRA_FROM_APP, true)

    /** Block Screenshots, read from storage: AppSettings doesn't open in the crash screen's process. */
    internal fun screenshotsBlocked(context: Context): Boolean =
        context.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(AppSettings.KEY_BLOCK_SCREENSHOTS, false)
}
