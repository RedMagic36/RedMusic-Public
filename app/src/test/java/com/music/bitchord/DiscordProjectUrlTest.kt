package com.music.bitchord

import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.discord.DiscordRPC
import org.junit.Assert.assertEquals
import org.junit.Test

class DiscordProjectUrlTest {

    @Test
    fun `visit button opens the repo the app updates from`() {
        val updateRepo = AppUpdateChecker.RELEASES_URL
            .substringAfter("https://api.github.com/repos/")
            .substringBefore("/releases")

        assertEquals("https://github.com/$updateRepo", DiscordRPC.PROJECT_URL)
    }
}
