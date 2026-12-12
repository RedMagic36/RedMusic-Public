package com.music.bitchord.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import com.music.bitchord.BuildConfig
import com.music.bitchord.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * BitChord ships as a sideloaded APK off GitHub Releases rather than through
 * a store, so there's nothing to push an update notice on its own — this
 * polls the repo's "latest release" once per launch (unless Settings →
 * Software Update has turned that off) and whenever that page's Check for
 * Updates is tapped, and compares its tag against the running build.
 *
 * The update itself is also handled here: the release's `.apk` asset is
 * downloaded into the app's cache, checked against the SHA-256 GitHub
 * publishes for it and against this app's package name, and handed to the
 * system package installer, so the whole round trip stays inside the app
 * instead of bouncing out to a browser.
 */
object AppUpdateChecker {

    data class UpdateInfo(
        val version: String,
        val releaseUrl: String,
        val apkUrl: String?,
        /** The release's own Markdown body, shown as this update's "what's new". */
        val notes: String?,
        /** The file [apkUrl] points at, as the release names it. */
        val apkName: String? = null,
        /** Its size in bytes as GitHub lists it, or 0 when unknown. */
        val apkSize: Long = 0L,
        /** GitHub's checksum for it, `sha256:<hex>`, when the release has one. */
        val apkDigest: String? = null,
    )

    /** Where the last look at GitHub got to, for Settings → Software Update. */
    sealed interface CheckState {
        /** Nothing to report this run: the launch check is off, or failed quietly. */
        data object Idle : CheckState
        data object Checking : CheckState
        /** The latest release is this build or older. */
        data object UpToDate : CheckState
        /** A newer release is in [available]. */
        data object Found : CheckState
        data class Failed(val reason: CheckFailure) : CheckState
    }

    enum class CheckFailure {
        /** No answer at all: offline, no DNS, a timeout. */
        OFFLINE,
        /** GitHub's 404: the repository has no published release yet. */
        NO_RELEASES,
        /** GitHub's 403 or 429: its hourly limit for requests without a sign-in. */
        RATE_LIMITED,
        /** Any other error, or an answer that isn't a release. */
        SERVER,
    }

    private const val CACHE_SUBDIR = "updates"

    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/a1b2d56/Plonker/releases/latest"

    /** Every published release, newest first: what Settings → Software Update → Changelog lists. */
    internal const val RELEASES_URL =
        "https://api.github.com/repos/a1b2d56/Plonker/releases?per_page=30"

    /** Room left on the disk beyond the APK itself before a download starts. */
    private const val MIN_FREE_SPACE_BYTES = 16L * 1024 * 1024

    private val json = Json { ignoreUnknownKeys = true }

    /** Outlives every screen: a check or download started from one keeps going when it closes. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _available = MutableStateFlow<UpdateInfo?>(null)

    /**
     * The newer release, once a check has found one. Skip This Version doesn't
     * clear it: Settings still lists a skipped version, it just stops being
     * announced (see [com.music.bitchord.data.settings.AppSettings.skippedUpdateVersion]).
     */
    val available = _available.asStateFlow()

    private val _checkState = MutableStateFlow<CheckState>(CheckState.Idle)
    val checkState = _checkState.asStateFlow()
    private val checkLock = Mutex()

    /** Set by a tap on Check for Updates, so a check it joins still reports how it went. */
    @Volatile
    private var reportFailure = false

    private val _dialogOpen = MutableStateFlow(false)

    /** Whether the phone's update alert is up: opened at launch, from the top bar or from Settings. */
    val dialogOpen = _dialogOpen.asStateFlow()

    fun showDialog() {
        _dialogOpen.value = true
    }

    fun hideDialog() {
        _dialogOpen.value = false
    }

    /** Where this update's APK download currently stands, for the dialog's progress row. */
    sealed interface DownloadState {
        data object Idle : DownloadState
        data class Downloading(val fraction: Float) : DownloadState

        /**
         * Downloaded and checked. [installing] while the file is being handed
         * to Android's installer; [error] when the installer turned it down.
         */
        data class Ready(
            val file: File,
            val installing: Boolean = false,
            val error: String? = null,
        ) : DownloadState

