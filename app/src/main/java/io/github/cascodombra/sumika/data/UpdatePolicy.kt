package io.github.cascodombra.sumika.data

import android.content.Context

/** When the newest chapter or episode of a library series came out, as far as the app can tell. */
data class NewestRelease(
    val id: Long,
    /** Latest release date given by the source (0 = it gives none). */
    val released: Long,
    /** Latest time the app found something new after the series was added (0 = never). */
    val found: Long,
    /** Latest time anything was fetched at all. */
    val fetched: Long,
) {
    val at: Long get() = maxOf(released, found).takeIf { it > 0 } ?: fetched
}

private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

/** A background check that was cut short is picked up again within this time; later it starts over. */
private const val RESUME_WITHIN_MS = 3 * HOUR_MS

/** Finds older than this are no news any more. */
private const val ANNOUNCE_WITHIN_MS = 3 * DAY_MS

/**
 * A site that does not answer must not use up the time and battery of a background check: after three
 * failures in a row its other series wait for the next one.
 */
internal class SourceTrouble(private val enabled: Boolean, private val limit: Int = 3) {
    private val inARow = java.util.concurrent.ConcurrentHashMap<Long, Int>()

    fun givenUp(source: Long): Boolean = enabled && (inARow[source] ?: 0) >= limit
    fun worked(source: Long) { inARow.remove(source) }
    fun failed(source: Long) { inARow.merge(source, 1, Int::plus) }
}

/** How long a series may go unchecked in the background: longer the longer nothing came out. */
internal fun quietInterval(newestAt: Long, now: Long): Long = when {
    newestAt <= 0 -> 0
    now - newestAt < 45 * DAY_MS -> 0
    now - newestAt < 180 * DAY_MS -> 3 * DAY_MS
    else -> 7 * DAY_MS
}

/** Whether a background check should ask about this series now. A little early is fine: checks never run on the dot. */
internal fun dueForCheck(lastRefresh: Long, newestAt: Long, now: Long): Boolean {
    val interval = quietInterval(newestAt, now)
    // A date in the future means the clock was changed: check, and it fixes itself.
    return interval == 0L || lastRefresh > now || now - lastRefresh >= interval - 3 * HOUR_MS
}

/**
 * Whether it is time to ask for title, cover, description and status too, besides the chapter list.
 * They hardly ever change, so once a week is enough: each series has its own weekday, and they are
 * due when that day has come since the last check.
 */
internal fun detailsDue(id: Long, lastRefresh: Long, now: Long): Boolean {
    if (lastRefresh <= 0 || lastRefresh > now) return true
    val from = lastRefresh / DAY_MS
    val to = now / DAY_MS
    if (to - from >= 7) return true
    return (from + 1..to).any { (it + id) % 7 == 0L }
}

/** What a check has to do: [series] still to ask about, and when it first [startedAt]. */
internal class UpdatePlan<T>(val series: List<T>, val startedAt: Long)

/**
 * Remembers when a background check started until it ends. Android may stop one halfway (about ten
 * minutes are allowed); the next attempt goes on with the series not reached yet, instead of asking
 * the first ones again and never getting to the last.
 *
 * Separately it remembers since when finds have not been announced to the user yet, which may span
 * more than one attempt.
 */
internal class UpdateRun(context: Context, private val key: String) {
    private val prefs = context.getSharedPreferences("update_runs", Context.MODE_PRIVATE)

    /** Start time of a check left halfway a short while ago, or null. */
    fun interrupted(now: Long): Long? = prefs.getLong(key, 0L).takeIf { it in (now - RESUME_WITHIN_MS)..now }

    fun begin(at: Long) {
        val edit = prefs.edit().putLong(key, at)
        if (announceFrom(at) == at) edit.putLong(unannounced, at)
        edit.apply()
    }

    fun end() = prefs.edit().remove(key).apply()

    /** Finds from this time on have not been announced; [startedAt] if there are no older ones. */
    fun announceFrom(startedAt: Long): Long =
        prefs.getLong(unannounced, 0L).takeIf { it in (startedAt - ANNOUNCE_WITHIN_MS)..startedAt } ?: startedAt

    fun announced() = prefs.edit().remove(unannounced).apply()

    private val unannounced get() = "$key-unannounced"

    companion object {
        const val MANGA = "manga"
        const val ANIME = "anime"
    }
}

/** The series a background check asks about; [quiet] = skip for now those with nothing new for a long time. */
internal fun <T> backgroundPlan(
    series: List<T>,
    id: (T) -> Long,
    lastRefresh: (T) -> Long,
    newest: Map<Long, NewestRelease>,
    quiet: Boolean,
    interruptedAt: Long?,
    now: Long,
): UpdatePlan<T> {
    val left = if (interruptedAt == null) series else series.filter { lastRefresh(it) < interruptedAt }
    val due = if (!quiet) left else left.filter { dueForCheck(lastRefresh(it), newest[id(it)]?.at ?: 0L, now) }
    // The ones waiting the longest first: if there is not time for all, it is never the same ones left out.
    return UpdatePlan(due.sortedBy(lastRefresh), interruptedAt ?: now)
}
