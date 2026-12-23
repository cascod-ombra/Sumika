package io.github.cascodombra.sumika.ui.home

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.ContentMode
import io.github.cascodombra.sumika.R
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow

/** What stands at the top of Home: the switch between the two sides, one side only, or neither. */
enum class HomeSwitch(val label: Int, val only: ContentMode? = null) {
    BOTH(R.string.home_switch_both),
    MANGA(R.string.home_switch_manga, ContentMode.MANGA),
    ANIME(R.string.home_switch_anime, ContentMode.ANIME),
    NONE(R.string.home_switch_none),
}

/** The rows of Home in their first order, with the name they have in Settings on each side. */
enum class HomeRow(val manga: Int, val anime: Int, val animeOnly: Boolean = false) {
    CONTINUE(R.string.home_row_continue_reading, R.string.anime_continue_watching),
    HISTORY(R.string.home_recent, R.string.anime_recent),
    UPDATES(R.string.home_new_chapters, R.string.anime_new_episodes),
    /** Only anime have dates that can be known. */
    SOON(R.string.soon_title, R.string.soon_title, animeOnly = true),
    POPULAR(R.string.home_row_popular, R.string.home_row_popular),
    BECAUSE(R.string.home_row_because_read, R.string.home_row_because_watched),
    RECOMMENDED(R.string.home_recommended, R.string.home_recommended),
    TRENDING(R.string.home_trending_manga, R.string.home_trending_anime),
    UNFINISHED(R.string.home_unfinished, R.string.home_unfinished),
    LIBRARY(R.string.home_from_library, R.string.home_from_library),
}

data class HomeRowChoice(val row: HomeRow, val on: Boolean = true)

/** Reads "CONTINUE,-HISTORY,…" ("-" = off). A row this list does not know, added by an update, goes where it stands by default. */
internal fun parseHomeRows(saved: String?): List<HomeRowChoice> {
    val list = saved.orEmpty().split(',').mapNotNull { part ->
        HomeRow.entries.firstOrNull { it.name == part.removePrefix("-") }?.let { HomeRowChoice(it, !part.startsWith("-")) }
    }.distinctBy { it.row }.toMutableList()
    for (row in HomeRow.entries) if (list.none { it.row == row }) {
        val before = list.indexOfFirst { it.row.ordinal == row.ordinal - 1 }
        list.add(if (row.ordinal == 0) 0 else before + 1, HomeRowChoice(row))
    }
    return list
}

internal fun encodeHomeRows(rows: List<HomeRowChoice>): String = rows.joinToString(",") { (if (it.on) "" else "-") + it.row.name }

/** The list with [row] moved one place up (-1) or down (1). */
internal fun moveHomeRow(rows: List<HomeRowChoice>, row: HomeRow, by: Int): List<HomeRowChoice> {
    val from = rows.indexOfFirst { it.row == row }
    val to = from + by
    if (from < 0 || to !in rows.indices) return rows
    return rows.toMutableList().apply { add(to, removeAt(from)) }
}

object HomePrefs {
    private const val KEY_SWITCH = "home_switch"
    private fun p(c: Context) = c.getSharedPreferences("sumika_prefs", Context.MODE_PRIVATE)
    private fun rowsKey(anime: Boolean) = if (anime) "home_rows_anime" else "home_rows_manga"

    fun switch(c: Context): HomeSwitch = p(c).getString(KEY_SWITCH, null).let { s -> HomeSwitch.entries.firstOrNull { it.name == s } } ?: HomeSwitch.BOTH
    fun setSwitch(c: Context, value: HomeSwitch) = p(c).edit().putString(KEY_SWITCH, value.name).apply()

    fun rows(c: Context, anime: Boolean): List<HomeRowChoice> = parseHomeRows(p(c).getString(rowsKey(anime), null)).filter { anime || !it.row.animeOnly }
    fun setRows(c: Context, anime: Boolean, rows: List<HomeRowChoice>) = p(c).edit().putString(rowsKey(anime), encodeHomeRows(rows)).apply()
    fun resetRows(c: Context, anime: Boolean) = p(c).edit().remove(rowsKey(anime)).apply()

    /** [read] now and after every change of the settings (also from a restored backup). */
    @Composable
    private fun <T> watch(key: Any?, read: (Context) -> T): T {
        val context = LocalContext.current.applicationContext
        val flow = remember(key) {
            callbackFlow {
                trySend(read(context))
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(read(context)) }
                p(context).registerOnSharedPreferenceChangeListener(listener)
                awaitClose { p(context).unregisterOnSharedPreferenceChangeListener(listener) }
            }
        }
        val value by androidx.compose.runtime.key(key) { flow.collectAsStateWithLifecycle(remember { read(context) }) }
        return value
    }

    @Composable fun rememberSwitch(): HomeSwitch = watch(null) { switch(it) }
    @Composable fun rememberRows(anime: Boolean): List<HomeRowChoice> = watch(anime) { rows(it, anime) }
}
