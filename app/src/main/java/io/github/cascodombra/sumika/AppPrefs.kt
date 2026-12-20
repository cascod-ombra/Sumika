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

    fun logo(context: Context): LogoColor =
        LogoColor.fromKey(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_LOGO, null))

    fun setLogo(context: Context, color: LogoColor) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_LOGO, color.key).apply()
    }
}