        data class Failed(val message: String) : DownloadState
    }

    private val _download = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val download = _download.asStateFlow()

    /** Set from the UI thread when the user cancels; polled between network reads. */
    @Volatile
    private var downloadCancelled = false

    /** Settings' Check for Updates, run where leaving the page doesn't stop it. */
    fun checkNow() {
        reportFailure = true
        scope.launch { check(manual = true) }
    }

    /**
     * Asks GitHub for the latest release and compares its tag against this
     * build. A check already under way answers for both callers.
     *
     * Only a [manual] check leaves a failure on [checkState]: the one at
     * launch fails quietly, since nobody asked for it.
     */
    suspend fun check(manual: Boolean = false) {
        if (manual) reportFailure = true
        if (!checkLock.tryLock()) return
        try {
            _checkState.value = CheckState.Checking
            val outcome = withContext(Dispatchers.IO) { fetchLatest() }
            _checkState.value = if (outcome is CheckState.Failed && !reportFailure) CheckState.Idle else outcome
        } finally {
            if (_checkState.value == CheckState.Checking) _checkState.value = CheckState.Idle
            reportFailure = false
            checkLock.unlock()
        }
    }

    private fun fetchLatest(): CheckState = try {
        val request = Request.Builder()
            .url(LATEST_RELEASE_URL)
            .header("Accept", "application/vnd.github+json")
            .build()
        Http.baseClient.newCall(request).execute().use { response ->
            when (response.code) {
                in 200..299 -> parseRelease(response.body.string())?.let(::offer)
                    ?: CheckState.Failed(CheckFailure.SERVER)
                404 -> CheckState.Failed(CheckFailure.NO_RELEASES)
                403, 429 -> CheckState.Failed(CheckFailure.RATE_LIMITED)
                else -> CheckState.Failed(CheckFailure.SERVER)
            }
        }
    } catch (_: IOException) {
        CheckState.Failed(CheckFailure.OFFLINE)
    } catch (_: Exception) {
        CheckState.Failed(CheckFailure.SERVER)
    }

    /** What [release] means for this build, with [available] brought in line with it. */
    private fun offer(release: Release): CheckState {
        if (!isNewer(release.version, BuildConfig.VERSION_NAME)) {
            // A release a previous check found has been pulled since. Left
            // alone while its download is going or waiting to install.
            val busy = _download.value.let { it is DownloadState.Downloading || it is DownloadState.Ready }
            if (!busy) {
                _available.value = null
                _download.value = DownloadState.Idle
            }
            return CheckState.UpToDate
        }
        val apk = pickApk(release.assets, BuildConfig.UPDATE_APK_PREFIX, Build.SUPPORTED_ABIS.toList())
        val info = UpdateInfo(
            version = release.version,
            releaseUrl = release.url,
            apkUrl = apk?.url,
            notes = release.notes,
            apkName = apk?.name,
            apkSize = apk?.size ?: 0L,
            apkDigest = apk?.digest,
        )
        val previous = _available.value
        if (previous != null && previous.version != info.version) {
            // Newer again than the release already downloading or downloaded.
            cancelDownload()
            _download.value = DownloadState.Idle
        }
        _available.value = info
        return CheckState.Found
    }

    /** The parts of a GitHub release this checker reads. [version] is the tag without its "v". */
    internal data class Release(
        val version: String,
        val url: String,
        val notes: String?,
        val assets: List<Asset>,
        /** The release's own name, when it has one other than its tag. */
        val title: String? = null,
        /** When it was published, as GitHub's ISO-8601 timestamp. */
        val publishedAt: String? = null,
        /** Marked as a pre-release on GitHub. */
        val preRelease: Boolean = false,
    )

    /** One file attached to a release. */
    internal data class Asset(
        val name: String,
        val url: String,
        val size: Long,
        val digest: String?,
    )

    /** Reads a `releases/latest` answer, or null when it isn't one. Files still uploading are left out. */
    internal fun parseRelease(body: String): Release? = runCatching {
        (json.parseToJsonElement(body) as? JsonObject)?.let(::releaseFrom)
    }.getOrNull()

