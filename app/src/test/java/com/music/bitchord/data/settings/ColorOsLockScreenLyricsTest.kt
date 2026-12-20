package com.music.bitchord.data.settings

import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * The switch that hands the lock screens of OPPO, OnePlus and realme phones
 * the song's lyrics: off until asked for, since those phones show the line
 * being sung in place of the song's name, and remembered under its own key.
 * The prefs are a proxy, the way [LiquidGlassIntensityTest] sets them.
 */
class ColorOsLockScreenLyricsTest {

    private val prefsField = AppSettings::class.java.getDeclaredField("prefs")
    private var saved = false
    private var savedPrefs: Any? = null

    @Before
    fun remember() {
        prefsField.isAccessible = true
        saved = AppSettings.colorOsLockScreenLyrics.value
        savedPrefs = runCatching { prefsField.get(AppSettings) }.getOrNull()
    }

    @After
    fun restore() {
        AppSettings.colorOsLockScreenLyrics.value = saved
        prefsField.set(AppSettings, savedPrefs)
    }

    @Test
    fun `off until asked for`() {
        assertFalse(AppSettings.colorOsLockScreenLyrics.value)
    }

    @Test
    fun `the setter flips it and writes it under its own key`() {
        val writes = mutableListOf<Pair<String, Boolean>>()
        val editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            if (method.name == "putBoolean") {
                writes += args[0] as String to args[1] as Boolean
            }
            if (method.returnType == SharedPreferences.Editor::class.java) proxy else null
        }
        val prefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, _ -> if (method.name == "edit") editor else null }
        prefsField.set(AppSettings, prefs)

        AppSettings.setColorOsLockScreenLyrics(true)
        assertTrue(AppSettings.colorOsLockScreenLyrics.value)
        AppSettings.setColorOsLockScreenLyrics(false)
        assertFalse(AppSettings.colorOsLockScreenLyrics.value)

        assertEquals(
            listOf("coloros_lock_screen_lyrics" to true, "coloros_lock_screen_lyrics" to false),
            writes,
        )
    }
}
