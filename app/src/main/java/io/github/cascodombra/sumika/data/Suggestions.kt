package io.github.cascodombra.sumika.data

/** IDs are scoped to one media type. A zero score means unrated. */
data class Interest(
    val anilistId: Int?,
    val malId: Int?,
    val title: String,
    val genres: String?,
    val finished: Boolean,
    val recent: Long,
    val score: Int,
)

data class Recommendation(
    val anilistId: Int,
    val malId: Int?,
    val title: String,
    val cover: String?,
    val topics: Set<String>,
    val aliases: Set<String> = emptySet(),
)

internal data class Related(val topics: Set<String>, val titles: List<Recommendation>)
internal data class Catalogue(val trending: List<Recommendation>, val popular: List<Recommendation>)
internal data class Suggestions(
    val recommended: List<Recommendation> = emptyList(),
    val because: List<Recommendation> = emptyList(),
    val trending: List<Recommendation> = emptyList(),
    val source: String? = null,
    /** AniList has answered, or cannot: nothing more is about to appear among the rows. */
    val settled: Boolean = false,
)

internal fun mergeInterests(entries: List<Interest>): List<Interest> {
    val anilistByMal = entries.filter { it.anilistId != null && it.malId != null }
        .associate { it.malId to it.anilistId }
    return entries.groupBy {
        val id = it.anilistId ?: anilistByMal[it.malId]
        when {
            id != null -> "ani:$id"
            it.malId != null -> "mal:${it.malId}"
            else -> "name:${normalizeTitle(it.title)}"
        }
    }.values.map { group ->
        group.first().copy(
            anilistId = group.firstNotNullOfOrNull { it.anilistId },
            malId = group.firstNotNullOfOrNull { it.malId },
            genres = group.flatMap { it.genres.orEmpty().lines() }.filter { it.isNotBlank() }.distinct().joinToString("\n"),
            finished = group.any { it.finished },
            recent = group.maxOf { it.recent },
            score = group.map { it.score }.filter { it > 0 }.average().takeIf { it.isFinite() }?.toInt() ?: 0,
        )
    }
}

internal fun seedsFor(profile: List<Interest>): List<Interest> {
    val identified = profile.filter { it.anilistId != null || it.malId != null }
    val recent = identified.filter { it.recent > 0 }.sortedByDescending { it.recent }
    val favorites = identified.filter { it.score >= 70 }.sortedByDescending { it.score }
    return (recent.take(2) + favorites.take(4) + recent + identified)
        .distinctBy { it.anilistId?.toString() ?: "mal${it.malId}" }.take(6)
}

internal fun suggest(
    profile: List<Interest>, seeds: List<Interest>, related: List<Related>, catalogue: Catalogue,
): Suggestions {
    val done = profile.filter { it.finished }
    val ids = done.mapNotNull { it.anilistId }.toSet()
    val mal = done.mapNotNull { it.malId }.toSet()
    val names = done.filter { it.anilistId == null && it.malId == null }
        .map { normalizeTitle(it.title) }.filter { it.isNotBlank() }.toSet()
    fun eligible(item: Recommendation) = item.anilistId !in ids && item.malId !in mal &&
        normalizeTitle(item.title) !in names && item.aliases.none { it in names }

    val topics = mutableMapOf<String, Double>()
    val votes = mutableMapOf<Int, Double>()
    fun weight(entry: Interest) = when {
        entry.score > 0 -> (entry.score - 50) / 20.0
        entry.recent > 0 -> 1.0
        else -> 0.4
    }
    fun learn(tags: Collection<String>, value: Double) {
        for (tag in tags) {
            val key = normalizeTitle(tag)
            if (key.isNotEmpty()) topics[key] = (topics[key] ?: 0.0) + value
        }
    }
    profile.forEach { learn(it.genres.orEmpty().lines(), weight(it)) }
    seeds.zip(related).forEach { (entry, group) ->
        learn(group.topics, weight(entry))
        group.titles.forEachIndexed { index, item ->
            votes[item.anilistId] = (votes[item.anilistId] ?: 0.0) + weight(entry) * (12 - index)
        }
    }
    val scale = topics.values.maxOfOrNull { kotlin.math.abs(it) }?.coerceAtLeast(1.0) ?: 1.0
    val pool = (related.flatMap { it.titles } + catalogue.popular + catalogue.trending)
        .distinctBy { it.anilistId }.filter(::eligible)
    val ranked = pool.sortedByDescending { item ->
        val affinity = item.topics.sumOf { topics[normalizeTitle(it)] ?: 0.0 } / scale
        (votes[item.anilistId] ?: 0.0) + affinity * 4
    }
    // Prefer variety across rows, but never empty a row just to avoid overlap.
    val because = related.firstOrNull()?.titles.orEmpty().filter(::eligible).take(8)
    val featured = because.map { it.anilistId }.toSet()
    val picks = ranked.sortedBy { it.anilistId in featured }.take(20)
    return Suggestions(picks, because, catalogue.trending.filter(::eligible).take(20), seeds.firstOrNull()?.title)
}