    /**
     * Reads a `releases` listing, newest first as GitHub sends it, or null when
     * the answer isn't a list. Entries that aren't releases are skipped, and so
     * are drafts, which only the repository's own token can see anyway.
     */
    internal fun parseReleaseList(body: String): List<Release>? = runCatching {
        val list = json.parseToJsonElement(body) as? JsonArray ?: return null
        list.mapNotNull { element ->
            val release = element as? JsonObject ?: return@mapNotNull null
            if ((release["draft"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
            releaseFrom(release)
        }
    }.getOrNull()

    private fun releaseFrom(release: JsonObject): Release? {
        val tag = release.string("tag_name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = release.string("html_url") ?: return null
        val assets = (release["assets"] as? JsonArray).orEmpty().mapNotNull { element ->
            val asset = element as? JsonObject ?: return@mapNotNull null
            val name = asset.string("name") ?: return@mapNotNull null
            val download = asset.string("browser_download_url") ?: return@mapNotNull null
            if (asset.string("state") != "uploaded") return@mapNotNull null
            Asset(
                name = name,
                url = download,
                size = (asset["size"] as? JsonPrimitive)?.longOrNull ?: 0L,
                digest = asset.string("digest"),
            )
        }
        val version = tag.removePrefix("v").removePrefix("V")
        return Release(
            version = version,
            url = url,
            notes = release.string("body"),
            assets = assets,
            // A release named after its own tag says nothing the version doesn't.
            title = release.string("name")?.trim()?.takeIf { it.isNotEmpty() && it != tag && it != version },
            publishedAt = release.string("published_at"),
            preRelease = (release["prerelease"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    /**
     * Wipes any APK left over from a previous run. Called once at cold start
     * so a downloaded update is only ever "Install Now" for the session that
     * downloaded it — the next launch starts clean rather than trying to work
     * out whether a leftover file is still good.
     */
    suspend fun clearCache(context: Context): Unit = withContext(Dispatchers.IO) {
        // Only what an earlier process left: a download this one made (the
        // activity was only recreated) is still the one Install Now means.
        if (_download.value == DownloadState.Idle) {
            File(context.cacheDir, CACHE_SUBDIR).listFiles()?.forEach { it.delete() }
        }
    }

    /**
     * One release carries the phone app and the TV app, each as a universal
     * APK plus per-ABI splits:
     *
     *     Plonker-v1.8.apk     Plonker-v1.8_arm64-v8a.apk     ...
     *     PlonkerTV-v1.8.apk   PlonkerTV-v1.8_arm64-v8a.apk   ...
     *
     * so this app's APKs are the ones named with its own [prefix]
     * ([BuildConfig.UPDATE_APK_PREFIX]) — "Plonker-" never matches a TV file,
     * since the prefix ends at the hyphen. The split for this device's own ABI
     * (the first of [abis]) comes first, so the download carries no other
     * ABI's libraries. Failing that, the universal build (no `_ABI` suffix),
     * which runs natively anywhere; only then a split for one of the device's
     * other ABIs, which would run as 32-bit or through ARM translation. A
     * release with none of these leaves [UpdateInfo.apkUrl] null and the UI
     * falls back to opening the releases page.
     */
    internal fun pickApk(assets: List<Asset>, prefix: String, abis: List<String>): Asset? {
        val apks = assets.filter {
            it.name.startsWith(prefix, ignoreCase = true) && it.name.endsWith(".apk", ignoreCase = true)
        }
        fun base(asset: Asset) = asset.name.dropLast(".apk".length)
        fun split(abi: String) = apks.firstOrNull { base(it).endsWith("_$abi") }
        return abis.firstOrNull()?.let { split(it) }
            ?: apks.firstOrNull { '_' !in base(it) }
            ?: abis.firstNotNullOfOrNull { split(it) }
    }

    /**
     * Whether a file hashing to [actualHex] is the one [digest] describes.
     * GitHub gives every asset uploaded since mid-2025 a `sha256:<hex>`
     * digest; a release without one (or with another algorithm) is let
     * through on its size and the installer's own signature check, while a
     * `sha256:` digest that doesn't match never is.
     */
    internal fun matchesDigest(actualHex: String, digest: String?): Boolean {
        val value = digest?.trim() ?: return true
        if (!value.startsWith("sha256:", ignoreCase = true)) return true
        return value.substring("sha256:".length).equals(actualHex, ignoreCase = true)
    }

    /** Starts [downloadApk] in the checker's own scope, so closing the alert doesn't stop it. */
    fun startDownload(context: Context) {
        val app = context.applicationContext
        scope.launch { downloadApk(app) }
    }

    /**
     * Streams the current update's APK into the app cache, reporting progress
     * through [download]. A finished file survives a cancelled dialog: until
     * the state is reset, "Install Now" comes straight back without a second
     * download.
     */
    suspend fun downloadApk(context: Context): Unit = withContext(Dispatchers.IO) {
        val info = _available.value ?: return@withContext
        val url = info.apkUrl ?: return@withContext
        if (_download.value is DownloadState.Downloading) return@withContext
        downloadCancelled = false
        _download.value = DownloadState.Downloading(0f)

        val outcome = runCatching { fetchApk(context, info, url) }
        _download.value = when {
            downloadCancelled -> DownloadState.Idle
            outcome.isSuccess -> DownloadState.Ready(outcome.getOrThrow())
            else -> DownloadState.Failed(failureMessage(context, outcome.exceptionOrNull()))
        }
    }

    /** A download that failed for a reason the alert can name. */
    private class UpdateFailure(@param:StringRes val text: Int, val code: Int = 0) : Exception()

    private fun failureMessage(context: Context, error: Throwable?): String = when {
        error is UpdateFailure && error.code != 0 -> context.getString(error.text, error.code)
        error is UpdateFailure -> context.getString(error.text)
        else -> context.getString(R.string.update_download_failed_network)
    }

    private fun fetchApk(context: Context, info: UpdateInfo, url: String): File {
        val dir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        // Drop anything left over from an earlier attempt.
        dir.listFiles()?.forEach { it.delete() }
        val safeVersion = info.version.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(32)
        val partial = File(dir, "plonker-$safeVersion.apk.part")
        val target = File(dir, "plonker-$safeVersion.apk")
        val sha256 = MessageDigest.getInstance("SHA-256")

        Http.baseClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw UpdateFailure(R.string.update_download_failed_http, response.code)
            val body = response.body
            val total = info.apkSize.takeIf { it > 0 } ?: body.contentLength().takeIf { it > 0 }
            if (total != null && dir.usableSpace < total + MIN_FREE_SPACE_BYTES) {
                throw UpdateFailure(R.string.update_not_enough_space)
            }
            var readTotal = 0L
            var shownPercent = -1
            body.byteStream().use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (downloadCancelled) throw IOException("Cancelled")
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        sha256.update(buffer, 0, read)
                        readTotal += read
                        if (info.apkSize > 0 && readTotal > info.apkSize) {
                            throw UpdateFailure(R.string.update_download_failed_checksum)
                        }
                        if (total != null) {
                            // Whole percents only, rather than a new state for every 64 KB.
                            val percent = (readTotal * 100 / total).toInt().coerceIn(0, 100)
                            if (percent != shownPercent) {
                                shownPercent = percent
                                _download.value = DownloadState.Downloading(percent / 100f)
                            }
                        }
                    }
                }
            }
            if (info.apkSize > 0 && readTotal != info.apkSize) {
                throw UpdateFailure(R.string.update_download_failed_checksum)
            }
        }

        val actual = sha256.digest().joinToString("") { "%02x".format(it) }
        if (!matchesDigest(actual, info.apkDigest)) {
            partial.delete()
            throw UpdateFailure(R.string.update_download_failed_checksum)
        }
        if (!partial.renameTo(target)) throw IOException("Couldn't move the download into place")
        // An APK for another package would install as a second app instead of
        // updating this one (the dev build reading the prod release, or a
        // mislabelled file), and Android refuses an older build anyway. The
        // same version code is let through, so a beta's tester still gets the
        // release it was testing toward. A different signing key is the
        // installer's to refuse.
        @Suppress("DEPRECATION")
        val archive = context.packageManager.getPackageArchiveInfo(target.path, 0)
        val isUpdate = archive != null &&
            archive.packageName == context.packageName &&
            archive.longVersionCode >= BuildConfig.VERSION_CODE
        if (!isUpdate) {
            target.delete()
            throw UpdateFailure(R.string.update_download_failed_package)
        }
        return target
    }

    /** Stops an in-flight download; the next read loop sees this and bails. */
    fun cancelDownload() {
        downloadCancelled = true
    }

    /** Back to square one after a failure, so the dialog offers Download again. */
    fun resetDownload() {
        _download.value = DownloadState.Idle
    }

    /**
     * Hands a downloaded APK to the system installer, through a
     * [PackageInstaller] session whose outcome comes back to
     * [UpdateInstallReceiver] — so a refusal shows up in the alert instead of
     * the installer just closing.
     *
     * Sideloaded apps need the user's blessing per app ("install unknown apps");
     * without it the install goes nowhere on most ROMs, so the user is sent to
     * that one switch first and taps Install again after. Some TV builds have
     * no such settings screen; there the session is committed anyway and the
     * installer shows its own "not allowed" prompt with a way in.
     */
    fun installApk(context: Context, file: File) {
        val app = context.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            val opened = runCatching {
                app.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .setData(Uri.parse("package:${app.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.isSuccess
            if (opened) return
        }
        val ready = _download.value as? DownloadState.Ready
        if (ready?.installing == true) return
        if (ready != null) _download.value = ready.copy(installing = true, error = null)

        scope.launch {
            val installer = app.packageManager.packageInstaller
            var sessionId = -1
            runCatching {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(app.packageName)
                    setSize(file.length())
                }
                sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    file.inputStream().use { input ->
                        session.openWrite("base.apk", 0, file.length()).use { output ->
                            input.copyTo(output)
                            session.fsync(output)
                        }
                    }
                    // Mutable so the installer can fill in the status extras.
                    val callback = PendingIntent.getBroadcast(
                        app,
                        sessionId,
                        Intent(app, UpdateInstallReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(callback.intentSender)
                }
            }.onFailure {
                if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
                onInstallResult(app, PackageInstaller.STATUS_FAILURE)
            }
        }
    }

    /**
     * The installer's answer, from [UpdateInstallReceiver]. Success needs
     * nothing here: Android replaces the app, which ends this process. The
     * user backing out of the system prompt isn't an error either.
     */
    internal fun onInstallResult(context: Context, status: Int) {
        val ready = _download.value as? DownloadState.Ready ?: return
        val error = when (status) {
            PackageInstaller.STATUS_SUCCESS,
            PackageInstaller.STATUS_PENDING_USER_ACTION,
            PackageInstaller.STATUS_FAILURE_ABORTED,
            -> null
            PackageInstaller.STATUS_FAILURE_CONFLICT -> context.getString(R.string.update_install_conflict)
            PackageInstaller.STATUS_FAILURE_STORAGE -> context.getString(R.string.update_not_enough_space)
            else -> context.getString(R.string.update_install_failed)
        }
        _download.value = ready.copy(installing = false, error = error)
    }

    /** A version split into its numeric dotted parts and whether it carries a "-suffix" (e.g. "-beta2"). */
    private data class ParsedVersion(val parts: List<Int>, val isPreRelease: Boolean)

    private fun parseVersion(raw: String): ParsedVersion {
        val dash = raw.indexOf('-')
        val base = if (dash >= 0) raw.substring(0, dash) else raw
        return ParsedVersion(base.split(".").map { it.toIntOrNull() ?: 0 }, dash >= 0)
    }

    /**
     * Numeric, dot-separated comparison — "1.10" outranks "1.9" — with one
     * extra rule: a "-betaN" build (see the debug build type's
     * `versionNameSuffix` in app/build.gradle.kts) is treated as older than a
     * plain release of the same numbers, since the beta by definition predates
     * the tag it was testing toward. Without this, a beta and the release it
     * matches compare equal and testers never get nudged onto the real build.
     */
    internal fun isNewer(latest: String, current: String): Boolean {
        val l = parseVersion(latest)
        val c = parseVersion(current)
        for (i in 0 until maxOf(l.parts.size, c.parts.size)) {
            val a = l.parts.getOrElse(i) { 0 }
            val b = c.parts.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return c.isPreRelease && !l.isPreRelease
    }
}
