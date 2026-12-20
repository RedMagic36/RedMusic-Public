package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import com.music.bitchord.data.lyrics.LyricsTranslation.Provider
import com.music.bitchord.data.lyrics.LyricsTranslation.Translator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The lyric translators that run on the listener's own API key: DeepL, and the
 * OpenAI, Claude and Gemini language models. [LyricsTranslation.translate]
 * comes here when one of them is chosen.
 *
 * Each is handed the song's lines as a list and has to answer with exactly as
 * many, in order. Anything else is a [Failure] rather than a best guess: a
 * translation one line out of step with the lyrics is worse than none.
 *
 * All four are called over plain HTTPS on the app's own OkHttp client, so they
 * go through the same proxy and connection pool as everything else, and none
 * of them adds an SDK to the APK.
 */
internal object Translators {

    /** Why a translator didn't answer, in words fit for Settings' Test button. */
    class Failure(message: String) : Exception(message)

    /** One text per input text, in order, and the language most of the input was in. */
    data class Answer(val texts: List<String>, val sourceLanguage: String)

    /** Characters of lyrics per request to a language model: nearly always the whole song. */
    private const val LLM_BATCH_CHARS = 6_000

    /** DeepL takes at most 50 texts a request. */
    private const val DEEPL_BATCH_TEXTS = 50

    /** Keeps a DeepL request far under its 128 KiB limit, context included. */
    private const val DEEPL_BATCH_CHARS = 20_000

    /** The song around the lines, which DeepL reads for meaning but doesn't translate or bill. */
    private const val DEEPL_CONTEXT_CHARS = 3_000

    /** Room for a whole song's translation and the thinking before it. */
    private const val CLAUDE_MAX_TOKENS = 8_000
    private const val CLAUDE_API_VERSION = "2026-10-21"
    private const val CLAUDE_FALLBACK_BETA = "server-side-fallback-2026-07-01"

