package io.github.cascodombra.sumika.data

/** Trims a scanlator name; null or blank becomes "" (displayed as "Unknown group"). */
fun normalizeScanlator(scanlator: String?): String = scanlator?.trim().orEmpty()

private fun normalizeChapterNumber(number: Float): Float = if (number == 0f) 0f else number

/** Builds a normalized scanlator -> rank lookup map, keeping the lowest rank on duplicate keys. */
fun priorityRankMap(priorities: List<ScanlatorPriority>): Map<String, Int> {
    if (priorities.isEmpty()) return emptyMap()
    val map = HashMap<String, Int>(priorities.size)
    for (p in priorities) {
        val key = normalizeScanlator(p.scanlator)
        val prev = map[key]
        if (prev == null || p.rank < prev) map[key] = p.rank
    }
    return map
}

/**
 * Returns every distinct scanlator present in [chapters], ordered by saved [priorities] first
 * (lowest rank first), then unranked groups alphabetically with blank last.
 */
fun availableScanlators(
    chapters: List<ChapterEntity>,
    priorities: List<ScanlatorPriority>,
): List<String> {
    val ranks = priorityRankMap(priorities)
    return chapters
        .map { normalizeScanlator(it.scanlator) }
        .distinct()
        .sortedWith(
            compareBy<String>(
                { ranks[it] ?: Int.MAX_VALUE },
                { ranks[it] == null },
                { it.isEmpty() },
                { it.lowercase() },
            ),
        )
}

/**
 * Filters duplicate chapter numbers when [skipDuplicates] is true, keeping only the chapter from
 * the best-ranked scanlator in [ranks] (lower rank wins; unranked groups rank after ranked ones;
 * ties keep the earliest source order). Chapters with unknown number (< 0 or NaN) are never treated
 * as duplicates. Surviving chapters stay in their original list order.
 */
fun dedupeChapters(
    chapters: List<ChapterEntity>,
    ranks: Map<String, Int>,
    skipDuplicates: Boolean,
): List<ChapterEntity> {
    if (!skipDuplicates || chapters.size <= 1) return chapters
    val normalizedRanks = if (ranks.isEmpty()) {
        emptyMap()
    } else {
        HashMap<String, Int>(ranks.size).apply {
            for ((name, rank) in ranks) {
                val key = normalizeScanlator(name)
                val prev = this[key]
                if (prev == null || rank < prev) this[key] = rank
            }
        }
    }
    val winnerIndexByNumber = HashMap<Float, Int>(chapters.size)
    var knownCount = 0
    for (i in chapters.indices) {
        val c = chapters[i]
        if (!(c.number >= 0f)) continue
        knownCount++
        val numKey = normalizeChapterNumber(c.number)
        val prevIdx = winnerIndexByNumber[numKey]
        if (prevIdx == null) {
            winnerIndexByNumber[numKey] = i
        } else {
            val prev = chapters[prevIdx]
            val cRank = normalizedRanks[normalizeScanlator(c.scanlator)]
            val pRank = normalizedRanks[normalizeScanlator(prev.scanlator)]
            if (beats(c, cRank, prev, pRank)) {
                winnerIndexByNumber[numKey] = i
            }
        }
    }
    if (winnerIndexByNumber.size == knownCount) return chapters
    val winners = winnerIndexByNumber.values.toHashSet()
    return chapters.filterIndexed { i, c -> !(c.number >= 0f) || i in winners }
}

private fun beats(
    candidate: ChapterEntity,
    candidateRank: Int?,
    best: ChapterEntity,
    bestRank: Int?,
): Boolean {
    val rankCmp = when {
        candidateRank != null && bestRank == null -> -1
        candidateRank == null && bestRank != null -> 1
        candidateRank != null && bestRank != null -> candidateRank.compareTo(bestRank)
        else -> 0
    }
    if (rankCmp != 0) return rankCmp < 0
    return candidate.sourceOrder < best.sourceOrder
}

/**
 * Returns (next, previous) chapters in reading order (reverse of source order) from [rawChapters],
 * applying [dedupeChapters] first. If [currentId] is hidden as a duplicate, picks the closest
 * surrounding visible chapters with a different known chapter number.
 */
fun chapterNeighbours(
    rawChapters: List<ChapterEntity>,
    currentId: Long,
    ranks: Map<String, Int>,
    skipDuplicates: Boolean,
): Pair<ChapterEntity?, ChapterEntity?> {
    val visible = dedupeChapters(rawChapters, ranks, skipDuplicates)
    val visibleIdx = visible.indexOfFirst { it.id == currentId }
    if (visibleIdx >= 0) {
        return visible.getOrNull(visibleIdx - 1) to visible.getOrNull(visibleIdx + 1)
    }
    val rawIdx = rawChapters.indexOfFirst { it.id == currentId }
    if (rawIdx < 0) return null to null
    val current = rawChapters[rawIdx]
    val visibleIds = visible.mapTo(HashSet(visible.size)) { it.id }
    fun differentNumber(c: ChapterEntity): Boolean =
        !(current.number >= 0f) || !(c.number >= 0f) ||
            normalizeChapterNumber(c.number) != normalizeChapterNumber(current.number)
    val next = (rawIdx - 1 downTo 0).asSequence()
        .map { rawChapters[it] }
        .firstOrNull { it.id in visibleIds && differentNumber(it) }
    val previous = (rawIdx + 1 until rawChapters.size).asSequence()
        .map { rawChapters[it] }
        .firstOrNull { it.id in visibleIds && differentNumber(it) }
    return next to previous
}
