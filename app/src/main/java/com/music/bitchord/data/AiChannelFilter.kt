package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.AiChannelList
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * The lists behind Hide AI-generated music: the AI music channels AiSList
 * (https://aisloplist.com) has confirmed, and the ones it marks as likely,
 * downloaded from its GitHub repository and kept on the device. (As in
 * ArchiveTune, github.com/rukamori/ArchiveTune, GPL-3.0.)
 *
 * Nothing is downloaded or held in memory while the setting is off. While it
 * is on, the lists the device has are read at once, and GitHub is asked for a
 * newer copy once a day. That costs a few hundred bytes when nothing changed,
 * because each copy is kept with the tag GitHub served it under, and GitHub
 * answers "not modified" to that tag. A failed download leaves the lists the
 * device already has in use, and is tried again an hour later.
 *
 * Kept in the no-backup folder: the lists are GitHub's to serve again, not
 * the listener's data, and would only make Android's backup bigger.
 */
object AiChannelFilter {

    /** AiSList's own page, credited in Settings. */
    const val ABOUT_URL = "https://aisloplist.com"

    private const val LISTS_URL = "https://raw.githubusercontent.com/Override92/AiSList/main/AiSList"

    private enum class Kind(val url: String) {
        CONFIRMED("$LISTS_URL/aislist_blocklist.txt"),
        LIKELY("$LISTS_URL/aislist_warnlist.txt"),
        ;

        val fileName: String get() = "${name.lowercase()}.txt"
        val tagKey: String get() = "etag_${name.lowercase()}"
    }

    /** What asking GitHub for one list came to. */
    private sealed interface Fetch {
        /** GitHub's copy is the one the device has. */
        data object Unchanged : Fetch
        data class Fresh(val list: AiChannelList) : Fetch
        data object Failed : Fetch
    }

    private const val PREFS = "bitchord_ai_channels"
    private const val KEY_CHECKED_AT = "checked_at"
    private const val DIRECTORY = "ai_channels"
    private const val CHECK_EVERY_MS = 24 * 60 * 60 * 1000L
    private const val RETRY_AFTER_MS = 60 * 60 * 1000L

    /**
     * A list bigger than this is not the list this was written against. The
     * confirmed one was 1.5 MB in December 2026, for some 90,000 channels.
     */
    private const val MAX_BYTES = 16L * 1024 * 1024
    private const val TAG = "BitChord"

    /** What Settings shows under the lists' row. */
    data class Status(
        val confirmed: Int = 0,
        val likely: Int = 0,
        /** When GitHub last answered for both lists; 0 for never. */
        val checkedAt: Long = 0L,
        val updating: Boolean = false,
        /** The last update failed. The lists the device has stay in use. */
        val failed: Boolean = false,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _active = MutableStateFlow<AiChannelList?>(null)

    /**
     * The channels to leave out now. Null while the setting is off, and until
     * there is a list to leave anything out by.
     */
    val active: StateFlow<AiChannelList?> = _active.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val lists = mutableMapOf<Kind, AiChannelList>()
    private lateinit var directory: File
    private lateinit var prefs: SharedPreferences

    /** Follows the two switches from here on. After [AppSettings.init]. */
    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        directory = File(context.noBackupFilesDir, DIRECTORY)
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _status.update { it.copy(checkedAt = prefs.getLong(KEY_CHECKED_AT, 0L)) }
        scope.launch {
            // Either switch starts this over; only the first decides whether
            // anything is loaded, and publish() reads the second.
            AppSettings.hideAiMusic.combine(AppSettings.hideLikelyAiMusic) { on, _ -> on }
                .collectLatest { on ->
                    if (!on) {
                        lock.withLock { lists.clear() }
                        publish()
                        return@collectLatest
                    }
                    lock.withLock { readKept() }
                    publish()
                    while (true) {
                        val wait = prefs.getLong(KEY_CHECKED_AT, 0L) + CHECK_EVERY_MS - System.currentTimeMillis()
                        if (wait > 0) delay(wait)
                        val answered = update()
                        publish()
                        if (!answered) delay(RETRY_AFTER_MS)
                    }
                }
        }
    }

    /** Asks GitHub for the lists now, as the lists' row in Settings does. */
    fun updateNow() {
        if (!this::prefs.isInitialized) return
        scope.launch {
            update()
            publish()
        }
    }

    private suspend fun publish() {
        _active.value = lock.withLock {
            if (!AppSettings.hideAiMusic.value) return@withLock null
            val confirmed = lists[Kind.CONFIRMED] ?: AiChannelList.EMPTY
            val shown = if (AppSettings.hideLikelyAiMusic.value) {
                confirmed + (lists[Kind.LIKELY] ?: AiChannelList.EMPTY)
            } else {
                confirmed
            }
            shown.takeUnless { it.isEmpty() }
        }
    }

    /** The lists the device has, read once while the setting is on. Under [lock]. */
    private fun readKept() {
        Kind.entries.forEach { kind ->
            if (kind in lists) return@forEach
            val text = runCatching { File(directory, kind.fileName).takeIf(File::isFile)?.readText() }
                .getOrNull() ?: return@forEach
            AiChannelList.parse(text).takeUnless { it.isEmpty() }?.let { lists[kind] = it }
        }
        _status.update { it.copy(confirmed = count(Kind.CONFIRMED), likely = count(Kind.LIKELY)) }
    }

    private fun count(kind: Kind): Int = lists[kind]?.size ?: 0

    /** Asks GitHub for both lists. Whether it answered for both. */
    private suspend fun update(): Boolean = lock.withLock {
        _status.update { it.copy(updating = true) }
        try {
            readKept()
            val fetched = coroutineScope {
                Kind.entries.map { kind -> async { kind to fetch(kind) } }.awaitAll()
            }
            fetched.forEach { (kind, result) -> if (result is Fetch.Fresh) lists[kind] = result.list }
            val answered = fetched.none { (_, result) -> result == Fetch.Failed }
            val now = System.currentTimeMillis()
            if (answered) prefs.edit().putLong(KEY_CHECKED_AT, now).apply()
            _status.update {
                it.copy(
                    confirmed = count(Kind.CONFIRMED),
                    likely = count(Kind.LIKELY),
                    checkedAt = if (answered) now else it.checkedAt,
                    failed = !answered,
                )
            }
            answered
        } finally {
            _status.update { it.copy(updating = false) }
        }
    }

    /** One list from GitHub, kept on the device when it is new. Under [lock], called from [update]. */
    private fun fetch(kind: Kind): Fetch {
        val file = File(directory, kind.fileName)
        // Only a copy that is here and was read is worth asking "changed?" about.
        val tag = prefs.getString(kind.tagKey, null)?.takeIf { kind in lists }
        val request = Request.Builder().url(kind.url)
            .apply { if (tag != null) header("If-None-Match", tag) }
            .build()
        return try {
            Http.client.newCall(request).execute().use { response ->
                if (response.code == 304 && tag != null) return Fetch.Unchanged
                if (!response.isSuccessful) {
                    TrackLog.d(TAG, "AI channel list ${kind.fileName}: HTTP ${response.code}")
                    return Fetch.Failed
                }
                val source = response.body.source()
                // Past the cap it is not this list: left unread.
                if (source.request(MAX_BYTES + 1)) return Fetch.Failed
                val text = source.buffer.readUtf8()
                val list = AiChannelList.parse(text)
                // An empty list would quietly turn the filter off: the last one stays.
                if (list.isEmpty()) return Fetch.Failed
                keep(file, text)
                prefs.edit().putString(kind.tagKey, response.header("ETag")).apply()
                Fetch.Fresh(list)
            }
        } catch (e: IOException) {
            TrackLog.d(TAG, "AI channel list ${kind.fileName} failed: ${e.message}")
            Fetch.Failed
        }
    }

    /** Writes [text] to [file] whole or not at all, since half a list would read as a shorter one. */
    private fun keep(file: File, text: String) {
        directory.mkdirs()
        val partial = File(directory, "${file.name}.part")
        partial.writeText(text)
        if (!partial.renameTo(file)) {
            file.delete()
            if (!partial.renameTo(file)) throw IOException("couldn't keep ${file.name}")
        }
    }
}
