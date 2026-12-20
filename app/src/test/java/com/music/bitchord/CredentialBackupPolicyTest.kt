package com.music.bitchord

// Ported from BitChord (github.com/kushagrasinghx/BitChord, GPL-3.0).

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CredentialBackupPolicyTest {

    /** The app module, whether Gradle runs the tests from it or from the project root. */
    private val moduleDir: File = File(".").canonicalFile.let { root ->
        if (File(root, "app/src/main").exists()) File(root, "app") else root
    }

    private fun read(path: String): String = File(moduleDir, path).readText()

    private fun rules(name: String): String = read("src/main/res/xml/$name")

    /** One section of data_extraction_rules.xml, so each is checked on its own. */
    private fun extractionSection(tag: String): String {
        val all = rules("data_extraction_rules.xml")
        val start = all.indexOf("<$tag>")
        val end = all.indexOf("</$tag>")
        assertTrue("<$tag> missing from data_extraction_rules", start >= 0 && end > start)
        return all.substring(start, end)
    }

    /** Every credential or Keystore-bound store, and the party identity. */
    private val excluded = listOf(
        "bitchord_auth.xml",
        "bitchord_auth_plain.xml",
        "bitchord_sources.xml",
        "bitchord_sources_plain.xml",
        "bitchord_addon_auth.xml",
        "bitchord_addon_auth_secure.xml",
        "bitchord_spotify_tokens.xml",
        "bitchord_listen_together.xml",
        "bitchord_party_secret.xml",
        "bitchord_drive_backup.xml",
    )

    private fun assertExcludes(where: String, rules: String) {
        excluded.forEach { name ->
            assertTrue("$name missing from $where", rules.contains("path=\"$name\""))
        }
    }

    @Test
    fun `credentials and the party identity stay out of auto backup`() {
        assertExcludes("backup_rules", rules("backup_rules.xml"))
    }

    @Test
    fun `credentials and the party identity stay out of cloud backup and device transfer`() {
        assertExcludes("cloud-backup", extractionSection("cloud-backup"))
        assertExcludes("device-transfer", extractionSection("device-transfer"))
    }

    @Test
    fun `settings stay in backup now that their credentials live in AuthStore`() {
        // AppSettings keeps every credential in the encrypted AuthStore
        // (readSecret / writeSecret), so the settings file itself is safe to
        // back up, and excluding it would cost everyone their settings on a
        // new phone.
        listOf("backup_rules.xml", "data_extraction_rules.xml").forEach { file ->
            assertFalse("bitchord_settings.xml must stay in $file", rules(file).contains("bitchord_settings.xml"))
        }
    }

    @Test
    fun `the phone state permission a library drags in is removed`() {
        val manifest = read("src/main/AndroidManifest.xml")
        val declaration = Regex("""<uses-permission\s+android:name="android\.permission\.READ_PHONE_STATE"\s+tools:node="remove"\s*/>""")
        assertEquals(1, declaration.findAll(manifest).count())
    }
}
