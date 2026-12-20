package com.music.bitchord.data

import android.content.Context
import com.music.bitchord.data.AppUpdateChecker.CheckFailure
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.time.Instant

/**
 * Settings → Software Update → Changelog: the notes of every release on
 * GitHub, newest first, and the one-time "What's New" for the version that
 * was just installed.
 *
 * The last listing that came back is kept in the app's cache, so the page has
 * something to show offline, or while GitHub's limit for requests without a
 * sign-in is used up, and says so rather than passing it off as fresh.
 */
object Changelog {

    /** One release as the page shows it. [version] is the tag without its "v". */
    @Serializable
    data class Entry(
        val version: String,
        val title: String? = null,
        val notes: String? = null,
        val url: String,
        /** When it was published, in epoch millis, or null when GitHub didn't say. */
        val publishedAt: Long? = null,
        val preRelease: Boolean = false,
    )

    sealed interface State {
        /** The first fetch is under way and there is no saved copy to show meanwhile. */
        data object Loading : State

        /**
         * [entries] to show, newest first. [refreshing] while a newer copy is
         * being fetched; [failure] when the last attempt failed, which makes
         * these the copy saved at [savedAt].
         */
        data class Loaded(
            val entries: List<Entry>,
            val savedAt: Long,
            val refreshing: Boolean = false,
            val failure: CheckFailure? = null,
        ) : State

        /** No saved copy, and fetching one failed. */
        data class Failed(val reason: CheckFailure) : State
    }

    private const val CACHE_FILE = "changelog.json"

    /** A listing fetched this recently is shown as it is when the page opens again. */
    private const val FRESH_FOR_MS = 10 * 60 * 1000L

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Entry.serializer())

    /** Outlives the page: leaving it mid-fetch still saves what came back. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    @Volatile
    private var fetchedAt = 0L

    private val _state = MutableStateFlow<State>(State.Loading)
    val state = _state.asStateFlow()

    private val _whatsNew = MutableStateFlow<Entry?>(null)

    /** The installed version's release, once found, until the sheet showing it is closed. */
    val whatsNew = _whatsNew.asStateFlow()

    /** The page opening, or Try Again: the saved copy at once, then a fresh one unless it is new enough. */
    fun refresh(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        scope.launch { load(app, force) }
    }

    /**
     * The first launch after an update: looks up [version]'s release and, if
     * it has notes, offers them through [whatsNew]. A listing that came back
     * without that version (a build that was never published, such as a beta)
     * or with nothing written for it settles the matter; a failed fetch leaves
     * it to the next launch.
     */
    fun loadWhatsNew(context: Context, version: String) {
        val app = context.applicationContext
        scope.launch {
            val entries = load(app, force = true) ?: return@launch
            val entry = entries.firstOrNull { it.version == version }
            if (entry != null && !entry.notes.isNullOrBlank()) {
                _whatsNew.value = entry
            } else {
                AppSettings.setPendingWhatsNew("")
            }
        }
    }

    /** The What's New sheet closed: it isn't shown again for this version. */
    fun dismissWhatsNew() {
        _whatsNew.value = null
        AppSettings.setPendingWhatsNew("")
    }

    /**
     * Brings [state] up to date and answers with what was fetched, or null when
     * the fetch failed or was skipped because the copy in hand is fresh.
     */
    private suspend fun load(context: Context, force: Boolean): List<Entry>? =
        lock.withLock {
            val file = File(context.cacheDir, CACHE_FILE)
            if (_state.value !is State.Loaded) {
                readSaved(file)?.let { _state.value = it }
            }
            val shown = _state.value
            val fresh = shown is State.Loaded && shown.failure == null &&
                System.currentTimeMillis() - fetchedAt < FRESH_FOR_MS
            if (fresh && !force) return@withLock null
            if (shown is State.Loaded) _state.value = shown.copy(refreshing = true)

            when (val outcome = fetch()) {
                is Fetched.Ok -> {
                    val now = System.currentTimeMillis()
                    fetchedAt = now
                    save(file, outcome.entries)
                    _state.value = State.Loaded(outcome.entries, savedAt = now)
                    outcome.entries
                }
                is Fetched.Failed -> {
                    _state.value = when (val current = _state.value) {
                        is State.Loaded -> current.copy(refreshing = false, failure = outcome.reason)
                        else -> State.Failed(outcome.reason)
                    }
                    null
                }
            }
        }

    private sealed interface Fetched {
        data class Ok(val entries: List<Entry>) : Fetched
        data class Failed(val reason: CheckFailure) : Fetched
    }

    private fun fetch(): Fetched = try {
        val request = Request.Builder()
            .url(AppUpdateChecker.RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .build()
        Http.baseClient.newCall(request).execute().use { response ->
            when (response.code) {
                in 200..299 -> AppUpdateChecker.parseReleaseList(response.body.string())
                    ?.let { releases -> Fetched.Ok(releases.map(::entryOf)) }
                    ?: Fetched.Failed(CheckFailure.SERVER)
                404 -> Fetched.Failed(CheckFailure.NO_RELEASES)
                403, 429 -> Fetched.Failed(CheckFailure.RATE_LIMITED)
                else -> Fetched.Failed(CheckFailure.SERVER)
            }
        }
    } catch (_: IOException) {
        Fetched.Failed(CheckFailure.OFFLINE)
    } catch (_: Exception) {
        Fetched.Failed(CheckFailure.SERVER)
    }

    internal fun entryOf(release: AppUpdateChecker.Release) = Entry(
        version = release.version,
        title = release.title,
        notes = release.notes?.trim()?.takeIf { it.isNotEmpty() },
        url = release.url,
        publishedAt = release.publishedAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() },
        preRelease = release.preRelease,
    )

    private fun readSaved(file: File): State.Loaded? = runCatching {
        if (!file.isFile) return null
        State.Loaded(json.decodeFromString(serializer, file.readText()), savedAt = file.lastModified())
    }.getOrNull()

    /** Written beside the old copy and moved over it, so a process killed mid-write leaves the old one. */
    private fun save(file: File, entries: List<Entry>) {
        runCatching {
            val partial = File(file.parentFile, "$CACHE_FILE.tmp")
            partial.writeText(json.encodeToString(serializer, entries))
            if (!partial.renameTo(file)) {
                partial.copyTo(file, overwrite = true)
                partial.delete()
            }
        }
    }
}
