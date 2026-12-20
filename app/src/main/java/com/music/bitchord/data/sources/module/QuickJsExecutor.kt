package com.music.bitchord.data.sources.module

import android.util.Log
import com.music.bitchord.data.TrackLog
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.AsyncFunctionBinding
import com.dokar.quickjs.binding.FunctionBinding
import com.dokar.quickjs.binding.define
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.Locale

/**
 * Sandboxed QuickJS engine pool for executing module JS.
 *
 * Modules commonly stash session/auth state in top-level variables set up
 * once at load time (e.g. an eager token pre-fetch). The old one-shot
 * executor re-evaluated the whole script on every function call, so that
 * state never survived from `searchTracks()` to `getStreamUrl()` — each
 * ran in its own throwaway VM. Keeping one engine alive per loaded module,
 * reused across calls, is what a normal module host does and what these
 * modules assume. LRU-capped at [MAX_MODULES]; least-recently-used is
 * evicted to make room rather than refusing to load past the cap.
 *
 * ### Why a module gets several engines and not one
 *
 * A QuickJS VM is a single-threaded interpreter and [callExport] drives it
 * across two `evaluate` calls with the answer parked in a global in between.
 * Both of those make one engine strictly one call at a time: two callers
 * sharing it would interleave their `evaluate`s inside the interpreter, and
 * even if they didn't, the second would overwrite `__spine_resolved_json`
 * before the first had read it — so one track's download would quietly receive
 * another track's stream URL. That was survivable while downloads drained one
 * at a time and playback asked for one track at a time; it is not survivable
 * with several downloads in flight.
 *
 * Serialising on a single engine would be correct and would also give all the
 * concurrency back, since a module's own HTTP fetches happen *inside* the VM
 * and hold it for their whole duration — measured at 7.7s for one module on
 * one query. So each module gets a small pool instead: [ENGINES_PER_MODULE]
 * independent VMs, each handed to one caller at a time, growing lazily so a
 * module nobody is hammering still costs exactly one.
 *
 * Ported from Convx's `QuickJsExecutor`, with the pool added.
 */
internal object QuickJsExecutor {

    private const val TAG = "BitChord"

    /** The most of one response a module is handed. A music API's biggest JSON is a few MB. */
    private const val MAX_RESPONSE_BYTES = 16L * 1024 * 1024

    /**
     * An engine's heap: eight times [MAX_RESPONSE_BYTES], the ratio upstream
     * BitChord set (64 MB for its 8 MB responses), since a response is held
     * as a string and then parsed again inside the VM.
     * (Ported from BitChord, github.com/kushagrasinghx/BitChord, GPL-3.0.)
     */
    private const val MEMORY_LIMIT_BYTES = 128L * 1024 * 1024

    /** JavaScript running time allowed per evaluation, awaited fetches not counted. */
    private const val EVALUATION_TIMEOUT_MS = 60_000L

    /**
     * How many modules stay resident.
     *
     * Has to cover a whole index, not a working set. A search fans out to
     * *every* module at once, so a cap below the index size means each search
     * evicts engines the same search is still using — and the eviction is
     * invisible to [ModuleManager], which caches the load separately and goes
     * on reporting a hit for an engine that is gone. What that produced was
     * `Module … is not loaded` on the stream call for whichever modules lost
     * the race, one wasted attempt per track, on every track. Four was the
     * ported default and is below the size of a real index.
     */
    private const val MAX_MODULES = 12

    /**
     * How many callers one module can serve at once.
     *
     * Each is a whole interpreter with the module's script evaluated into it,
     * so this is not free — and each costs whatever the module does at load
     * time, which for several of them is an eager token fetch. Three is sized
     * against the download queue's own width: enough that the workers are not
     * queueing behind each other on the one slow module in the index, few
     * enough that a three-module index is nine VMs and not thirty.
     */
    private const val ENGINES_PER_MODULE = 3

