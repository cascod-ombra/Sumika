package io.github.cascodombra.sumika

import android.content.Context
import io.github.cascodombra.sumika.designsystem.theme.ThemeChoice

/** Preferenze semplici dell'app (in seguito passeranno a un archivio dedicato). */
object AppPrefs {
    private const val FILE = "sumika_prefs"
    private const val KEY_THEME = "theme"

    fun theme(context: Context): ThemeChoice =
        ThemeChoice.fromKey(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_THEME, null))

    fun setTheme(context: Context, choice: ThemeChoice) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_THEME, choice.key).apply()
    }
}
