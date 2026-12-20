package com.music.bitchord.auth

import android.annotation.SuppressLint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.music.bitchord.data.tidal.TidalLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private const val LOGIN_URL = "https://listen.tidal.com/login"
private const val PLAYER_URL = "https://listen.tidal.com/"
private const val DESKTOP_HANDOFF_DELAY_MS = 2_500L
private val PLAYER_ORIGINS = setOf("https://listen.tidal.com", "https://tidal.com")

private val TIDAL_COOKIE_URLS = listOf(
    "https://listen.tidal.com",
    "https://login.tidal.com",
    "https://tidal.com",
    "https://api.tidal.com",
    "https://auth.tidal.com",
)

private val AUTH_PATH_PREFIXES = listOf("/login", "/auth", "/oauth", "/signin", "/sso")

internal fun isAllowedTidalNavigation(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    if (url == "about:blank") return true
    val scheme = runCatching { URI(url).scheme?.lowercase() }.getOrNull() ?: return false
    return scheme == "https"
}

internal fun isTidalApiOrPlayerHost(host: String?): Boolean {
    val clean = host?.lowercase()?.trimEnd('.') ?: return false
    return clean == "tidal.com" || clean.endsWith(".tidal.com")
}

internal fun isTidalPlayerPageUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
    if (host != "listen.tidal.com" && host != "tidal.com") return false
    val path = uri.rawPath?.lowercase().orEmpty()
    if (AUTH_PATH_PREFIXES.any { path == it || path.startsWith("$it/") }) return false
    val query = uri.rawQuery.orEmpty()
    if (query.split('&').any { it.startsWith("code=") || it.startsWith("error=") }) return false
    return true
}

@SuppressLint("RequiresFeature")
private fun WebView.hideAppIdentity() {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
        WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
    }
}

@SuppressLint("RequiresFeature")
private fun WebView.disableForcedDarkening() {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
        WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        isForceDarkAllowed = false
    }
}

private fun destroyLater(webView: WebView) {
    Handler(Looper.getMainLooper()).postDelayed({
        runCatching { webView.destroy() }
    }, 500)
}