    /**
     * One module's interpreters, and the source to make more from.
     *
     * [free] is the ones nobody is inside right now. It is unbounded and only
     * ever holds engines this pool made, so a send to it cannot fail or block;
     * a receive is a caller waiting its turn.
     */
    private class Pool(val jsCode: String, val fetchBase: String) {
        val free = Channel<QuickJs>(Channel.UNLIMITED)
        val lock = Mutex()
        /** Engines made or being made — the claim that stops two callers both growing the pool. */
        var started = 0
        /** Engines actually made, for closing them on unload. Guarded by [lock]. */
        val made = mutableListOf<QuickJs>()

        /**
         * Callers inside one of [made] right now.
         *
         * Read by eviction before anything is closed. An interpreter in the
         * middle of a call is running somebody's track: closing it under them
         * is a native crash at best and another track's answer at worst, so a
         * busy module is never a candidate.
         * (Ported from BitChord, github.com/kushagrasinghx/BitChord, GPL-3.0.)
         */
        val inUse = java.util.concurrent.atomic.AtomicInteger()
    }

    /** Whether [moduleId] still has a live pool, i.e. hasn't been evicted. */
    fun isLoaded(moduleId: String): Boolean =
        synchronized(engineLock) { pools.containsKey(moduleId) }

    private val safeDns = Dns { hostname ->
        val addresses = Dns.SYSTEM.lookup(hostname)
        for (addr in addresses) {
            if (isPrivateOrLocalAddress(addr)) {
                throw SecurityException("Module network access to private or local network address ($hostname -> ${addr.hostAddress}) is blocked")
            }
        }
        addresses
    }

    private val syncHttpClient by lazy { moduleHttpClient() }

    /**
     * The client a module's `fetch` goes through.
     *
     * [safeDns] alone is not enough: OkHttp never looks up a host that is
     * already an IP address, and it follows redirects, so a module (or the API
     * it calls) answering `302 Location: http://192.168.1.1/` would get the
     * router's page back without the DNS check ever running. The network
     * interceptor runs on every hop, redirects included, once the connection is
     * made and before any of the request is sent, and judges the address
     * actually connected to. Behind a proxy that address is the proxy's, so the
     * hop's own host is judged instead.
     *
     * [blocked] is the test seam: a JVM test has only loopback to stand in for
     * both a public API and a device on the LAN.
     */
    internal fun moduleHttpClient(
        dns: Dns = safeDns,
        blocked: (InetSocketAddress) -> Boolean = { isPrivateOrLocalAddress(it.address) },
    ): OkHttpClient = OkHttpClient.Builder()
        .dns(dns)
        .addNetworkInterceptor(Interceptor { chain ->
            val request = chain.request()
            val route = chain.connection()?.route()
            val target = if (route != null && route.proxy.type() == Proxy.Type.DIRECT) {
                route.socketAddress.takeUnless { it.isUnresolved }
            } else {
                null
            }
            val refused = if (target != null) blocked(target) else isPrivateOrLocalAddress(request.url.host)
            if (refused) {
                throw SecurityException(
                    "Module network access to private or local network address " +
                        "${target?.address?.hostAddress ?: request.url.host} is blocked",
                )
            }
            if (com.music.bitchord.data.webdav.WebDavAuth.shouldAuthorize(request.url.toString())) {
                throw SecurityException("Module network access to private WebDAV storage endpoint is blocked")
            }
            chain.proceed(request)
        })
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val engineLock = Any()

    /**
     * Which modules may be closed to make room, oldest used first.
     *
     * A busy module is skipped rather than waited for: the caller asking for
     * room is itself a search, and blocking it until another module's request
     * comes back would turn parallel lookups into a queue, the exact latency
     * the pool exists to remove. [excess] is how many slots are wanted; fewer
     * are returned when fewer are idle, including none.
     * (Ported from BitChord, github.com/kushagrasinghx/BitChord, GPL-3.0.)
     */
    internal fun evictionVictims(
        lruOrder: List<String>,
        inUse: (String) -> Int,
        excess: Int,
    ): List<String> {
        if (excess <= 0) return emptyList()
        return lruOrder.filter { inUse(it) == 0 }.take(excess)
    }

