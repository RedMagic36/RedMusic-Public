package com.music.bitchord

// Ported from BitChord (github.com/kushagrasinghx/BitChord, GPL-3.0).

import com.music.bitchord.data.sources.module.isAllowedModuleDownload
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleDownloadPolicyTest {

    @Test
    fun `module code over HTTPS loads from anywhere`() {
        assertTrue(isAllowedModuleDownload("https://modules.example/search.js"))
        assertTrue(isAllowedModuleDownload("https://192.168.1.10/search.js"))
    }

    @Test
    fun `plain HTTP module code from the internet is refused`() {
        assertFalse(isAllowedModuleDownload("http://modules.example/search.js"))
        assertFalse(isAllowedModuleDownload("http://8.8.8.8/search.js"))
        assertFalse(isAllowedModuleDownload("http://modules.example.local.evil.com/search.js"))
    }

    @Test
    fun `plain HTTP from a home server still loads`() {
        assertTrue(isAllowedModuleDownload("http://192.168.1.10:9000/search.js"))
        assertTrue(isAllowedModuleDownload("http://localhost:8080/search.js"))
        assertTrue(isAllowedModuleDownload("http://nas.local/modules/search.js"))
        assertTrue(isAllowedModuleDownload("http://nas/modules/search.js"))
        assertTrue(isAllowedModuleDownload("http://[::1]:8080/search.js"))
    }

    @Test
    fun `anything that is not a web address is refused`() {
        assertFalse(isAllowedModuleDownload("file:///sdcard/search.js"))
        assertFalse(isAllowedModuleDownload("ftp://modules.example/search.js"))
        assertFalse(isAllowedModuleDownload("not a url"))
    }
}
