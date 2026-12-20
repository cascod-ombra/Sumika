package io.github.cascodombra.sumika

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.Color

/** Launcher icon variants. Each is an activity-alias in the manifest; exactly one is enabled. */
enum class AppIcon(val alias: String, val background: Color, val mark: Color) {
    INK("IconInk", Color(0xFF000000), Color(0xFFF4F1EA)),
    PAPER("IconPaper", Color(0xFFF4F1EA), Color(0xFF111111)),
    CRIMSON("IconCrimson", Color(0xFF000000), Color(0xFFEE2A4A)),
    AMBER("IconAmber", Color(0xFF000000), Color(0xFFF59E0B)),
    GREEN("IconGreen", Color(0xFF000000), Color(0xFF1DB954)),
    INDIGO("IconIndigo", Color(0xFF0B0B1A), Color(0xFF8B8EF8)),
    LAVENDER("IconLavender", Color(0xFF000000), Color(0xFFA78BFA)),
    CYAN("IconCyan", Color(0xFF000000), Color(0xFF06B6D4)),
}

object AppIcons {
    private fun component(context: Context, icon: AppIcon) =
        ComponentName(context.packageName, "io.github.cascodombra.sumika.${icon.alias}")

    /** The icon the launcher shows now (INK if none was ever changed). */
    fun current(context: Context): AppIcon {
        val pm = context.packageManager
        return AppIcon.entries.firstOrNull { icon ->
            when (pm.getComponentEnabledSetting(component(context, icon))) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon == AppIcon.INK
                else -> false
            }
        } ?: AppIcon.INK
    }

    /** Enables [icon] first, then disables the others, so the app is never without a launcher entry. */
    fun set(context: Context, icon: AppIcon) {
        val pm = context.packageManager
        pm.setComponentEnabledSetting(component(context, icon), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        AppIcon.entries.filter { it != icon }.forEach {
            pm.setComponentEnabledSetting(component(context, it), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        }
    }
}
