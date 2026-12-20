package io.github.cascodombra.sumika.data

import java.time.LocalDate

/** One series in the Wrapped ranking. */
data class SeriesStat(
    val id: Long,
    val title: String,
    val thumbnailUrl: String?,
    val source: Long?,
    val millis: Long,
    /** Different chapters or episodes opened. */
    val items: Int,
)

/** When someone reads or watches most. */
enum class Rhythm { EARLY_BIRD, DAYTIME, EVENING, NIGHT_OWL }

/** A year of reading (or watching), computed from the activity log. */
data class WrappedStats(
    val year: Int,
    val kind: Int,
    val totalMillis: Long,
    val items: Int,
    val series: Int,
    val sources: Int,
    val top: List<SeriesStat>,
    val genres: List<Pair<String, Long>>,
    /** Time per hour of the day, 24 entries. */
    val hours: List<Long>,
    val peakHour: Int,
    val rhythm: Rhythm,
    val activeDays: Int,
    val longestStreak: Int,
    val busiestDay: LocalDate,
    val busiestDayMillis: Long,
    /** Time per month, 12 entries. */
    val months: List<Long>,
)

/** Days of [year] as epoch days, for the activity queries. */
fun yearRange(year: Int): IntRange =
    LocalDate.of(year, 1, 1).toEpochDay().toInt()..LocalDate.of(year, 12, 31).toEpochDay().toInt()

/**
 * Builds the Wrapped from the activity rows of one kind and year. Null when there is too little to
 * show (under a minute in total), so the app does not present an empty story.
 */
fun computeWrapped(rows: List<ActivityRow>, year: Int, kind: Int): WrappedStats? {
    val range = yearRange(year)
    val list = rows.filter { it.kind == kind && it.day in range && it.millis > 0 }
    val total = list.sumOf { it.millis }
    if (total < 60_000) return null

    val bySeries = list.groupBy { it.seriesId }.map { (id, r) ->
        val first = r.first()
        SeriesStat(id, first.title ?: "?", first.thumbnailUrl, first.source, r.sumOf { it.millis }, r.map { it.itemId }.toSet().size)
    }.sortedWith(compareByDescending<SeriesStat> { it.millis }.thenBy { it.title })

    val genres = mutableMapOf<String, Long>()
    list.groupBy { it.seriesId }.values.forEach { r ->
        val ms = r.sumOf { it.millis }
        r.first().genres.orEmpty().split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
            .forEach { g -> genres.merge(g, ms, Long::plus) }
    }

    val hours = LongArray(24).also { h -> list.forEach { h[it.hour.coerceIn(0, 23)] += it.millis } }.toList()
    val peak = hours.indices.maxBy { hours[it] }

    val perDay = list.groupBy { it.day }.mapValues { (_, r) -> r.sumOf { it.millis } }
    val days = perDay.keys.sorted()
    var best = 0
    var run = 0
    var prev = Int.MIN_VALUE
    for (d in days) {
        run = if (d == prev + 1) run + 1 else 1
        best = maxOf(best, run)
        prev = d
    }
    val busiest = perDay.maxWith(compareBy<Map.Entry<Int, Long>> { it.value }.thenBy { -it.key })
    val months = LongArray(12).also { m -> list.forEach { m[LocalDate.ofEpochDay(it.day.toLong()).monthValue - 1] += it.millis } }.toList()

    return WrappedStats(
        year = year,
        kind = kind,
        totalMillis = total,
        items = list.map { it.itemId }.toSet().size,
        series = bySeries.size,
        sources = list.mapNotNull { it.source }.toSet().size,
        top = bySeries.take(5),
        genres = genres.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).take(5).map { it.key to it.value },
        hours = hours,
        peakHour = peak,
        rhythm = when (peak) {
            in 5..10 -> Rhythm.EARLY_BIRD
            in 11..16 -> Rhythm.DAYTIME
            in 17..21 -> Rhythm.EVENING
            else -> Rhythm.NIGHT_OWL
        },
        activeDays = perDay.size,
        longestStreak = best,
        busiestDay = LocalDate.ofEpochDay(busiest.key.toLong()),
        busiestDayMillis = busiest.value,
        months = months,
    )
}
