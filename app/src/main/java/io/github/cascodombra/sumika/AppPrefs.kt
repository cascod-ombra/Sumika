package io.github.cascodombra.sumika

import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import io.github.cascodombra.sumika.designsystem.theme.ThemeChoice
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Preferenze semplici dell'app (in seguito passeranno a un archivio dedicato). */
object AppPrefs {
    private const val FILE = "sumika_prefs"
    private const val KEY_COVER_COLORS = "cover_colors"
    private const val KEY_READER_MODE = "reader_mode"

    /** Loads the saved theme into [ThemeState]; the first time it converts the choice of older versions. */
    fun loadTheme(context: Context) {
        val p = prefs(context)
        val old = ThemeChoice.fromOld(p.getString("theme", null), p.getBoolean("light_theme", false))
        val picked = ThemeChoice.fromKey(p.getString("theme_picked", null)) ?: old
        ThemeState.darkPick = ThemeChoice.fromKey(p.getString("theme_dark", null))?.takeIf { !it.light }
            ?: picked.takeIf { !it.light } ?: ThemeChoice.DARK
        ThemeState.lightPick = ThemeChoice.fromKey(p.getString("theme_light", null))?.takeIf { it.light }
            ?: picked.takeIf { it.light } ?: ThemeChoice.WHITE
        ThemeState.picked = picked
        ThemeState.followSystem = p.getBoolean("theme_follow_system", false)
    }