    /** LRU map: access-ordered so the oldest-used entry is first. */
    private val pools = LinkedHashMap<String, Pool>(16, 0.75f, true)

    // ── Load ─────────────────────────────────────────────────────────────

    suspend fun loadModule(moduleId: String, jsCode: String, fetchBase: String = ""): Result<Unit> {
        val evicted = synchronized(engineLock) {
            if (pools.containsKey(moduleId)) {
                TrackLog.d(TAG, "QuickJsExecutor.loadModule($moduleId) — ENGINE CACHE HIT")
                return Result.success(Unit)
            }
            buildList {
                // Only a pool nobody is inside may be closed. When every one
                // is busy the cap is briefly exceeded instead of violated: the
                // work in flight is what bounds it, and it drains. Evicting
                // blindly is what closed an interpreter mid-call.
                // (Ported from BitChord, github.com/kushagrasinghx/BitChord, GPL-3.0.)
                if (pools.size >= MAX_MODULES) {
                    val victims = evictionVictims(
                        lruOrder = pools.keys.toList(),
                        inUse = { id -> pools[id]?.inUse?.get() ?: 0 },
                        excess = pools.size - MAX_MODULES + 1,
                    )
                    victims.forEach { id ->
                        TrackLog.d(TAG, "  Evicting LRU module engine: $id")
                        pools.remove(id)?.let { addAll(it.made) }
                    }
                }
            }
        }
        evicted.forEach { runCatching { it.close() } }

        TrackLog.d(TAG, "QuickJsExecutor.loadModule($moduleId) fetchBase=$fetchBase jsCodeLength=${jsCode.length}")
        return withContext(Dispatchers.Default) {
            runCatching { newEngine(jsCode, fetchBase) }
                .onSuccess { qjs ->
                    // The pool starts at one and grows only if two callers ever
                    // want this module at the same moment. A module that is
                    // never contended never pays for a second interpreter.
                    val pool = Pool(jsCode, fetchBase)
                    pool.started = 1
                    pool.made += qjs
                    pool.free.trySend(qjs)
                    synchronized(engineLock) { pools[moduleId] = pool }
                }
                .onFailure { TrackLog.e(TAG, "  ✗ loadModule FAILED for $moduleId: ${it.message}", it) }
                .map { }
        }
    }

    /** A fresh interpreter with [jsCode] evaluated into it, or a throw saying why not. */
    private suspend fun newEngine(jsCode: String, fetchBase: String): QuickJs {
        val qjs = QuickJs.create(Dispatchers.Default)
        qjs.maxStackSize = 512 * 1024L
        // A module is untrusted code: bound the heap it can allocate and the
        // time one evaluation may spend running JavaScript, so a runaway loop
        // fails its call instead of holding one of the pool's engines for
        // good. Time awaiting a fetch doesn't count against the timeout, and
        // cancelling the caller interrupts the engine on its own.
        // (Ported from BitChord, github.com/kushagrasinghx/BitChord, GPL-3.0.)
        qjs.memoryLimit = MEMORY_LIMIT_BYTES
        qjs.evaluationTimeoutMillis = EVALUATION_TIMEOUT_MS
        try {
            bindConsole(qjs)
            bindAsyncFetch(qjs, fetchBase)

            qjs.evaluate<String>(POLYFILLS)
            val cleanCode = preprocessModuleCode(jsCode)

            qjs.evaluate<String>(
                """
                var __spine_iife_error = null;
                var __spine_mod = (function() {
                    try {
                        var module = { exports: {} };
                        var exports = module.exports;
                        var self = {};
                        $cleanCode
                        if (module.exports && (module.exports.searchTracks || module.exports.getTrackStreamUrl)) {
                            return module.exports;
                        }
                        return {};
                    } catch(e) {
                        __spine_iife_error = e && e.message ? e.message : String(e);
                        return {};
                    }
                })();
                'ok'
                """.trimIndent()
            )

            val iifeError = qjs.evaluate<String>("__spine_iife_error || 'none'")
            if (iifeError != "none") throw IllegalStateException("Module init error: $iifeError")

            val keys = qjs.evaluate<String>("Object.keys(__spine_mod).join(', ')")
            TrackLog.d(TAG, "  Module exports: [$keys]")
            return qjs
        } catch (e: Throwable) {
            qjs.close()
            throw e
        }
    }

