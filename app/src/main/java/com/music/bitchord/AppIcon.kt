package com.music.bitchord

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color

/**
 * Pluck launcher colourways exposed via `<activity-alias>` entries in the phone manifest.
 *
 * [Amber] is the shipped default (`android:enabled="true"`). All six share one adaptive
 * monochrome vector so Material You wallpaper theming keeps working across every choice.
 */
enum class AppIcon(
    val alias: String,
    @param:StringRes val labelRes: Int,
    val previewBackground: Color,
    @param:DrawableRes val previewForegroundRes: Int,
) {
    Amber(
        alias = "LauncherAmber",
        labelRes = R.string.app_icon_amber,
        previewBackground = Color(0xFFEFA73A),
        previewForegroundRes = R.drawable.ic_launcher_foreground,
    ),
    Midnight(
        alias = "LauncherMidnight",
        labelRes = R.string.app_icon_midnight,
        previewBackground = Color(0xFF15161B),
        previewForegroundRes = R.drawable.ic_launcher_midnight_foreground,
    ),
    Crimson(
        alias = "LauncherCrimson",
        labelRes = R.string.app_icon_crimson,
        previewBackground = Color(0xFFE11D48),
        previewForegroundRes = R.drawable.ic_launcher_crimson_foreground,
    ),
    Lime(
        alias = "LauncherLime",
        labelRes = R.string.app_icon_lime,
        previewBackground = Color(0xFF84CC16),
        previewForegroundRes = R.drawable.ic_launcher_lime_foreground,
    ),
    Ocean(
        alias = "LauncherOcean",
        labelRes = R.string.app_icon_ocean,
        previewBackground = Color(0xFF2563EB),
        previewForegroundRes = R.drawable.ic_launcher_ocean_foreground,
    ),
    Mono(
        alias = "LauncherMono",
        labelRes = R.string.app_icon_mono,
        previewBackground = Color(0xFFFFFFFF),
        previewForegroundRes = R.drawable.ic_launcher_mono_foreground,
    );

    private fun component(context: Context): ComponentName =
        ComponentName(context.packageName, "com.music.bitchord.$alias")

    companion object {
        /** True only when the manifest declares the phone launcher aliases (false on TV). */
        fun isSupported(context: Context): Boolean = runCatching {
            context.packageManager.getActivityInfo(
                Amber.component(context),
                PackageManager.MATCH_DISABLED_COMPONENTS,
            )
            true
        }.getOrDefault(false)

        fun current(context: Context): AppIcon {
            val pm = context.packageManager
            return entries.firstOrNull {
                pm.getComponentEnabledSetting(it.component(context)) ==
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } ?: Amber
        }

        /** Enables [icon] before disabling the rest so a launcher entry always exists. */
        fun apply(context: Context, icon: AppIcon) {
            if (current(context) == icon) return
            val pm = context.packageManager
            pm.setComponentEnabledSetting(
                icon.component(context),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            entries.forEach { other ->
                if (other != icon) {
                    pm.setComponentEnabledSetting(
                        other.component(context),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP,
                    )
                }
            }
        }
    }
}
