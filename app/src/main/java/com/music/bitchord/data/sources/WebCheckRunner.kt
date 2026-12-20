package com.music.bitchord.data.sources

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * A site's own bot check, run in a real WebView for a source that needs one:
 * out of sight while the check passes by itself, and as a small card at the
 * top of the app ([com.music.bitchord.ui.components.WebCheckCardHost]) when
 * it wants a tap. The token is read off the page's hidden form field.
 *
 * Only Plonker's own code asks for a check, with a page it names itself
 * ([MonochromeSession]): an addon or a server can't open one.
 * (Ported from Mochy-Music, github.com/realidkroo/Mochy-Music, GPL-3.0.)
 */
object WebCheckRunner {

    /** The page to load, the hidden field its check fills in, and the site's name for the card. */
    data class Check(
        val url: String,
        val tokenField: String,
        val site: String,
        /** Added to the WebView's own user agent, so the site can tell who is asking. */
        val userAgentSuffix: String? = null,
    )

    /** The check running now. The card shows [view] while [needsTap]. */
    class Running(val check: Check, val view: WebView) {
        var needsTap by mutableStateOf(false)
            internal set
    }

    private const val TAG = "BitChord"

    /** Long enough to open the app and tap once the card shows; a song itself waits only a few seconds. */
    private const val TIMEOUT_MS = 90_000L

    /** With no screen to show the card on, a check that hasn't passed by itself by now won't. */
    private const val QUIET_TIMEOUT_MS = 20_000L
    private const val POLL_MS = 400L

    /** The page is empty while the check runs quietly; anything taller is the check showing itself for a tap. */
    private const val SHOWN_HEIGHT_PX = 8

    /** Cloudflare's check box, so the page lays out the same whether or not a screen shows it. */
    const val CARD_WIDTH_DP = 300
    const val CARD_HEIGHT_DP = 65

    private val current = MutableStateFlow<Running?>(null)
    val running: StateFlow<Running?> = current.asStateFlow()

    /** How many screens can show the card right now, kept by the card's host on the main thread. */
    @Volatile
    private var screens = 0

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val oneAtATime = Mutex()

    fun screenShowing(showing: Boolean) {
        screens = (screens + if (showing) 1 else -1).coerceAtLeast(0)
    }

    /** The check's token, or null when it failed or ran out of time. One check runs at a time. */
    suspend fun run(context: Context, check: Check): String? {
        if (!check.url.startsWith("https://")) return null
        return oneAtATime.withLock {
            val token = CompletableDeferred<String?>()
            val app = context.applicationContext
            main.post { start(app, check, token) }
            val result = try {
                withTimeoutOrNull(TIMEOUT_MS) { token.await() }
            } finally {
                main.post(::finish)
            }
            Log.i(TAG, "${check.site} check ${if (result != null) "passed" else "didn't pass"}")
            result
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun start(context: Context, check: Check, token: CompletableDeferred<String?>) {
        val view = runCatching { WebView(context) }.getOrNull()
        if (view == null) {
            token.complete(null)
            return
        }
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        check.userAgentSuffix?.let { view.settings.userAgentString = "${view.settings.userAgentString} $it" }
        view.setBackgroundColor(Color.TRANSPARENT)
        // Cloudflare's box is a frame from its own site, which keeps its cookie as it would in a browser.
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            // A link on the check, such as Cloudflare's privacy page, stays out of this little view.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame
        }
        // Laid out at the card's size before any screen shows it, so the check also runs with the app closed.
        val density = context.resources.displayMetrics.density
        val width = (CARD_WIDTH_DP * density).toInt()
        val height = (CARD_HEIGHT_DP * density).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)

        val running = Running(check, view)
        current.value = running
        view.loadUrl(check.url)
        poll(running, token, SystemClock.elapsedRealtime())
    }

    private fun poll(running: Running, token: CompletableDeferred<String?>, startedAt: Long) {
        if (token.isCompleted || current.value !== running) return
        running.view.evaluateJavascript(readScript(running.check.tokenField)) { result ->
            val reading = runCatching { JSONArray(result) }.getOrNull()
            val found = reading?.optString(0).orEmpty()
            if (found.isNotEmpty()) {
                token.complete(found)
                return@evaluateJavascript
            }
            running.needsTap = (reading?.optInt(1) ?: 0) > SHOWN_HEIGHT_PX
            val waited = SystemClock.elapsedRealtime() - startedAt
            // Nobody can tap it with the app out of sight, so the next song asks
            // again later instead of this holding a WebView open.
            if (screens == 0 && (running.needsTap || waited > QUIET_TIMEOUT_MS)) {
                token.complete(null)
                return@evaluateJavascript
            }
            main.postDelayed({ poll(running, token, startedAt) }, POLL_MS)
        }
    }

    /** The token field's value and how tall the page is, as `[token, height]`. */
    private fun readScript(field: String): String {
        val name = JSONObject.quote(field)
        return "(function(){var f=document.getElementsByName($name)[0];" +
            "return [f?f.value:'',document.body?document.body.scrollHeight:0];})()"
    }

    /** The card lets go of the view first, then it is destroyed: a WebView kept around costs tens of megabytes. */
    private fun finish() {
        val running = current.value ?: return
        current.value = null
        main.postDelayed({
            (running.view.parent as? ViewGroup)?.removeView(running.view)
            running.view.destroy()
        }, 300)
    }
}
