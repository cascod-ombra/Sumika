package io.github.cascodombra.sumika.anime

import io.github.cascodombra.sumika.anime.tv.TvShape
import android.content.Context
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.anime.upscale.UpscaleLevel

/** Anime player preferences. All of them work without an account or any server of ours. */
object PlayerSettings {
    private const val FILE = "sumika_prefs"
    private fun p(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Seconds skipped by a double tap or the ±10 buttons. */
    fun seekSeconds(c: Context) = p(c).getInt("player_seek_seconds", 10)
    fun setSeekSeconds(c: Context, v: Int) = p(c).edit().putInt("player_seek_seconds", v).apply()

    /** Length of the manual "skip intro" button when the episode has no opening times. */
    fun introSeconds(c: Context) = p(c).getInt("player_intro_seconds", 85)
    fun setIntroSeconds(c: Context, v: Int) = p(c).edit().putInt("player_intro_seconds", v).apply()

    fun autoplayNext(c: Context) = p(c).getBoolean("player_autoplay", true)
    fun setAutoplayNext(c: Context, v: Boolean) = p(c).edit().putBoolean("player_autoplay", v).apply()

    /** How much of an episode must be watched to count it as watched, in percent. */
    fun seenPercent(c: Context) = p(c).getInt("player_seen_percent", 85)
    fun setSeenPercent(c: Context, v: Int) = p(c).edit().putInt("player_seen_percent", v).apply()

    fun hideAfterMs(c: Context) = p(c).getInt("player_hide_ms", 4_000)
    fun setHideAfterMs(c: Context, v: Int) = p(c).edit().putInt("player_hide_ms", v).apply()

    /** Holding a finger on the video plays it at double speed until it is lifted. */
    fun holdSpeed(c: Context) = p(c).getBoolean("player_hold_speed", true)
    fun setHoldSpeed(c: Context, v: Boolean) = p(c).edit().putBoolean("player_hold_speed", v).apply()

    /** Show "Skip opening / ending / recap" when the episode has those times. */
    fun skipButtons(c: Context) = p(c).getBoolean("player_skip_buttons", true)
    fun setSkipButtons(c: Context, v: Boolean) = p(c).edit().putBoolean("player_skip_buttons", v).apply()

    /** Skip openings, endings and recaps by themselves, after a short notice. */
    fun autoSkip(c: Context) = p(c).getBoolean("player_auto_skip", false)
    fun setAutoSkip(c: Context, v: Boolean) = p(c).edit().putBoolean("player_auto_skip", v).apply()

    /** Ask AniSkip (a free community service) for opening and ending times when the source has none. */
    fun aniSkip(c: Context) = p(c).getBoolean("player_aniskip", true)
    fun setAniSkip(c: Context, v: Boolean) = p(c).edit().putBoolean("player_aniskip", v).apply()

    /** Last audio and subtitle language picked; "off" = subtitles turned off. Chosen again next time. */
    fun audioLanguage(c: Context): String? = p(c).getString("player_audio_lang", null)
    fun setAudioLanguage(c: Context, v: String?) = p(c).edit().putString("player_audio_lang", v).apply()
    fun subtitleLanguage(c: Context): String? = p(c).getString("player_sub_lang", null)
    fun setSubtitleLanguage(c: Context, v: String?) = p(c).edit().putString("player_sub_lang", v).apply()

    /** Subtitle style. */
    fun subSize(c: Context) = p(c).getInt("player_sub_size", 19)
    fun setSubSize(c: Context, v: Int) = p(c).edit().putInt("player_sub_size", v).apply()
    fun subBackground(c: Context) = p(c).getInt("player_sub_bg", 40)
    fun setSubBackground(c: Context, v: Int) = p(c).edit().putInt("player_sub_bg", v).apply()
    fun subBold(c: Context) = p(c).getBoolean("player_sub_bold", true)
    fun setSubBold(c: Context, v: Boolean) = p(c).edit().putBoolean("player_sub_bold", v).apply()
    fun subYellow(c: Context) = p(c).getBoolean("player_sub_yellow", false)
    fun setSubYellow(c: Context, v: Boolean) = p(c).edit().putBoolean("player_sub_yellow", v).apply()

    /** Redraws low resolution episodes sharper on the GPU: "off", "light" or "high". */
    fun upscale(c: Context): UpscaleLevel = UpscaleLevel.of(p(c).getString("player_upscale", null))
    fun setUpscale(c: Context, v: UpscaleLevel) = p(c).edit().putString("player_upscale", v.key).apply()

    /** How a picture of another shape sits on a television. */
    internal fun tvShape(c: Context): TvShape = p(c).getString("player_tv_shape", null).let { v -> TvShape.entries.firstOrNull { it.name == v } } ?: TvShape.FIT
    internal fun setTvShape(c: Context, v: TvShape) = p(c).edit().putString("player_tv_shape", v.name).apply()

    /** Highest stream quality on metered networks ("best" = no limit, or "1080", "720", "480", "360"). */
    fun meteredQuality(c: Context): String = p(c).getString("player_metered_quality", "720") ?: "720"
    fun setMeteredQuality(c: Context, v: String) = p(c).edit().putString("player_metered_quality", v).apply()

    /** Anime downloads: preferred quality ("best", "1080", "720", "480", "360"). */
    fun downloadQuality(c: Context): String = p(c).getString("anime_download_quality", "720") ?: "720"
    fun setDownloadQuality(c: Context, v: String) = p(c).edit().putString("anime_download_quality", v).apply()
    fun downloadWifiOnly(c: Context): Boolean = p(c).getBoolean("anime_download_wifi_only", true)
    fun setDownloadWifiOnly(c: Context, v: Boolean) = p(c).edit().putBoolean("anime_download_wifi_only", v).apply().also { AppPrefs.downloadChanges++ }
    fun downloadParallel(c: Context): Int = p(c).getInt("anime_download_parallel", 1).coerceIn(1, 3)
    fun setDownloadParallel(c: Context, v: Int) = p(c).edit().putInt("anime_download_parallel", v.coerceIn(1, 3)).apply()
    /** While a series of the library is watched, how many of the next episodes are downloaded (0 = off). */
    fun downloadAhead(c: Context): Int = p(c).getInt("anime_download_ahead", 0).coerceIn(0, 3)
    fun setDownloadAhead(c: Context, v: Int) = p(c).edit().putInt("anime_download_ahead", v.coerceIn(0, 3)).apply()
    fun deleteAfterWatched(c: Context): Boolean = p(c).getBoolean("anime_delete_after_watched", false)
    fun setDeleteAfterWatched(c: Context, v: Boolean) = p(c).edit().putBoolean("anime_delete_after_watched", v).apply()
}
