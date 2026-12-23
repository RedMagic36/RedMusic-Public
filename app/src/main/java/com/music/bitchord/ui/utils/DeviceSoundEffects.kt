package com.music.bitchord.ui.utils

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

object DeviceSoundEffects {
    fun oplusSoundEffectIntent(context: Context): Intent? {
        val pm = context.packageManager
        val explicit = listOf(
            Intent().setClassName("com.oplus.audio.effect", "com.oplus.audio.effect.ui.EffectMainActivity"),
            Intent().setClassName("com.oplus.audio.effect", "com.oplus.audio.effect.MainActivity"),
            Intent().setClassName("com.oplus.audio.effectcenter", "com.oplus.audio.effectcenter.ui.EffectCenterMainActivity"),
            Intent().setClassName("com.oneplus.sound.tuner", "com.oneplus.sound.tuner.SoundTunerActivity"),
            Intent().setClassName("com.oneplus.sound.tuner", "com.oneplus.sound.tuner.MainActivity"),
        )
        explicit.firstOrNull { canResolve(pm, it) }?.let { return it }

        val actions = listOf(
            Intent("com.oplus.audio.effect.action.EFFECT_CENTER"),
            Intent("oplus.intent.action.DOLBY_SETTINGS"),
            Intent("android.media.action.DISPLAY_AUDIO_EFFECT_CONTROL_PANEL").setPackage("com.oplus.audio.effect"),
        )
        actions.firstOrNull { canResolve(pm, it) }?.let { return it }

        return listOf(
            "com.oplus.audio.effect",
            "com.oplus.audio.effectcenter",
            "com.oneplus.sound.tuner",
            "com.oplus.dolby",
        ).firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it) }
    }

    private fun canResolve(pm: PackageManager, intent: Intent): Boolean =
        runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty() }
            .getOrDefault(false)
}