    /** Saves the theme now in [ThemeState]. */
    fun saveTheme(context: Context) {
        prefs(context).edit()
            .putString("theme_picked", ThemeState.picked.key)
            .putString("theme_dark", ThemeState.darkPick.key)
            .putString("theme_light", ThemeState.lightPick.key)
            .putBoolean("theme_follow_system", ThemeState.followSystem)
            .apply()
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
    fun quietLessOften(context: Context): Boolean = prefs(context).getBoolean("update_quiet_less", true)
    fun setQuietLessOften(context: Context, on: Boolean) = prefs(context).edit().putBoolean("update_quiet_less", on).apply()

    /**
     * Favourite sources: each gets its own "Popular on" row in Home, in the order they were starred.
     * Older installs kept a single id under "favorite_source" / "favorite_anime_source"; it is read once.
     */
    fun favoriteSources(context: Context, anime: Boolean): List<Long> {
        val p = prefs(context)
        val key = if (anime) "favorite_anime_sources" else "favorite_sources"
        p.getString(key, null)?.let { s -> return s.split(',').mapNotNull { it.toLongOrNull() }.filter { it != 0L } }
        val old = p.getLong(if (anime) "favorite_anime_source" else "favorite_source", 0L)
        return if (old != 0L) listOf(old) else emptyList()
    }

    /**
     * Go up at every change. A page asleep behind another reads them again when it is back: it is not rebuilt, so
     * what it remembered would stay until the app is closed.
     */
    var favoriteChanges by mutableIntStateOf(0)
        private set
    var downloadChanges by mutableIntStateOf(0)

    fun setFavorite(context: Context, anime: Boolean, id: Long, on: Boolean) {
        val list = favoriteSources(context, anime).filter { it != id } + (if (on) listOf(id) else emptyList())
        prefs(context).edit().putString(if (anime) "favorite_anime_sources" else "favorite_sources", list.joinToString(",")).apply()
        favoriteChanges++
    }

    /** Series page: chapters grouped by volume when the names allow it. */
    fun chaptersByVolume(context: Context): Boolean = prefs(context).getBoolean("chapters_by_volume", true)
    fun setChaptersByVolume(context: Context, on: Boolean) = prefs(context).edit().putBoolean("chapters_by_volume", on).apply()

    /** Library grid: sort key, direction and active filter. */
    fun librarySort(context: Context): String = prefs(context).getString("library_sort", "LAST_READ")!!
    fun setLibrarySort(context: Context, key: String) = prefs(context).edit().putString("library_sort", key).apply()
    fun librarySortAsc(context: Context): Boolean = prefs(context).getBoolean("library_sort_asc", false)
    fun setLibrarySortAsc(context: Context, on: Boolean) = prefs(context).edit().putBoolean("library_sort_asc", on).apply()
    fun animeLibrarySort(context: Context): String = prefs(context).getString("anime_library_sort", "LAST_WATCHED")!!
    fun setAnimeLibrarySort(context: Context, key: String) = prefs(context).edit().putString("anime_library_sort", key).apply()
    fun animeLibrarySortAsc(context: Context): Boolean = prefs(context).getBoolean("anime_library_sort_asc", false)
    fun setAnimeLibrarySortAsc(context: Context, on: Boolean) = prefs(context).edit().putBoolean("anime_library_sort_asc", on).apply()

    /** Downloads: only on Wi-Fi, parallel chapters (1..5), and delete a chapter once read. */
    fun downloadWifiOnly(context: Context): Boolean = prefs(context).getBoolean("download_wifi_only", true)
    fun setDownloadWifiOnly(context: Context, on: Boolean) = prefs(context).edit().putBoolean("download_wifi_only", on).apply().also { downloadChanges++ }
    fun downloadParallel(context: Context): Int = prefs(context).getInt("download_parallel", 2).coerceIn(1, 5)
    fun setDownloadParallel(context: Context, count: Int) = prefs(context).edit().putInt("download_parallel", count.coerceIn(1, 5)).apply()
    /** Progress made elsewhere on a tracking account ([service]) is marked here too. */
    fun trackPull(context: Context, service: String): Boolean = prefs(context).getBoolean("track_pull_$service", false)
    fun setTrackPull(context: Context, service: String, on: Boolean) = prefs(context).edit().putBoolean("track_pull_$service", on).apply()
    fun trackPulledAt(context: Context, service: String): Long = prefs(context).getLong("track_pulled_at_$service", 0)
    fun setTrackPulledAt(context: Context, service: String, at: Long) = prefs(context).edit().putLong("track_pulled_at_$service", at).apply()
    /** Automatic downloads: how many of a series may wait to be read (0 = no limit). */
    fun autoDownloadKeep(context: Context): Int = prefs(context).getInt("auto_download_keep", 5).coerceAtLeast(0)
    fun setAutoDownloadKeep(context: Context, count: Int) = prefs(context).edit().putInt("auto_download_keep", count).apply()
    /** While a series of the library is read, how many of the next chapters are downloaded (0 = off). */
    fun downloadAhead(context: Context): Int = prefs(context).getInt("download_ahead", 0).coerceIn(0, 10)
    fun setDownloadAhead(context: Context, count: Int) = prefs(context).edit().putInt("download_ahead", count.coerceIn(0, 10)).apply()
    fun deleteAfterRead(context: Context): Boolean = prefs(context).getBoolean("delete_after_read", false)
    fun setDeleteAfterRead(context: Context, on: Boolean) = prefs(context).edit().putBoolean("delete_after_read", on).apply()

    /** Hide the app content from screenshots and the recent-apps preview. */
    fun secureScreen(context: Context): Boolean = prefs(context).getBoolean("secure_screen", false)
    fun setSecureScreen(context: Context, on: Boolean) = prefs(context).edit().putBoolean("secure_screen", on).apply()

    /** App lock enabled state and background timeout key. */
    fun appLockEnabled(context: Context): Boolean = prefs(context).getBoolean("app_lock_enabled", false)
    fun setAppLockEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean("app_lock_enabled", on).apply()
    fun appLockTimeout(context: Context): String = prefs(context).getString("app_lock_timeout", "immediately") ?: "immediately"
    fun setAppLockTimeout(context: Context, key: String) = prefs(context).edit().putString("app_lock_timeout", key).apply()

    /**
     * Up to 0.06 incognito was a setting that stayed on after closing the app. True once if it was on, so that
     * the first start after the update opens in incognito instead of quietly recording again.
     */
    fun takeOldIncognito(context: Context): Boolean {
        val p = prefs(context)
        if (!p.contains("incognito")) return false
        return p.getBoolean("incognito", false).also { p.edit().remove("incognito").apply() }
    }

    fun coverColorVersion(context: Context): Int = prefs(context).getInt("migration_cover_color", 1)
    fun setCoverColorVersion(context: Context, version: Int) = prefs(context).edit().putInt("migration_cover_color", version).apply()

    /** Per-series toggle: skip duplicate chapter numbers using scanlator priority. */
    private const val PREFIX_SKIP_DUPLICATES = "skip_duplicates_"
    fun skipDuplicates(context: Context, mangaId: Long): Boolean =
        prefs(context).getBoolean(PREFIX_SKIP_DUPLICATES + mangaId, false)
    fun setSkipDuplicates(context: Context, mangaId: Long, on: Boolean) =
        prefs(context).edit().putBoolean(PREFIX_SKIP_DUPLICATES + mangaId, on).apply()
    fun skipDuplicatesFlow(context: Context, mangaId: Long): Flow<Boolean> = callbackFlow {
        val p = prefs(context)
        val key = PREFIX_SKIP_DUPLICATES + mangaId
        trySend(p.getBoolean(key, false))
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, changed ->
            if (changed == key || changed == null) trySend(sp.getBoolean(key, false))
        }
        p.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()
}

/** The two halves of the app. */
enum class ContentMode(val key: String) {
    MANGA("manga"),
    ANIME("anime");

    companion object {
        fun fromKey(key: String?): ContentMode = entries.firstOrNull { it.key == key } ?: MANGA
    }
}