    // ── Pool ─────────────────────────────────────────────────────────────

    /**
     * An interpreter of [moduleId]'s, exclusively, until it is given back.
     *
     * Takes a free one if there is one, makes another if the pool has room, and
     * otherwise waits for whoever is using one to finish. The claim on a new
     * engine is taken *before* it is built and released if building throws, so
     * a module whose script fails to evaluate cannot permanently consume a slot
     * in the pool it never joined.
     */
    private suspend fun acquire(moduleId: String, pool: Pool): QuickJs {
        pool.free.tryReceive().getOrNull()?.let { return it }

        val mine = pool.lock.withLock {
            if (pool.started >= ENGINES_PER_MODULE) return@withLock false
            pool.started++
            true
        }
        if (!mine) return pool.free.receive()

        return try {
            newEngine(pool.jsCode, pool.fetchBase).also { fresh ->
                pool.lock.withLock { pool.made += fresh }
            }
        } catch (e: Throwable) {
            pool.lock.withLock { pool.started-- }
            throw e
        }
    }

    // ── Call ─────────────────────────────────────────────────────────────

    suspend fun callExport(moduleId: String, functionName: String, argsJson: String): Result<String> {
        // Marked busy for the whole call, so eviction can see that this module
        // is not a candidate for closing. The mark is taken under the lock
        // eviction holds, in the same step as the lookup, so there is no
        // moment where this caller has the pool (waiting for an engine, or
        // building one) and eviction still counts it as idle.
        // (Ported from BitChord, github.com/kushagrasinghx/BitChord, GPL-3.0.)
        val pool = synchronized(engineLock) { pools[moduleId]?.also { it.inUse.incrementAndGet() } }
            ?: return Result.failure(IllegalStateException("Module $moduleId is not loaded"))

        TrackLog.d(TAG, "QuickJsExecutor.callExport($moduleId, $functionName)")
        return try {
            withContext(Dispatchers.Default) {
                val qjs = try {
                    acquire(moduleId, pool)
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    return@withContext Result.failure(e)
                }
                try {
                    callOn(qjs, moduleId, functionName, argsJson)
                } finally {
                    // Back into circulation on every path, including a throw: an
                    // engine that is never returned is a slot the pool can never
                    // hand out again, and three of those would deadlock the module.
                    pool.free.trySend(qjs)
                }
            }
        } finally {
            pool.inUse.decrementAndGet()
        }
    }