/** Clears stored Tidal session cookies and cached web storage. */
fun clearTidalWebSession() {
    val cookies = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
    val expired = "Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT"
    for (url in TIDAL_COOKIE_URLS) {
        val names = cookies.getCookie(url)?.split(";")
            ?.map { it.substringBefore("=").trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        for (name in names) {
            cookies.setCookie(url, "$name=; $expired; Path=/")
            cookies.setCookie(url, "$name=; $expired; Path=/; Secure")
            cookies.setCookie(url, "$name=; $expired; Path=/; Domain=.tidal.com")
            cookies.setCookie(url, "$name=; $expired; Path=/; Domain=.tidal.com; Secure")
        }
        runCatching { WebStorage.getInstance().deleteOrigin(url) }
    }
    runCatching { cookies.flush() }
}

/**
 * Hook script evaluated only on signed-in player pages (never on login/auth pages),
 * keeping bot-detection native prototype checks clean while capturing Bearer tokens
 * and stubbing WebView EME calls if needed.
 */
private const val HOOK_JS = """
(function() {
  if (window.__plonkerHooked) return;
  window.__plonkerHooked = true;
  function send(token) {
    var bridge = window.PlonkerCapture;
    if (!bridge) return;
    if (typeof bridge.postMessage === 'function') bridge.postMessage(token);
    else bridge.onToken(token);
  }
  function checkHeader(name, value) {
    try {
      if (name && String(name).toLowerCase() === 'authorization' && value && String(value).indexOf('Bearer ') === 0) {
        send(String(value).substring(7).trim());
      }
    } catch(e) {}
  }
  function scanHeaders(headers) {
    try {
      if (!headers) return;
      if (typeof Headers !== 'undefined' && headers instanceof Headers) {
        headers.forEach(function(v, k) { checkHeader(k, v); });
      } else if (Array.isArray(headers)) {
        headers.forEach(function(pair) { if (pair) checkHeader(pair[0], pair[1]); });
      } else if (typeof headers === 'object') {
        Object.keys(headers).forEach(function(k) { checkHeader(k, headers[k]); });
      }
    } catch(e) {}
  }
  var origSet = XMLHttpRequest.prototype.setRequestHeader;
  XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
    checkHeader(name, value);
    return origSet.apply(this, arguments);
  };
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function(input, init) {
      try {
        if (input && typeof input === 'object' && input.headers) scanHeaders(input.headers);
        if (init && init.headers) scanHeaders(init.headers);
      } catch(e) {}
      return origFetch.apply(this, arguments);
    };
  }
  try {
    var originalAccess = navigator.requestMediaKeySystemAccess;
    if (originalAccess) {
      navigator.requestMediaKeySystemAccess = function(keySystem, configs) {
        return originalAccess.apply(navigator, arguments).catch(function(error) {
          if (!configs || !configs.length) throw error;
          return {
            keySystem: keySystem,
            getConfiguration: function() { return configs[0]; },
            createMediaKeys: function() { return Promise.reject(error); }
          };
        });
      };
    }
  } catch(e) {}
})();
"""

/** How long a token that failed its check waits before it is checked again. */
private const val TOKEN_RETRY_MS = 5_000L

/**
 * In-app Tidal sign-in using the desktop web player.
 * Intercepts Bearer tokens when the web app authenticates on listen.tidal.com,
 * verifies them, and calls [onConnected].
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TidalLoginScreen(
    onConnected: (token: String, userId: String, countryCode: String) -> Unit,
    modifier: Modifier = Modifier,
    resetKey: Int = 0,
) {
    var mainWebView by remember { mutableStateOf<WebView?>(null) }
    var popupWebView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf<String?>(null) }
    var desktopSwitched by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // The bridge and the WebView client outlive this composition's lambdas.
    val currentOnConnected by rememberUpdatedState(onConnected)
    // Tokens arrive on two background threads at once: the page's bridge, and
    // the request interceptor, which sees one on every call the player makes.
    // Whichever claims [verifying] first checks its token and the rest are
    // dropped until it's done. A token that failed waits a few seconds before
    // it is checked again; otherwise every request after it starts a check.
    val verifying = remember { AtomicBoolean(false) }
    val connected = remember { AtomicBoolean(false) }
    val failedAt = remember { ConcurrentHashMap<String, Long>() }

    fun handleToken(token: String, view: WebView) {
        if (token.isBlank() || connected.get()) return
        val failed = failedAt[token]
        if (failed != null && SystemClock.elapsedRealtime() - failed < TOKEN_RETRY_MS) return
        if (!verifying.compareAndSet(false, true)) return
        scope.launch {
            try {
                val session = TidalLibrary.verifySession(token)
                if (session != null) {
                    connected.set(true)
                    withContext(Dispatchers.Main) {
                        view.visibility = View.GONE
                        popupWebView?.visibility = View.GONE
                        currentOnConnected(token, session.userId, session.countryCode)
                    }
                } else {
                    failedAt[token] = SystemClock.elapsedRealtime()
                }
            } finally {
                verifying.set(false)
            }
        }
    }

    class Bridge(private val viewRef: () -> WebView?) {
        @JavascriptInterface
        fun onToken(token: String) {
            val v = viewRef() ?: return
            handleToken(token, v)
        }
    }

    val bridge = remember { Bridge { mainWebView } }

    fun WebView.applyIdentity(desktop: Boolean) {
        val mobileUa = (tag as? String)?.takeIf { it.isNotBlank() }
            ?: browserUserAgent(settings.userAgentString).also { tag = it }
        settings.loadWithOverviewMode = desktop
        settings.userAgentString = if (desktop) desktopChromeUserAgent(mobileUa) else mobileUa
        applyChromeClientHints(settings, desktop = desktop)
        hideAppIdentity()
    }

    fun WebView.configure(isPopup: Boolean) {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        @Suppress("DEPRECATION")
        settings.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        settings.allowUniversalAccessFromFileURLs = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(true)
        settings.useWideViewPort = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        tag = browserUserAgent(settings.userAgentString)
        applyIdentity(desktop = false)
        setBackgroundColor(0xFF121212.toInt())

        disableForcedDarkening()

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

        if (!isPopup) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(this, "PlonkerCapture", PLAYER_ORIGINS) { view, message, _, _, _ ->
                    message.data?.let { handleToken(it, view) }
                }
            } else {
                addJavascriptInterface(bridge, "PlonkerCapture")
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean = !isAllowedTidalNavigation(request.url?.toString())

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                if (isTidalApiOrPlayerHost(request.url?.host)) {
                    val authHeader = request.requestHeaders?.let {
                        it["authorization"] ?: it["Authorization"]
                    }
                    if (authHeader?.startsWith("Bearer ", ignoreCase = true) == true) {
                        val token = authHeader.substring(7).trim()
                        mainWebView?.let { handleToken(token, it) }
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!isPopup) {
                    canGoBack = view.canGoBack()
                    currentUrl = url
                }
                if (isTidalPlayerPageUrl(url)) {
                    view.evaluateJavascript(HOOK_JS, null)
                }
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message,
            ): Boolean {
                if (!isUserGesture) return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                popupWebView?.let(::destroyLater)
                val popup = WebView(view.context).apply { configure(isPopup = true) }
                popupWebView = popup
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val protectedMedia = arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)
                if (request.resources.any { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }) {
                    request.grant(protectedMedia)
                } else {
                    request.deny()
                }
            }

            override fun onCloseWindow(window: WebView) {
                if (window == popupWebView) {
                    popupWebView = null
                    destroyLater(window)
                }
            }
        }
    }

    BackHandler(enabled = popupWebView != null || canGoBack) {
        val popup = popupWebView
        val main = mainWebView
        when {
            popup != null && popup.canGoBack() -> popup.goBack()
            popup != null -> {
                popupWebView = null
                destroyLater(popup)
            }
            main != null && main.canGoBack() -> main.goBack()
        }
    }

    // If Tidal signed in on mobile and shows an app gate instead of booting the
    // web player, switch once to a coherent desktop Chrome identity.
    LaunchedEffect(currentUrl, desktopSwitched) {
        if (desktopSwitched || !isTidalPlayerPageUrl(currentUrl)) return@LaunchedEffect
        delay(DESKTOP_HANDOFF_DELAY_MS)
        if (!connected.get() && !desktopSwitched) {
            desktopSwitched = true
            mainWebView?.apply {
                applyIdentity(desktop = true)
                loadUrl(PLAYER_URL)
            }
        }
    }

    LaunchedEffect(resetKey) {
        if (resetKey <= 0) return@LaunchedEffect
        popupWebView?.let(::destroyLater)
        popupWebView = null
        failedAt.clear()
        desktopSwitched = false
        currentUrl = null
        clearTidalWebSession()
        mainWebView?.apply {
            stopLoading()
            applyIdentity(desktop = false)
            loadUrl(LOGIN_URL)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            popupWebView?.let(::destroyLater)
            popupWebView = null
            mainWebView?.let {
                it.stopLoading()
                destroyLater(it)
            }
            mainWebView = null
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                // Clear any stale DataDome block cookie before opening a fresh sign-in.
                clearTidalWebSession()
                WebView(context).apply {
                    configure(isPopup = false)
                    loadUrl(LOGIN_URL)
                    mainWebView = this
                }
            },
        )
        popupWebView?.let { popup ->
            key(popup) {
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF121212)),
                    factory = { popup },
                )
            }
        }
    }
}
