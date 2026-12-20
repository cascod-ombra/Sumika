package io.github.cascodombra.sumika.data

import java.time.LocalDate
import java.time.YearMonth

/** One series in the Analytics ranking. */
data class SeriesStat(
    val id: Long,
    val title: String,
    val thumbnailUrl: String?,
    val source: Long?,
    val millis: Long,
    /** Different chapters or episodes opened. */
    val items: Int,
    val customCover: String? = null,
)

/** All-time statistics for one kind (manga or anime), computed from the activity log. */
data class Stats(
    val kind: Int,
    val totalMillis: Long,
    val items: Int,
    val series: Int,
    val sources: Int,
    val activeDays: Int,
    val currentStreak: Int,
    val longestStreak: Int,
    val last7Millis: Long,
    val last30Millis: Long,
    /** Average time on the days with any activity. */
    val perActiveDayMillis: Long,
    val firstDay: LocalDate,
    val top: List<SeriesStat>,
    val genres: List<Pair<String, Long>>,
    /** Time per hour of the day, 24 entries. */
    val hours: List<Long>,
    /** Time per weekday, Monday first, 7 entries. */
    val weekdays: List<Long>,
    /** The last 30 days, oldest first. */
    val days: List<Long>,
    /** The last 12 months, oldest first. */
    val months: List<Pair<YearMonth, Long>>,
)

/** Null when nothing was read or watched yet. */
fun computeStats(rows: List<ActivityRow>, kind: Int, today: LocalDate = LocalDate.now()): Stats? {
    val list = rows.filter { it.kind == kind && it.millis > 0 }
    if (list.isEmpty()) return null
    val todayN = today.toEpochDay().toInt()

    val bySeries = list.groupBy { it.seriesId }.map { (id, r) ->
        val first = r.first()
        SeriesStat(id, first.title ?: "?", first.thumbnailUrl, first.source, r.sumOf { it.millis }, r.map { it.itemId }.toSet().size, first.customCover)
    }.sortedWith(compareByDescending<SeriesStat> { it.millis }.thenBy { it.title })

    val genres = mutableMapOf<String, Long>()
    list.groupBy { it.seriesId }.values.forEach { r ->
        val ms = r.sumOf { it.millis }
        r.first().genres.orEmpty().split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
            .forEach { g -> genres.merge(g, ms, Long::plus) }
    }

    val perDay = list.groupBy { it.day }.mapValues { (_, r) -> r.sumOf { it.millis } }
    val sortedDays = perDay.keys.sorted()
    var best = 0
    var run = 0
    var prev = Int.MIN_VALUE
    for (d in sortedDays) {
        run = if (d == prev + 1) run + 1 else 1
        best = maxOf(best, run)
        prev = d
    }
    // The current streak still counts if today has nothing yet but yesterday has.
    var current = 0
    var d = if (todayN in perDay) todayN else todayN - 1
    while (d in perDay) { current++; d-- }

    val total = list.sumOf { it.millis }
    val hours = LongArray(24).also { h -> list.forEach { h[it.hour.coerceIn(0, 23)] += it.millis } }.toList()
    val weekdays = LongArray(7).also { w -> perDay.forEach { (day, ms) -> w[LocalDate.ofEpochDay(day.toLong()).dayOfWeek.value - 1] += ms } }.toList()
    val days = (29 downTo 0).map { perDay[todayN - it] ?: 0L }
    val thisMonth = YearMonth.from(today)
    val byMonth = perDay.entries.groupBy({ YearMonth.from(LocalDate.ofEpochDay(it.key.toLong())) }, { it.value })
    val months = (11 downTo 0).map { thisMonth.minusMonths(it.toLong()) }.map { it to (byMonth[it]?.sum() ?: 0L) }

    return Stats(
        kind = kind,
        totalMillis = total,
        items = list.map { it.itemId }.toSet().size,
        series = bySeries.size,
        sources = list.mapNotNull { it.source }.toSet().size,
        activeDays = perDay.size,
        currentStreak = current,
        longestStreak = best,
        last7Millis = perDay.filterKeys { it > todayN - 7 && it <= todayN }.values.sum(),
        last30Millis = perDay.filterKeys { it > todayN - 30 && it <= todayN }.values.sum(),
        perActiveDayMillis = total / perDay.size,
        firstDay = LocalDate.ofEpochDay(sortedDays.first().toLong()),
        top = bySeries.take(10),
        genres = genres.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).take(8).map { it.key to it.value },
        hours = hours,
        weekdays = weekdays,
        days = days,
        months = months,
    )
}
