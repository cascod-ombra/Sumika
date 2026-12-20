package io.github.cascodombra.sumika

import android.content.Context
import io.github.cascodombra.sumika.designsystem.components.LogoColor
import io.github.cascodombra.sumika.designsystem.theme.ThemeChoice

/** Preferenze semplici dell'app (in seguito passeranno a un archivio dedicato). */
object AppPrefs {
    private const val FILE = "sumika_prefs"
    private const val KEY_THEME = "theme"
    private const val KEY_COVER_COLORS = "cover_colors"
    private const val KEY_READER_MODE = "reader_mode"
    private const val KEY_LOGO = "logo_color"

    fun theme(context: Context): ThemeChoice =
        ThemeChoice.fromKey(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_THEME, null))

    fun setTheme(context: Context, choice: ThemeChoice) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_THEME, choice.key).apply()
    }

    /** White theme unless the user picked the black one. */
    fun lightTheme(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("light_theme", false)

    fun setLightTheme(context: Context, on: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("light_theme", on).apply()
    }

    fun coverColors(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_COVER_COLORS, true)

    fun setCoverColors(context: Context, on: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_COVER_COLORS, on).apply()
    }

    /** Modalità di lettura predefinita (nome dell'enum); vale per le serie senza una scelta propria. */
    fun readerMode(context: Context): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_READER_MODE, null)

    fun setReaderMode(context: Context, mode: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_READER_MODE, mode).apply()
    }

    /** Playback speed of the anime player, remembered between episodes. */
    fun playerSpeed(context: Context): Float =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getFloat("player_speed", 1f)

    fun setPlayerSpeed(context: Context, speed: Float) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putFloat("player_speed", speed).apply()
    }

    fun logo(context: Context): LogoColor =
        LogoColor.fromKey(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_LOGO, null))

    fun setLogo(context: Context, color: LogoColor) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_LOGO, color.key).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Hours between background update checks; 0 turns them off. */
    fun updateHours(context: Context): Int = prefs(context).getInt("update_hours", 24)
    fun setUpdateHours(context: Context, hours: Int) = prefs(context).edit().putInt("update_hours", hours).apply()
    fun updateWifiOnly(context: Context): Boolean = prefs(context).getBoolean("update_wifi_only", true)
    fun setUpdateWifiOnly(context: Context, on: Boolean) = prefs(context).edit().putBoolean("update_wifi_only", on).apply()
    fun checkBothModes(context: Context): Boolean = prefs(context).getBoolean("update_both", false)
    fun setCheckBothModes(context: Context, on: Boolean) = prefs(context).edit().putBoolean("update_both", on).apply()
    fun skipCompleted(context: Context): Boolean = prefs(context).getBoolean("update_skip_completed", true)
    fun setSkipCompleted(context: Context, on: Boolean) = prefs(context).edit().putBoolean("update_skip_completed", on).apply()

    /** Source whose Popular list is shown in Home ("favourite source"). */
    fun favoriteAnimeSource(context: Context): Long = prefs(context).getLong("favorite_anime_source", 0L)
    fun setFavoriteAnimeSource(context: Context, id: Long) = prefs(context).edit().putLong("favorite_anime_source", id).apply()

    fun favoriteSource(context: Context): Long = prefs(context).getLong("favorite_source", 0L)
    fun setFavoriteSource(context: Context, id: Long) = prefs(context).edit().putLong("favorite_source", id).apply()

    /** Library grid: sort key, direction and active filter. */
    fun librarySort(context: Context): String = prefs(context).getString("library_sort", "LAST_READ")!!
    fun setLibrarySort(context: Context, key: String) = prefs(context).edit().putString("library_sort", key).apply()
    fun librarySortAsc(context: Context): Boolean = prefs(context).getBoolean("library_sort_asc", false)
    fun setLibrarySortAsc(context: Context, on: Boolean) = prefs(context).edit().putBoolean("library_sort_asc", on).apply()

    /** Downloads: only on Wi-Fi, and delete a chapter once read. */
    fun downloadWifiOnly(context: Context): Boolean = prefs(context).getBoolean("download_wifi_only", true)
    fun setDownloadWifiOnly(context: Context, on: Boolean) = prefs(context).edit().putBoolean("download_wifi_only", on).apply()
    fun deleteAfterRead(context: Context): Boolean = prefs(context).getBoolean("delete_after_read", false)
    fun setDeleteAfterRead(context: Context, on: Boolean) = prefs(context).edit().putBoolean("delete_after_read", on).apply()

    /** Hide the app content from screenshots and the recent-apps preview. */
    fun secureScreen(context: Context): Boolean = prefs(context).getBoolean("secure_screen", false)
    fun setSecureScreen(context: Context, on: Boolean) = prefs(context).edit().putBoolean("secure_screen", on).apply()

    /** Incognito: reading saves no history, progress or read time. */
    fun incognito(context: Context): Boolean = prefs(context).getBoolean("incognito", false)
    fun setIncognito(context: Context, on: Boolean) = prefs(context).edit().putBoolean("incognito", on).apply()
}

/** The two halves of the app. */
enum class ContentMode(val key: String) {
    MANGA("manga"),
    ANIME("anime");

    companion object {
        fun fromKey(key: String?): ContentMode = entries.firstOrNull { it.key == key } ?: MANGA
    }
}
