package com.music.bitchord

import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.Changelog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Changelog page's reading of GitHub's release list, and what it makes of
 * each release, without a network.
 */
class ChangelogTest {

    private val release = AppUpdateChecker.Release(
        version = "1.2",
        url = "https://example.invalid/1.2",
        notes = "## Fixes",
        assets = emptyList(),
        title = "Winter",
        publishedAt = "2026-11-01T12:00:00Z",
        preRelease = true,
    )

    @Test
    fun parseReleaseList_keepsGitHubsOrderAndSkipsDraftsAndJunk() {
        val body = """
            [
              {"tag_name": "v1.3", "html_url": "https://example.invalid/1.3", "draft": true, "body": "not out yet"},
              {"tag_name": "v1.2", "html_url": "https://example.invalid/1.2", "body": "two"},
              "not a release",
              {"html_url": "https://example.invalid/no-tag"},
              {"tag_name": "v1.1", "html_url": "https://example.invalid/1.1", "body": "one"}
            ]
        """.trimIndent()

        val releases = AppUpdateChecker.parseReleaseList(body)

        assertEquals(listOf("1.2", "1.1"), releases?.map { it.version })
        assertEquals(listOf("two", "one"), releases?.map { it.notes })
    }

    @Test
    fun parseReleaseList_readsTitleDateAndPreRelease() {
        val body = """
            [
              {"tag_name": "v2.0-beta1", "name": "Big redesign", "html_url": "https://example.invalid/2.0-beta1",
               "published_at": "2026-11-01T12:00:00Z", "prerelease": true, "body": "notes"},
              {"tag_name": "v1.9", "name": "v1.9", "html_url": "https://example.invalid/1.9", "body": null},
              {"tag_name": "v1.8", "name": "1.8", "html_url": "https://example.invalid/1.8", "prerelease": false},
              {"tag_name": "v1.7", "name": "  ", "html_url": "https://example.invalid/1.7"}
            ]
        """.trimIndent()

        val (beta, namedAfterTag, namedAfterVersion, blankName) = AppUpdateChecker.parseReleaseList(body)!!

        assertEquals("2.0-beta1", beta.version)
        assertEquals("Big redesign", beta.title)
        assertEquals("2026-11-01T12:00:00Z", beta.publishedAt)
        assertTrue(beta.preRelease)
        // A name that only repeats the tag or the version says nothing new.
        assertNull(namedAfterTag.title)
        assertNull(namedAfterTag.notes)
        assertNull(namedAfterTag.publishedAt)
        assertFalse(namedAfterTag.preRelease)
        assertNull(namedAfterVersion.title)
        assertFalse(namedAfterVersion.preRelease)
        assertNull(blankName.title)
    }

    @Test
    fun parseReleaseList_rejectsAnythingButAList() {
        assertNull(AppUpdateChecker.parseReleaseList("""{"message": "Not Found"}"""))
        assertNull(AppUpdateChecker.parseReleaseList("not json"))
        assertEquals(emptyList<AppUpdateChecker.Release>(), AppUpdateChecker.parseReleaseList("[]"))
    }

    @Test
    fun entryOf_keepsTheReleaseAndReadsItsDate() {
        val entry = Changelog.entryOf(release)

        assertEquals("1.2", entry.version)
        assertEquals("Winter", entry.title)
        assertEquals("## Fixes", entry.notes)
        assertEquals("https://example.invalid/1.2", entry.url)
        assertEquals(1_793_534_400_000L, entry.publishedAt)
        assertTrue(entry.preRelease)
    }

    @Test
    fun entryOf_trimsNotesAndTreatsBlankOnesAsNone() {
        assertEquals("## Fixes\n- one", Changelog.entryOf(release.copy(notes = "\n## Fixes\n- one\n\n")).notes)
        assertNull(Changelog.entryOf(release.copy(notes = "  \n ")).notes)
        assertNull(Changelog.entryOf(release.copy(notes = null)).notes)
    }

    @Test
    fun entryOf_leavesOutADateItCannotRead() {
        assertNull(Changelog.entryOf(release.copy(publishedAt = "last Tuesday")).publishedAt)
        assertNull(Changelog.entryOf(release.copy(publishedAt = null)).publishedAt)
    }
}
