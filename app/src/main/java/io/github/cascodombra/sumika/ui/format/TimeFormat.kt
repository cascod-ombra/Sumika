package io.github.cascodombra.sumika.ui.format

import android.content.res.Resources
import io.github.cascodombra.sumika.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Tempi e date scritti con le stringhe dell'app (non con quelle di sistema), così sono nella stessa
 * lingua del resto dell'interfaccia. Le date usano l'inglese finché l'app è solo in inglese.
 */
object TimeFormat {
    private val dateFormat get() = SimpleDateFormat("d MMM yyyy", Locale.ENGLISH)

    /** "2 h 14 min", "14 min", "< 1 min". */
    fun duration(res: Resources, ms: Long): String {
        val minutes = ms / 60_000
        if (minutes < 1) return res.getString(R.string.time_less_than_minute)
        val h = minutes / 60
        val m = minutes % 60
        return if (h == 0L) res.getString(R.string.time_minutes, m) else res.getString(R.string.time_hours_minutes, h, m)
    }

    /** "just now", "5 min ago", "3 h ago", "yesterday", "4 days ago", poi la data. */
    fun ago(res: Resources, at: Long, now: Long = System.currentTimeMillis()): String {
        val diff = (now - at).coerceAtLeast(0)
        val minutes = diff / 60_000
        return when {
            minutes < 1 -> res.getString(R.string.time_just_now)
            minutes < 60 -> res.getQuantityString(R.plurals.time_minutes_ago, minutes.toInt(), minutes)
            minutes < 24 * 60 && sameDay(at, now) -> res.getQuantityString(R.plurals.time_hours_ago, (minutes / 60).toInt(), minutes / 60)
            isYesterday(at, now) -> res.getString(R.string.time_yesterday)
            diff < 7L * 24 * 3600 * 1000 -> {
                val days = (diff / (24 * 3600 * 1000)).coerceAtLeast(2)
                res.getQuantityString(R.plurals.time_days_ago, days.toInt(), days)
            }
            else -> date(at)
        }
    }

    /** Playback position as 4:05 or 1:02:05. */
    fun clock(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val sec = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) else String.format(Locale.ROOT, "%d:%02d", m, sec)
    }

    fun date(at: Long): String = dateFormat.format(Date(at))

    private fun sameDay(a: Long, b: Long): Boolean {
        val ca = Calendar.getInstance().apply { timeInMillis = a }
        val cb = Calendar.getInstance().apply { timeInMillis = b }
        return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) && ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
    }

    private fun isYesterday(at: Long, now: Long): Boolean {
        val y = Calendar.getInstance().apply { timeInMillis = now; add(Calendar.DAY_OF_YEAR, -1) }
        return sameDay(at, y.timeInMillis)
    }
}
