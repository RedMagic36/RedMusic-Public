package com.music.bitchord

import com.music.bitchord.auth.browserUserAgent
import com.music.bitchord.auth.desktopChromeUserAgent
import com.music.bitchord.auth.isAllowedTidalNavigation
import com.music.bitchord.auth.isTidalApiOrPlayerHost
import com.music.bitchord.auth.isTidalPlayerPageUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TidalWebViewGuardTest {

    @Test
    fun `desktop chrome user agent keeps WebView major version`() {
        val mobileWebView = "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/141.0.7390.10 Mobile Safari/537.36"
        val cleanMobile = browserUserAgent(mobileWebView)
        assertFalse(cleanMobile.contains("; wv"))
        assertFalse(cleanMobile.contains("Version/4.0"))

        val desktop = desktopChromeUserAgent(cleanMobile)
        assertEquals(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36",
            desktop,
        )
        assertTrue(desktopChromeUserAgent(null).contains("Chrome/136.0.0.0"))
    }

    @Test
    fun `navigation allows https challenge and OAuth hosts while blocking custom schemes`() {
        assertTrue(isAllowedTidalNavigation("https://tidal.com/login"))
        assertTrue(isAllowedTidalNavigation("https://geo.captcha-delivery.com/captcha/?initialCid=abc"))
        assertTrue(isAllowedTidalNavigation("https://accounts.google.com/v3/signin"))
        assertTrue(isAllowedTidalNavigation("about:blank"))
        assertFalse(isAllowedTidalNavigation("tidal://open"))
        assertFalse(isAllowedTidalNavigation("http://tidal.com/"))
        assertFalse(isAllowedTidalNavigation("javascript:alert(1)"))
        assertFalse(isAllowedTidalNavigation(null))
    }

    @Test
    fun `player page detection excludes login and OAuth callback routes`() {
        assertTrue(isTidalPlayerPageUrl("https://listen.tidal.com/"))
        assertTrue(isTidalPlayerPageUrl("https://tidal.com/home"))
        assertFalse(isTidalPlayerPageUrl("https://tidal.com/login"))
        assertFalse(isTidalPlayerPageUrl("https://listen.tidal.com/login"))
        assertFalse(isTidalPlayerPageUrl("https://tidal.com/auth/callback?code=xyz"))
        assertFalse(isTidalPlayerPageUrl("https://tidal.com/?code=abc&state=123"))
        assertFalse(isTidalPlayerPageUrl("https://login.tidal.com/authorize"))
        assertFalse(isTidalPlayerPageUrl("https://tidal.com.evil.example/"))

        assertTrue(isTidalApiOrPlayerHost("api.tidal.com"))
        assertTrue(isTidalApiOrPlayerHost("tidal.com"))
        assertFalse(isTidalApiOrPlayerHost("not-tidal.com"))
    }
}