    suspend fun callExport(moduleId: String, functionName: String, args: List<String>): Result<String> {
        val jsonArray = JSONArray()
        for (arg in args) {
            val trimmed = arg.trim()
            if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
                (trimmed.startsWith("[") && trimmed.endsWith("]"))
            ) {
                val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
                    ?: runCatching { JSONArray(trimmed) }.getOrNull()
                if (parsed != null) jsonArray.put(parsed) else jsonArray.put(trimmed)
            } else if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
                jsonArray.put(trimmed.substring(1, trimmed.length - 1))
            } else if (trimmed.toIntOrNull() != null) {
                jsonArray.put(trimmed.toInt())
            } else if (trimmed.toDoubleOrNull() != null) {
                jsonArray.put(trimmed.toDouble())
            } else if (trimmed == "true" || trimmed == "false") {
                jsonArray.put(trimmed.toBoolean())
            } else {
                jsonArray.put(trimmed)
            }
        }
        return callExport(moduleId, functionName, jsonArray.toString())
    }

    private suspend fun callOn(
        qjs: QuickJs,
        moduleId: String,
        functionName: String,
        argsJson: String,
    ): Result<String> =
        run {
            runCatching {
                val hasFn = qjs.evaluate<String>("typeof __spine_mod['$functionName']")
                if (hasFn != "function") {
                    throw IllegalStateException("$functionName is not a function on module $moduleId")
                }

                val safeArgsLiteral = JSONObject.quote(argsJson)

                // evaluate() converts a Promise via toString() instead of awaiting it.
                // Workaround: store the resolved JSON in a global var inside the async
                // IIFE, then read it in a second evaluate() call.
                qjs.evaluate<String>(
                    """
                    var __spine_resolved_json = undefined;
                    (async function() {
                        var __fn = __spine_mod['$functionName'];
                        if (!__fn) {
                            __spine_resolved_json = JSON.stringify({ error: '$functionName not found' });
                            return;
                        }
                        try {
                            var __args = JSON.parse($safeArgsLiteral);
                            var r = await __fn.apply(__spine_mod, __args);
                            __spine_resolved_json = typeof r === 'string' ? r : JSON.stringify(r);
                        } catch(e) {
                            __spine_resolved_json = JSON.stringify({ error: e && e.message ? e.message : String(e) });
                        }
                    })();
                    """.trimIndent()
                )

                val rawResult = qjs.evaluate<String>("__spine_resolved_json")
                TrackLog.d(TAG, "  callExport result (${rawResult.length} chars): ${rawResult.take(500)}")
                rawResult
            }.onFailure { failure ->
                // runCatching also catches cancellation. Re-throw it so the
                // caller's deadline/coroutine cancellation actually stops the
                // evaluation instead of being reported as a module error.
                // (Ported from BitChord, github.com/kushagrasinghx/BitChord, GPL-3.0.)
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                TrackLog.e(TAG, "  ✗ callExport FAILED for $moduleId.$functionName: ${failure.message}", failure)
            }
        }

    // ── Unload ───────────────────────────────────────────────────────────

    fun unload(moduleId: String) {
        val closing = synchronized(engineLock) { pools.remove(moduleId) }?.made.orEmpty()
        closing.forEach { runCatching { it.close() } }
        TrackLog.d(TAG, "QuickJsExecutor.unload($moduleId)")
    }

    fun unloadAll() {
        val all = synchronized(engineLock) {
            val values = pools.values.flatMap { it.made }
            pools.clear()
            values
        }
        all.forEach { runCatching { it.close() } }
        TrackLog.d(TAG, "QuickJsExecutor.unloadAll()")
    }

    // ── Code pre-processing ──────────────────────────────────────────────

    /**
     * Strips ES-module `export` keywords so the code runs inside an IIFE
     * that wraps it in a CommonJS-style `module.exports` object.
     *
     * Also handles the template-literal export format some Spine sources use:
     * `export const x = \`…actual JS…\``
     */
    private fun preprocessModuleCode(jsCode: String): String {
        val code = jsCode.trim()

        val exportPattern = Regex("""^export\s+const\s+\w+\s*=\s*`""")
        val exportMatch = exportPattern.find(code)
        if (exportMatch != null) {
            val contentStart = exportMatch.range.last + 1
            var i = contentStart
            while (i < code.length) {
                if (code[i] == '\\' && i + 1 < code.length) { i += 2; continue }
                if (code[i] == '`') {
                    return code.substring(contentStart, i).trim()
                }
                i++
            }
            TrackLog.w(TAG, "  Template literal not closed, falling through to regex preprocess")
        }

        var result = code
        result = result.replace(Regex("""\bexport\s+default\s+(?=function|class|const|let|var|async)"""), "")
        result = result.replace(Regex("""\bexport\s+(const|let|var|function|class|async)\b"""), "$1")
        result = result.replace(Regex("""\bexport\s*\{[^}]*\}\s*;?"""), "")
        return result
    }

    // ── Console binding ──────────────────────────────────────────────────

    private fun bindConsole(qjs: QuickJs) {
        qjs.define("console") {
            function("log", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    TrackLog.d(TAG, "[JS] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
            function("error", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    TrackLog.e(TAG, "[JS-ERR] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
            function("warn", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    TrackLog.w(TAG, "[JS-WARN] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
            function("info", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    TrackLog.i(TAG, "[JS-INFO] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
        }
    }

    // ── Fetch binding ────────────────────────────────────────────────────

    private suspend fun bindAsyncFetch(qjs: QuickJs, fetchBase: String) {
        qjs.define("__spine") {
            asyncFunction("fetch", object : AsyncFunctionBinding<String> {
                override suspend fun invoke(args: Array<Any?>): String {
                    val rawUrl = args[0]?.toString()
                        ?: throw IllegalArgumentException("fetch requires a URL")
                    val method = args[1]?.toString() ?: "GET"
                    val headersJson = args[2]?.toString() ?: "{}"
                    val body = args[3]?.toString()
                    val url = resolveUrl(rawUrl, fetchBase)

                    TrackLog.d(TAG, "  → fetch $method ${redactModuleUrl(url)}")
                    val (statusCode, responseBody) = fetchUrlSync(url, method, headersJson, body)
                    TrackLog.d(TAG, "    HTTP $statusCode (${responseBody.length} bytes)")

                    val respObj = JSONObject().apply {
                        put("status", statusCode)
                        put("ok", statusCode in 200..299)
                        put("body", responseBody)
                    }
                    return respObj.toString()
                }
            })
            asyncFunction("setTimeout", object : AsyncFunctionBinding<String> {
                override suspend fun invoke(args: Array<Any?>): String {
                    val ms = args.getOrNull(1)?.toString()?.toLongOrNull() ?: 0L
                    kotlinx.coroutines.delay(ms)
                    return "0"
                }
            })
            asyncFunction("clearTimeout", object : AsyncFunctionBinding<String> {
                override suspend fun invoke(args: Array<Any?>): String = "ok"
            })
        }

        // Expose a web-compatible fetch() surface over the native binding.
        qjs.evaluate<Unit>(
            """
            var fetch = async function(url, options) {
                var method = 'GET';
                var headers = '{}';
                var body = null;
                if (options) {
                    method = options.method || 'GET';
                    if (options.headers) {
                        if (typeof options.headers === 'string') {
                            headers = options.headers;
                        } else {
                            try { headers = JSON.stringify(options.headers); } catch(e) { headers = '{}'; }
                        }
                    }
                    if (options.body !== undefined && options.body !== null) {
                        body = typeof options.body === 'string' ? options.body : JSON.stringify(options.body);
                    }
                    if (options.signal && options.signal.aborted) {
                        throw new Error('Aborted');
                    }
                }
                var raw = JSON.parse(await __spine.fetch(url, method, headers, body));
                var respBody = raw.body;
                return {
                    ok: raw.ok,
                    status: raw.status,
                    statusText: raw.ok ? 'OK' : 'Error',
                    json: function() { try { return JSON.parse(respBody); } catch(e) { throw new Error('Invalid JSON: ' + respBody.substring(0, 200)); } },
                    text: function() { return respBody; },
                    arrayBuffer: function() { throw new Error('Not implemented'); },
                    clone: function() { return this; },
                    headers: { get: function(k) { return null; } }
                };
            };

            var setTimeout = async function(fn, ms) {
                await __spine.setTimeout(null, ms || 0);
                if (typeof fn === 'function') fn();
                return 0;
            };
            var clearTimeout = function(id) {};
            """.trimIndent()
        )
    }

    // ── URL resolution ───────────────────────────────────────────────────

    private fun resolveUrl(url: String, base: String): String {
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        if (base.isEmpty()) return url
        return if (url.startsWith("/")) {
            val scheme = base.substringBefore("://")
            val host = base.substringAfter("://").substringBefore("/")
            "$scheme://$host$url"
        } else {
            "$base/$url"
        }
    }

    internal fun isPrivateOrLocalAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress ||
            addr.isAnyLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        fun octet(i: Int) = bytes[i].toInt() and 0xff
        if (bytes.size == 4) return isPrivateV4(octet(0), octet(1))
        // Unique local IPv6, fc00::/7.
        if ((octet(0) and 0xfe) == 0xfc) return true
        // An IPv4 address written as IPv6 (::ffff:a.b.c.d), judged as the IPv4 address it is.
        val mapped = (0 until 10).all { bytes[it].toInt() == 0 } && octet(10) == 0xff && octet(11) == 0xff
        return mapped && isPrivateV4(octet(12), octet(13))
    }

    /**
     * 0/8, 10/8, 127/8, 169.254/16, 172.16/12, 192.168/16, and carrier-grade
     * NAT's 100.64/10, where Tailscale and some ISPs' home networks live.
     */
    private fun isPrivateV4(b0: Int, b1: Int): Boolean =
        b0 == 0 || b0 == 10 || b0 == 127 ||
            (b0 == 100 && b1 in 64..127) ||
            (b0 == 169 && b1 == 254) ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168)

    internal fun isPrivateOrLocalAddress(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT).trim().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h.endsWith(".localhost") || h == "::1" || h == "0.0.0.0") return true
        val parts = h.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull() != null } && isPrivateV4(parts[0].toInt(), parts[1].toInt())) {
            return true
        }
        val resolved = runCatching { InetAddress.getAllByName(h) }.getOrNull()
        return resolved != null && resolved.any { isPrivateOrLocalAddress(it) }
    }

    private fun fetchUrlSync(
        url: String,
        method: String,
        headersJson: String,
        body: String?,
    ): Pair<Int, String> {
        val parsedUri = runCatching { java.net.URI(url) }.getOrNull()
            ?: throw IllegalArgumentException("Invalid URL: $url")
        val scheme = parsedUri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            throw SecurityException("Module fetch only supports http and https protocols: $scheme")
        }
        val host = parsedUri.host ?: throw IllegalArgumentException("Invalid URL host: $url")
        if (isPrivateOrLocalAddress(host)) {
            throw SecurityException("Module network access to private or local network address $host is blocked")
        }
        if (com.music.bitchord.data.webdav.WebDavAuth.shouldAuthorize(url)) {
            throw SecurityException("Module network access to private WebDAV storage endpoint is blocked")
        }

        val builder = Request.Builder().url(url)

        var hasUserAgent = false
        try {
            val headersObj = JSONObject(headersJson)
            for (key in headersObj.keys()) {
                val value = headersObj.optString(key, "")
                builder.header(key, value)
                if (key.equals("user-agent", ignoreCase = true)) hasUserAgent = true
            }
        } catch (_: Exception) {
        }

        if (!hasUserAgent) {
            builder.header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36",
            )
        }

        when (method.uppercase(Locale.ROOT)) {
            "POST" -> builder.post((body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType()))
            "PUT" -> builder.put((body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType()))
            "DELETE" -> builder.delete()
            "HEAD" -> builder.head()
            else -> builder.get()
        }

        syncHttpClient.newCall(builder.build()).execute().use { response ->
            // Read through a window one byte past the cap: a body that fills it
            // is too big to hand to the VM, whatever its headers claimed.
            val responseBody = response.peekBody(MAX_RESPONSE_BYTES + 1)
            if (responseBody.contentLength() > MAX_RESPONSE_BYTES) {
                throw IOException("Module response is over ${MAX_RESPONSE_BYTES / (1024 * 1024)} MB")
            }
            return response.code to responseBody.string()
        }
    }

    // ── Polyfills ────────────────────────────────────────────────────────

    private const val POLYFILLS = """
        if (typeof AbortController === 'undefined') {
            var AbortController = function() { this.signal = { aborted: false }; };
            AbortController.prototype.abort = function() { this.signal.aborted = true; };
        }

        if (typeof Object.assign !== 'function') {
            Object.assign = function(target) {
                if (target == null) throw new TypeError('Cannot convert undefined or null to object');
                var to = Object(target);
                for (var i = 1; i < arguments.length; i++) {
                    var source = arguments[i];
                    if (source != null) {
                        for (var key in source) {
                            if (Object.prototype.hasOwnProperty.call(source, key)) {
                                to[key] = source[key];
                            }
                        }
                    }
                }
                return to;
            };
        }

        if (typeof Promise.any !== 'function') {
            Promise.any = function(promises) {
                return new Promise(function(resolve, reject) {
                    var errors = [];
                    var remaining = promises.length;
                    if (remaining === 0) { reject(new AggregateError([], 'All promises were rejected')); return; }
                    promises.forEach(function(p, i) {
                        Promise.resolve(p).then(resolve, function(e) {
                            errors[i] = e;
                            remaining--;
                            if (remaining === 0) reject(new AggregateError(errors, 'All promises were rejected'));
                        });
                    });
                });
            };
        }

        if (typeof Promise.allSettled !== 'function') {
            Promise.allSettled = function(promises) {
                return Promise.all(promises.map(function(p) {
                    return Promise.resolve(p).then(
                        function(value) { return { status: 'fulfilled', value: value }; },
                        function(reason) { return { status: 'rejected', reason: reason }; }
                    );
                }));
            };
        }

        if (typeof AggregateError === 'undefined') {
            var AggregateError = function(errors, message) {
                this.errors = errors;
                this.message = message || '';
                this.name = 'AggregateError';
            };
            AggregateError.prototype = Object.create(Error.prototype);
        }

        if (typeof atob === 'undefined') {
            var atob = function(input) {
                var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=';
                var str = String(input).replace(/=+${'$'}/, '');
                var output = '';
                for (var bc = 0, bs, buffer, idx = 0; buffer = str.charAt(idx++); ~buffer && (bs = bc % 4 ? bs * 64 + buffer : buffer, bc++ % 4) ? output += String.fromCharCode(255 & bs >> (-2 * bc & 6)) : 0) {
                    buffer = chars.indexOf(buffer);
                }
                return output;
            };
        }

        if (typeof setTimeout === 'undefined') {
            var __spine_timers = {};
            var __spine_timer_id = 0;
            var setTimeout = function(fn, ms) {
                var id = ++__spine_timer_id;
                __spine_timers[id] = { fn: fn, ms: ms || 0 };
                return id;
            };
            var clearTimeout = function(id) {
                if (__spine_timers[id]) delete __spine_timers[id];
            };
        }
        if (typeof clearTimeout === 'undefined') {
            var clearTimeout = function(id) {
                if (typeof __spine_timers !== 'undefined' && __spine_timers[id]) delete __spine_timers[id];
            };
        }

        if (typeof URL === 'undefined') {
            var URL = function(url, base) {
                this.href = url;
                try {
                    var a = url.replace(/^[^:]+:/, 'http:');
                    var match = a.match(/^\/\/([^/]+)(\/.*)?$/);
                    if (match) {
                        this.hostname = match[1];
                        this.pathname = match[2] || '/';
                    } else {
                        var m2 = a.match(/^https?:\/\/([^/]+)(\/.*)?$/);
                        if (m2) { this.hostname = m2[1]; this.pathname = m2[2] || '/'; }
                    }
                } catch(e) {}
            };
        }
    """
}
