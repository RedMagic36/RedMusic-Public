package com.music.bitchord

import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.AppUpdateChecker.Asset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parts of the in-app updater that decide things without a network or a
 * device: reading GitHub's answer, choosing this app's APK from a release,
 * the checksum rule and the version order.
 */
class AppUpdateCheckerTest {

    private fun asset(name: String) = Asset(name, "https://example.invalid/$name", 1L, null)

    @Test
    fun parseRelease_readsTagNotesAndUploadedAssets() {
        val digest = "sha256:" + "a".repeat(64)
        val body = """
            {
              "tag_name": "v1.2",
              "html_url": "https://github.com/a1b2d56/Plonker/releases/tag/v1.2",
              "body": "## What is new",
              "assets": [
                {"name": "Plonker-v1.2.apk", "browser_download_url": "https://example.invalid/a.apk",
                 "state": "uploaded", "size": 1234, "digest": "$digest"},
                {"name": "Plonker-v1.2_x86_64.apk", "browser_download_url": "https://example.invalid/b.apk",
                 "state": "open", "size": 99, "digest": null}
              ]
            }
        """.trimIndent()
        val release = AppUpdateChecker.parseRelease(body)
        assertNotNull(release)
        release!!
        assertEquals("1.2", release.version)
        assertEquals("## What is new", release.notes)
        // The half-uploaded file is left out.
        assertEquals(listOf("Plonker-v1.2.apk"), release.assets.map { it.name })
        assertEquals(1234L, release.assets.single().size)
        assertEquals(digest, release.assets.single().digest)
    }

    @Test
    fun parseRelease_toleratesNoAssetsNoNotesAndAnUppercaseV() {
        val release = AppUpdateChecker.parseRelease("""{"tag_name": "V2.0", "html_url": "https://x.invalid"}""")
        assertNotNull(release)
        assertEquals("2.0", release!!.version)
        assertTrue(release.assets.isEmpty())
        assertNull(release.notes)
    }

    @Test
    fun parseRelease_rejectsAnythingThatIsNotARelease() {
        assertNull(AppUpdateChecker.parseRelease("not json"))
        assertNull(AppUpdateChecker.parseRelease("[]"))
        assertNull(AppUpdateChecker.parseRelease("""{"message": "Not Found"}"""))
        assertNull(AppUpdateChecker.parseRelease("""{"tag_name": " ", "html_url": "https://x.invalid"}"""))
    }

    @Test
    fun pickApk_prefersTheSplitForThisDevice_andNeverTheOtherApp() {
        val assets = listOf(
            asset("PlonkerTV-v1.2.apk"),
            asset("PlonkerTV-v1.2_arm64-v8a.apk"),
            asset("Plonker-v1.2_armeabi-v7a.apk"),
            asset("Plonker-v1.2_arm64-v8a.apk"),
            asset("Plonker-v1.2.apk"),
        )
        assertEquals(
            "Plonker-v1.2_arm64-v8a.apk",
            AppUpdateChecker.pickApk(assets, "Plonker-", listOf("arm64-v8a", "armeabi-v7a"))?.name,
        )
        assertEquals(
            "PlonkerTV-v1.2_arm64-v8a.apk",
            AppUpdateChecker.pickApk(assets, "PlonkerTV-", listOf("arm64-v8a"))?.name,
        )
    }

    @Test
    fun pickApk_fallsBackToTheUniversalBuildWhenNoSplitMatches() {
        val withUniversal = listOf(
            asset("Plonker-v1.2_armeabi-v7a.apk"),
            asset("Plonker-v1.2.apk"),
            asset("Plonker-v1.2.zip"),
        )
        assertEquals("Plonker-v1.2.apk", AppUpdateChecker.pickApk(withUniversal, "Plonker-", listOf("x86_64"))?.name)

        val splitsOnly = listOf(
            asset("Plonker-v1.2_armeabi-v7a.apk"),
            asset("Plonker-v1.2.zip"),
        )
        assertNull(AppUpdateChecker.pickApk(splitsOnly, "Plonker-", listOf("x86_64")))
    }

    @Test
    fun pickApk_takesTheUniversalBuildBeforeASplitForAnotherAbi() {
        // A device with ARM translation (an Intel Chromebook, an x86_64
        // emulator) lists the ARM ABIs after its own.
        val translating = listOf("x86_64", "x86", "arm64-v8a", "armeabi-v7a")
        val armAndUniversal = listOf(
            asset("Plonker-v1.2_arm64-v8a.apk"),
            asset("Plonker-v1.2.apk"),
        )
        assertEquals("Plonker-v1.2.apk", AppUpdateChecker.pickApk(armAndUniversal, "Plonker-", translating)?.name)

        // A 64-bit phone whose release lacks its split runs the universal
        // build natively rather than the 32-bit one.
        val no64BitSplit = listOf(
            asset("Plonker-v1.2_armeabi-v7a.apk"),
            asset("Plonker-v1.2.apk"),
        )
        assertEquals(
            "Plonker-v1.2.apk",
            AppUpdateChecker.pickApk(no64BitSplit, "Plonker-", listOf("arm64-v8a", "armeabi-v7a"))?.name,
        )

        // With no universal build either, a split the device can still run
        // beats sending the user to the releases page.
        assertEquals(
            "Plonker-v1.2_arm64-v8a.apk",
            AppUpdateChecker.pickApk(armAndUniversal.take(1), "Plonker-", translating)?.name,
        )
    }

    @Test
    fun matchesDigest_holdsASha256ToItAndLetsAMissingOneThrough() {
        val hex = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertTrue(AppUpdateChecker.matchesDigest(hex, "sha256:$hex"))
        assertTrue(AppUpdateChecker.matchesDigest(hex, "SHA256:${hex.uppercase()}"))
        assertFalse(AppUpdateChecker.matchesDigest(hex, "sha256:" + "0".repeat(64)))
        assertFalse(AppUpdateChecker.matchesDigest(hex, "sha256:"))
        assertTrue(AppUpdateChecker.matchesDigest(hex, null))
        assertTrue(AppUpdateChecker.matchesDigest(hex, "sha512:abc"))
    }

    @Test
    fun isNewer_comparesNumbers_andRanksABetaBelowItsRelease() {
        assertTrue(AppUpdateChecker.isNewer("1.10", "1.9"))
        assertTrue(AppUpdateChecker.isNewer("1.0.1", "1.0"))
        assertFalse(AppUpdateChecker.isNewer("1.0", "1.0"))
        assertFalse(AppUpdateChecker.isNewer("1.0", "1.1"))
        assertTrue(AppUpdateChecker.isNewer("1.1", "1.1-beta2"))
        assertFalse(AppUpdateChecker.isNewer("1.1-beta2", "1.1"))
    }
}
