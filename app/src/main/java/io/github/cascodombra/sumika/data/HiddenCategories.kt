package io.github.cascodombra.sumika.data

/** Returns true when a series belongs to at least one category and every one of them is hidden. */
fun isSeriesHidden(
    categoryIds: Set<Long>,
    hiddenCategoryIds: Set<Long>,
): Boolean = categoryIds.isNotEmpty() && categoryIds.all { it in hiddenCategoryIds }

/** Filters out hidden categories unless [revealed] is true. */
fun <T> visibleCategories(
    categories: List<T>,
    revealed: Boolean,
    isHidden: (T) -> Boolean,
): List<T> = if (revealed) categories else categories.filterNot(isHidden)

/** Builds a seriesId -> categoryIds map from link entries. */
fun <L> categoryLinkMap(
    links: Iterable<L>,
    seriesId: (L) -> Long,
    categoryId: (L) -> Long,
): Map<Long, Set<Long>> {
    val result = HashMap<Long, MutableSet<Long>>()
    for (link in links) {
        result.getOrPut(seriesId(link)) { HashSet() }.add(categoryId(link))
    }
    return result
}

/** Ids of the series that sit only in hidden categories. */
fun <L> hiddenOnlySeries(
    links: Iterable<L>,
    hiddenCategoryIds: Set<Long>,
    seriesId: (L) -> Long,
    categoryId: (L) -> Long,
): Set<Long> {
    if (hiddenCategoryIds.isEmpty()) return emptySet()
    return categoryLinkMap(links, seriesId, categoryId).filterValues { isSeriesHidden(it, hiddenCategoryIds) }.keys
}

/**
 * Categories of a series moved onto another one, which may already have its own: both are kept.
 * If either was hidden only the hidden ones stay, since a visible one would show the series again.
 */
fun carriedCategories(from: Collection<Long>, to: Collection<Long>, hiddenCategoryIds: Set<Long>): List<Long> {
    val all = (to + from).distinct()
    val hidden = listOf(from, to).any { isSeriesHidden(it.toSet(), hiddenCategoryIds) }
    return if (hidden) all.filter { it in hiddenCategoryIds } else all
}

/** Excludes series belonging only to hidden categories unless [revealed] is true. */
fun <T> filterHiddenSeries(
    items: List<T>,
    links: Map<Long, Set<Long>>,
    hiddenCategoryIds: Set<Long>,
    revealed: Boolean,
    seriesId: (T) -> Long,
): List<T> {
    if (revealed || hiddenCategoryIds.isEmpty()) return items
    return items.filterNot { item -> isSeriesHidden(links[seriesId(item)].orEmpty(), hiddenCategoryIds) }
}

/** Keys identifying series that must be excluded from local Home suggestions. */
data class HiddenSeriesKeys(
    val anilistIds: Set<Int> = emptySet(),
    val malIds: Set<Int> = emptySet(),
    val normalizedTitles: Set<String> = emptySet(),
) {
    val isEmpty: Boolean get() = anilistIds.isEmpty() && malIds.isEmpty() && normalizedTitles.isEmpty()
}

/** Builds [HiddenSeriesKeys] for series belonging only to hidden categories unless [revealed] is true. */
fun <T> hiddenSeriesKeys(
    items: Iterable<T>,
    links: Map<Long, Set<Long>>,
    hiddenCategoryIds: Set<Long>,
    revealed: Boolean,
    seriesId: (T) -> Long,
    anilistId: (T) -> Int?,
    malId: (T) -> Int?,
    titles: (T) -> List<String>,
): HiddenSeriesKeys {
    if (revealed || hiddenCategoryIds.isEmpty()) return HiddenSeriesKeys()
    val ani = HashSet<Int>()
    val mal = HashSet<Int>()
    val names = HashSet<String>()
    for (item in items) {
        if (!isSeriesHidden(links[seriesId(item)].orEmpty(), hiddenCategoryIds)) continue
        anilistId(item)?.let(ani::add)
        malId(item)?.let(mal::add)
        titles(item).map(::normalizeTitle).filterTo(names) { it.isNotEmpty() }
    }
    return HiddenSeriesKeys(ani, mal, names)
}

/** Excludes local suggestion interests belonging to hidden-only series. */
fun filterHiddenInterests(
    interests: List<Interest>,
    hiddenKeys: HiddenSeriesKeys,
): List<Interest> {
    if (hiddenKeys.isEmpty) return interests
    return interests.filterNot { interest ->
        (interest.anilistId != null && interest.anilistId in hiddenKeys.anilistIds) ||
            (interest.malId != null && interest.malId in hiddenKeys.malIds) ||
            normalizeTitle(interest.title).let { it.isNotEmpty() && it in hiddenKeys.normalizedTitles }
    }
}
