package com.music.bitchord.data.autoeq

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.playback.fitManualBands
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Headphone corrections from AutoEQ (github.com/jaakkopasanen/AutoEq, MIT):
 * about 8,800 models measured by oratory1990, crinacle, Rtings and others,
 * each with the curve that brings it to a neutral target.
 *
 * Nothing is fetched until someone opens the headphone list. Then the index
 * (about 850 kB, kept [INDEX_MAX_AGE_MS] on disk), and a model's GraphicEQ
 * curve (about 1.3 kB) once it is picked. The curve is fitted to the manual
 * tab's seven bands by [fitManualBands] rather than read off at their centres.
 */
object AutoEq {

    private const val TAG = "BitChord"

    const val RESULTS = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/"
    private const val INDEX_URL = RESULTS + "INDEX.md"
    private const val INDEX_FILE = "autoeq-index.md"
    private const val INDEX_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

    /** Rows a search hands back: enough to find a model, few enough to draw at once. */
    const val SEARCH_LIMIT = 60

    /**
     * One measured model. [path] is its folder under `results/` as the index
     * writes it, percent-encoded.
     */
    data class Model(val name: String, val source: String, val rig: String?, val path: String) {

        /** `over-ear`, `in-ear` or `earbud`, from the folder the result sits in. */
        val formFactor: String?
            get() = path.split('/').dropLast(1).lastOrNull()
                ?.let(::decode)
                ?.split(' ')
                ?.lastOrNull { "ear" in it.lowercase(Locale.ROOT) }

        /** Who measured it, on what, and what kind of headphone it is. */
        val subtitle: String get() = listOfNotNull(source, rig, formFactor).joinToString(" · ")

        /** What the equaliser shows once this model's curve is in force. */
        val label: String get() = "$name · $source"
    }

    // "- [Sennheiser HD 600](./oratory1990/over-ear/Sennheiser%20HD%20600) by oratory1990",
    // with " on <rig>" after the source when it measured on more than one rig.
    private val LINE = Regex("""^- \[(.+)]\(\./(.+)\) by (.+?)(?: on (.+?))?\s*$""")

    fun parseIndex(markdown: String): List<Model> = markdown.lineSequence().mapNotNull { line ->
        val m = LINE.find(line.trim()) ?: return@mapNotNull null
        Model(
            name = m.groupValues[1].trim(),
            source = m.groupValues[3].trim(),
            rig = m.groupValues[4].trim().ifEmpty { null },
            path = m.groupValues[2].trim(),
        )
    }.toList()

    /**
     * Models whose name, source and rig hold every word of [query], best
     * first: the exact name, then names starting with the query, then
     * shorter names. Words match with or without their spaces and dashes, so
     * `hd600` finds the HD 600. Ties keep the index's order, which lists a
     * model's sources in AutoEQ's own order of preference.
     */
    fun search(models: List<Model>, query: String, limit: Int = SEARCH_LIMIT): List<Model> {
        val words = query.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val wanted = query.trim().lowercase(Locale.ROOT)
        return models.asSequence()
            .filter { model ->
                val hay = "${model.name} ${model.source} ${model.rig.orEmpty()}".lowercase(Locale.ROOT)
                val compactHay = compact(hay)
                words.all { it in hay || compact(it) in compactHay }
            }
            .sortedWith(
                compareBy<Model> { it.name.lowercase(Locale.ROOT) != wanted }
                    .thenBy { !it.name.lowercase(Locale.ROOT).startsWith(wanted) &&
                        !compact(it.name.lowercase(Locale.ROOT)).startsWith(compact(wanted)) }
                    .thenBy { it.name.length },
            )
            .take(limit)
            .toList()
    }

    private fun compact(text: String): String = text.filter { it.isLetterOrDigit() }

    /** The model's GraphicEQ curve: in its folder, the folder's own name and " GraphicEQ.txt". */
    fun profileUrl(model: Model): String =
        RESULTS + model.path + "/" + model.path.substringAfterLast('/') + "%20GraphicEQ.txt"

    /**
     * The frequency and gain pairs of a `GraphicEQ:` line, or null when there
     * is none or it holds too few points to be a curve.
     */
    fun parseGraphicEq(text: String): Pair<FloatArray, FloatArray>? {
        val line = text.lineSequence().firstOrNull { it.trimStart().startsWith("GraphicEQ:", ignoreCase = true) }
            ?: return null
        val pairs = line.substringAfter(':').split(';').mapNotNull { token ->
            val parts = token.trim().split(Regex("\\s+"))
            val hz = parts.getOrNull(0)?.toFloatOrNull()
            val db = parts.getOrNull(1)?.toFloatOrNull()
            if (hz != null && db != null && hz > 0f && db.isFinite()) hz to db else null
        }.sortedBy { it.first }
        if (pairs.size < 8) return null
        return FloatArray(pairs.size) { pairs[it].first } to FloatArray(pairs.size) { pairs[it].second }
    }

    /** The seven band gains for a GraphicEQ text, or null when it holds no curve. */
    fun bandsFromGraphicEq(text: String): List<Float>? =
        parseGraphicEq(text)?.let { (hz, db) -> fitManualBands(hz, db) }

    // ── Network ───────────────────────────────────────────────────────

    private val client: OkHttpClient by lazy {
        Http.client.newBuilder()
            .callTimeout(30, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val loading = Mutex()

    @Volatile
    private var models: List<Model>? = null

    /** The list already in memory, for a page to draw before anything loads. */
    val cachedModels: List<Model>? get() = models

    /**
     * Every model, from memory, else the copy on disk while it is under
     * [INDEX_MAX_AGE_MS], else the network — falling back to an older copy
     * on disk when the network fails. Throws [IOException] when there is
     * neither.
     */
    suspend fun models(cacheDir: File): List<Model> = loading.withLock {
        models?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            val file = File(cacheDir, INDEX_FILE)
            val fresh = file.isFile && System.currentTimeMillis() - file.lastModified() < INDEX_MAX_AGE_MS
            val text = if (fresh) {
                file.readText()
            } else {
                try {
                    download(INDEX_URL).also { body ->
                        val partial = File(cacheDir, "$INDEX_FILE.part")
                        partial.writeText(body)
                        if (!partial.renameTo(file)) {
                            file.writeText(body)
                            partial.delete()
                        }
                    }
                } catch (e: IOException) {
                    if (!file.isFile) throw e
                    TrackLog.d(TAG, "autoeq index refresh failed, using the copy on disk: ${e.message}")
                    file.readText()
                }
            }
            val parsed = parseIndex(text)
            if (parsed.isEmpty()) throw IOException("the AutoEQ index lists no headphones")
            models = parsed
            parsed
        }
    }

    /** The seven band gains for [model]. Throws [IOException] when its curve can't be had. */
    suspend fun bandsFor(model: Model): List<Float> = withContext(Dispatchers.IO) {
        bandsFromGraphicEq(download(profileUrl(model)))
            ?: throw IOException("no GraphicEQ curve for ${model.name}")
    }

    private fun download(url: String): String {
        val request = Request.Builder().url(url).header("Accept", "text/plain,*/*").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return response.body.string()
        }
    }

    private fun decode(segment: String): String =
        runCatching { URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8") }.getOrDefault(segment)
}
