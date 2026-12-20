package com.music.bitchord.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogRedactionTest {

    @Test fun queryValuesGoAndTheirNamesStay() {
        assertEquals(
            "fetch GET https://rr3---sn-abc.googlevideo.com/videoplayback?expire=…&ip=…&sig=…",
            LogRedaction.redact(
                "fetch GET https://rr3---sn-abc.googlevideo.com/videoplayback?expire=1732900000&ip=203.0.113.7&sig=AJfQdSswRQIgabc",
            ),
        )
    }

    @Test fun tokensPasswordsAndBearerHeadersGo() {
        val out = LogRedaction.redact(
            """callExport result: {"url":"https://cdn.example.com/a.flac","access_token":"abc.def","password":"hunter2"} sent Bearer eyJhbGciOiJIUzI1NiJ9""",
        )
        assertFalse("abc.def" in out, out)
        assertFalse("hunter2" in out, out)
        assertFalse("eyJhbGci" in out, out)
        assertTrue("\"access_token\":\"…\"" in out, out)
        assertTrue("\"url\":\"https://cdn.example.com/a.flac\"" in out, out)
    }

    @Test fun headerLinesLoseTheirValues() {
        assertEquals("Cookie: …", LogRedaction.redact("Cookie: SAPISID=abc; SID=def"))
    }

    @Test fun longOpaqueRunsGo() {
        val token = "AbCdEf0123456789AbCdEf0123456789AbCdEf0123"
        assertEquals("key …(${token.length} chars)", LogRedaction.redact("key $token"))
    }

    @Test fun ordinaryLinesAreLeftAlone() {
        listOf(
            "▶ getStreamUrl() module=tidal trackId=12345678 quality=LOSSLESS",
            "  ✓ hires direct 1411kbps",
            "at com.music.bitchord.data.sources.module.QuickJsExecutor.callExport(QuickJsExecutor.kt:377)",
            "Resolved dQw4w9WgXcQ from /storage/emulated/0/Android/data/com.app.plonker/cache/exoplayer",
            "InnerTubeX ANDROID_VR_NO_AUTH_CLIENT_PROFILE_WITH_A_LONG_NAME minted an unusable URL",
        ).forEach { assertEquals(it, LogRedaction.redact(it)) }
    }
}