    private val JSON_MEDIA = "application/json".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }

    /** A language model can take most of a minute over a long song. */
    private val client by lazy {
        Http.baseClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.SECONDS)
            .build()
    }

    /** What a structured-output Claude model is held to. */
    private val LINES_SCHEMA = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("source") { put("type", "string") }
            putJsonObject("lines") {
                put("type", "array")
                putJsonObject("items") { put("type", "string") }
            }
        }
        putJsonArray("required") {
            add("source")
            add("lines")
        }
        put("additionalProperties", false)
    }

    suspend fun translate(translator: Translator, texts: List<String>, target: String): Answer {
        if (texts.isEmpty()) return Answer(emptyList(), "")
        val answered = when (translator.provider) {
            Provider.GOOGLE -> throw IllegalArgumentException("Google is LyricsTranslation's own path")
            Provider.DEEPL -> {
                val context = texts.joinToString("\n").take(DEEPL_CONTEXT_CHARS)
                batches(texts, DEEPL_BATCH_TEXTS, DEEPL_BATCH_CHARS).map { batch ->
                    batch to deepl(translator.apiKey, batch, target, context)
                }
            }
            Provider.OPENAI -> batches(texts, Int.MAX_VALUE, LLM_BATCH_CHARS).map { it to openAi(translator, it, target) }
            Provider.CLAUDE -> batches(texts, Int.MAX_VALUE, LLM_BATCH_CHARS).map { it to claude(translator, it, target) }
            Provider.GEMINI -> batches(texts, Int.MAX_VALUE, LLM_BATCH_CHARS).map { it to gemini(translator, it, target) }
        }
        return Answer(
            texts = answered.flatMap { (_, answer) -> answer.texts },
            sourceLanguage = majority(answered.map { (batch, answer) -> answer.sourceLanguage to batch.sumOf(String::length) }),
        )
    }

    /** [texts] in order, cut wherever a batch would pass [maxTexts] or [maxChars]. */
    internal fun batches(texts: List<String>, maxTexts: Int, maxChars: Int): List<List<String>> {
        val result = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        var chars = 0
        for (text in texts) {
            if (current.isNotEmpty() && (current.size >= maxTexts || chars + text.length > maxChars)) {
                result += current
                current = mutableListOf()
                chars = 0
            }
            current += text
            chars += text.length
        }
        if (current.isNotEmpty()) result += current
        return result
    }

    /** The language that carried the most weight, lower-cased; "" when none was named. */
    private fun majority(languages: List<Pair<String, Int>>): String = languages
        .map { (language, weight) -> language.trim().lowercase(Locale.ROOT) to weight }
        .filter { (language, _) -> language.isNotEmpty() }
        .groupBy({ it.first }, { it.second })
        .maxByOrNull { (_, weights) -> weights.sum() }
        ?.key
        .orEmpty()

    // ── DeepL ───────────────────────────────────────────────────────────────

    private suspend fun deepl(key: String, texts: List<String>, target: String, context: String): Answer {
        val apiKey = key.trim()
        // Free plan keys end in ":fx" and only work against the free host.
        val host = if (apiKey.endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"
        val body = buildJsonObject {
            putJsonArray("text") { texts.forEach { add(it) } }
            put("target_lang", deeplTarget(target))
            // A lyric line is translated as the one unit it is.
            put("split_sentences", "0")
            put("preserve_formatting", true)
            if (context.isNotBlank()) put("context", context)
        }
        val request = Request.Builder()
            .url("https://$host/v2/translate")
            .header("Authorization", "DeepL-Auth-Key $apiKey")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        val root = call(request)
        return read("DeepL") {
            val translations = root.array("translations") ?: throw Failure("DeepL sent no translation")
            if (translations.size != texts.size) {
                throw Failure("DeepL sent ${translations.size} lines for ${texts.size}")
            }
            Answer(
                texts = translations.mapIndexed { index, element ->
                    (element as? JsonObject)?.string("text")?.trim()?.takeIf { it.isNotEmpty() } ?: texts[index]
                },
                sourceLanguage = majority(
                    translations.mapIndexed { index, element ->
                        (element as? JsonObject)?.string("detected_source_language").orEmpty() to texts[index].length
                    },
                ),
            )
        }
    }

    /**
     * DeepL's name for the language [tag] asks for. English and Portuguese
     * have to name a variety and Chinese a script, which a bare language
     * doesn't; the rest are the language in capitals.
     */
    internal fun deeplTarget(tag: String): String {
        val locale = Locale.forLanguageTag(tag.trim().replace('_', '-'))
        val region = locale.country.uppercase(Locale.ROOT)
        return when (val language = locale.language.lowercase(Locale.ROOT)) {
            "en" -> if (region in BRITISH_ENGLISH) "EN-GB" else "EN-US"
            "pt" -> if (region == "PT") "PT-PT" else "PT-BR"
            "zh" -> if (locale.script == "Hant" || region in TRADITIONAL_CHINESE) "ZH-HANT" else "ZH-HANS"
            "iw" -> "HE"
            "in" -> "ID"
            "no", "nn" -> "NB"
            else -> language.uppercase(Locale.ROOT)
        }
    }

    private val BRITISH_ENGLISH = setOf("GB", "IE", "AU", "NZ", "IN", "ZA")
    private val TRADITIONAL_CHINESE = setOf("TW", "HK", "MO")

    // ── The language models ─────────────────────────────────────────────────

    /** The instructions every model gets, for [count] lines into [target]. */
    internal fun systemPrompt(target: String, count: Int): String {
        val language = languageName(target)
        return """
            You translate song lyrics for the lyrics view of a music player, which shows each translated line in step with the song.

            The user message is a JSON array of the song's lines, in order. Translate every line into $language. Keep the meaning, tone and imagery of the song rather than translating word for word, but keep each line a translation of that line alone: don't merge lines, split them or move words between them. Names, and words that read the same in both languages, stay as they are. A line that labels a part of the song, such as "Chorus", is translated as a label. A line already in $language comes back as it is.

            Answer with a JSON object with two fields: "source", the BCP 47 code of the language most of the lyrics are in, and "lines", an array of exactly $count strings holding the translation of each input line, in the same order.
        """.trimIndent()
    }

    private fun userMessage(texts: List<String>): String = JsonArray(texts.map(::JsonPrimitive)).toString()

    /** "Spanish (es)", "Portuguese (Brazil) (pt-BR)", "Traditional Chinese (zh-TW)". */
    internal fun languageName(tag: String): String {
        val locale = Locale.forLanguageTag(tag.trim().replace('_', '-'))
        val name = when {
            locale.language == "zh" && (locale.script == "Hant" || locale.country in TRADITIONAL_CHINESE) ->
                "Traditional Chinese"
            locale.language == "zh" -> "Simplified Chinese"
            else -> locale.getDisplayName(Locale.ENGLISH)
        }
        return if (name.isBlank()) tag else "$name ($tag)"
    }

    /**
     * A model's answer: the JSON object [systemPrompt] asks for, found even
     * when it arrives wrapped in a code fence or a sentence. A line that came
     * back empty keeps its original rather than leaving a gap in the lyrics.
     */
    internal fun parseLines(text: String, input: List<String>): Answer {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw Failure("The answer wasn't the JSON asked for")
        val root = runCatching { json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject }
            .getOrNull() ?: throw Failure("The answer wasn't the JSON asked for")
        val lines = root.array("lines") ?: throw Failure("The answer had no lines")
        if (lines.size != input.size) throw Failure("The answer had ${lines.size} lines for ${input.size}")
        return Answer(
            texts = lines.mapIndexed { index, line ->
                (line as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
                    ?: input[index]
            },
            sourceLanguage = root.string("source")?.trim().orEmpty(),
        )
    }

    private suspend fun openAi(translator: Translator, texts: List<String>, target: String): Answer {
        val model = translator.resolvedModel
        val body = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", systemPrompt(target, texts.size))
                }
                addJsonObject {
                    put("role", "user")
                    put("content", userMessage(texts))
                }
            }
            putJsonObject("response_format") { put("type", "json_object") }
            if (openAiReasons(model)) put("reasoning_effort", "low")
        }
        val request = Request.Builder()
            .url("https://api.openai.com/v1/chat/completions")
            .header("Authorization", "Bearer ${translator.apiKey.trim()}")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        val root = call(request)
        val content = read("OpenAI") {
            val choice = root.array("choices")?.firstOrNull() as? JsonObject ?: throw Failure("OpenAI sent no answer")
            val message = choice["message"] as? JsonObject
            message?.string("refusal")?.let { throw Failure("OpenAI declined: $it") }
            if (choice.string("finish_reason") == "length") throw Failure("The answer was cut off")
            message?.string("content") ?: throw Failure("OpenAI sent no answer")
        }
        return parseLines(content, texts)
    }

    /** GPT-5 and the o-series think first; a translation needs little of it. Their chat variants take no effort. */
    internal fun openAiReasons(model: String): Boolean {
        val id = model.lowercase(Locale.ROOT)
        return (id.startsWith("gpt-5") || Regex("^o\\d").containsMatchIn(id)) && "chat" !in id
    }

    private suspend fun claude(translator: Translator, texts: List<String>, target: String): Answer {
        val model = translator.resolvedModel
        val effort = claudeTakesEffort(model)
        val structured = claudeTakesSchema(model)
        val fallbacks = claudeFallsBack(model)
        val body = buildJsonObject {
            put("model", model)
            put("max_tokens", CLAUDE_MAX_TOKENS)
            put("system", systemPrompt(target, texts.size))
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    put("content", userMessage(texts))
                }
            }
            if (effort || structured) {
                putJsonObject("output_config") {
                    if (effort) put("effort", "low")
                    if (structured) {
                        putJsonObject("format") {
                            put("type", "json_schema")
                            put("schema", LINES_SCHEMA)
                        }
                    }
                }
            }
            // A request the model's safety classifiers decline is run again on
            // the model Anthropic recommends for that kind of decline.
            if (fallbacks) put("fallbacks", "default")
        }
        val request = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", translator.apiKey.trim())
            .header("anthropic-version", CLAUDE_API_VERSION)
            .apply { if (fallbacks) header("anthropic-beta", CLAUDE_FALLBACK_BETA) }
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        val root = call(request)
        val content = read("Claude") {
            // Checked before the content, which a refusal leaves empty or partial.
            when (root.string("stop_reason")) {
                "refusal" -> throw Failure("Claude declined to translate these lyrics")
                "max_tokens" -> throw Failure("The answer was cut off")
            }
            // Thinking and fallback blocks come first; the answer is the text.
            root.array("content").orEmpty()
                .mapNotNull { block -> (block as? JsonObject)?.takeIf { it.string("type") == "text" }?.string("text") }
                .joinToString("")
        }
        return parseLines(content, texts)
    }

    /** Effort is there from the 4.6 generation on; Claude Haiku 4.5 and older reject it. */
    internal fun claudeTakesEffort(model: String): Boolean =
        Regex("^claude-(opus|sonnet|haiku|fable|mythos)-(5|4-[6-9])").containsMatchIn(model.lowercase(Locale.ROOT))

    /** The models with structured outputs; the rest are held to the JSON by the prompt alone. */
    internal fun claudeTakesSchema(model: String): Boolean =
        Regex("^claude-((fable|mythos)-5|opus-(5|4-8|4-5|4-1)|sonnet-5|haiku-(5-5|4-5))")
            .containsMatchIn(model.lowercase(Locale.ROOT))

    /** The models with a server-side fallback. Claude Haiku 5.5 has none, and older models never had one. */
    internal fun claudeFallsBack(model: String): Boolean =
        Regex("^claude-(opus-5|fable-5|sonnet-5-5)").containsMatchIn(model.lowercase(Locale.ROOT))

    private suspend fun gemini(translator: Translator, texts: List<String>, target: String): Answer {
        val model = translator.resolvedModel.removePrefix("models/")
        val url = "https://generativelanguage.googleapis.com/v1beta/models".toHttpUrl().newBuilder()
            .addPathSegment("$model:generateContent")
            .build()
        val body = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") { addJsonObject { put("text", systemPrompt(target, texts.size)) } }
            }
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { addJsonObject { put("text", userMessage(texts)) } }
                }
            }
            putJsonObject("generationConfig") { put("responseMimeType", "application/json") }
        }
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", translator.apiKey.trim())
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        val root = call(request)
        val content = read("Gemini") {
            (root["promptFeedback"] as? JsonObject)?.string("blockReason")?.let {
                throw Failure("Gemini blocked the request: $it")
            }
            val candidate = root.array("candidates")?.firstOrNull() as? JsonObject
                ?: throw Failure("Gemini sent no answer")
            when (val reason = candidate.string("finishReason")) {
                null, "STOP" -> Unit
                "MAX_TOKENS" -> throw Failure("The answer was cut off")
                else -> throw Failure("Gemini stopped: $reason")
            }
            ((candidate["content"] as? JsonObject)?.array("parts")).orEmpty()
                .mapNotNull { part ->
                    (part as? JsonObject)
                        ?.takeUnless { (it["thought"] as? JsonPrimitive)?.booleanOrNull == true }
                        ?.string("text")
                }
                .joinToString("")
        }
        return parseLines(content, texts)
    }

    // ── Transport ───────────────────────────────────────────────────────────

    /** Sends [request] and answers with the JSON object that came back, or a [Failure] saying why not. */
    private suspend fun call(request: Request): JsonObject {
        val (code, body) = try {
            client.newCall(request).await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            throw Failure(error.message?.takeIf { it.isNotBlank() } ?: "No connection")
        }
        if (code !in 200..299) throw Failure(httpFailure(code, body))
        return runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: throw Failure("The answer wasn't JSON")
    }

    /**
     * "HTTP 401: invalid x-api-key". The service's own words where it sent
     * some, all four put them in `error.message` or `message`, and a plain
     * reading of the status where it didn't.
     */
    internal fun httpFailure(code: Int, body: String): String {
        val said = runCatching {
            val root = json.parseToJsonElement(body) as? JsonObject
            (root?.get("error") as? JsonObject)?.string("message") ?: root?.string("message")
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
        val meaning = said ?: when (code) {
            401, 403 -> "The key was refused"
            404 -> "No such model"
            429 -> "Too many requests, or no credit left"
            456 -> "This month's quota is used up"
            in 500..599 -> "The service is having trouble"
            else -> null
        }
        return if (meaning == null) "HTTP $code" else "HTTP $code: $meaning"
    }

    /** Reads an answer, turning a shape nobody expected into a [Failure] instead of a crash. */
    private inline fun <T> read(service: String, block: () -> T): T = try {
        block()
    } catch (failure: Failure) {
        throw failure
    } catch (_: RuntimeException) {
        throw Failure("$service sent an answer this app doesn't understand")
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.array(key: String): List<JsonElement>? = this[key] as? JsonArray

    private suspend fun Call.await(): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val read = runCatching { response.use { it.code to it.body.string() } }
                if (!continuation.isActive) return
                read.fold(
                    onSuccess = { continuation.resume(it) },
                    onFailure = { continuation.resumeWithException(it) },
                )
            }
        })
    }
}
