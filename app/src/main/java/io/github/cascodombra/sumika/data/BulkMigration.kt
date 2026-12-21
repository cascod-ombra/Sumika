package io.github.cascodombra.sumika.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.Normalizer
import kotlin.math.max

/*
 * Bulk migration: for each series, search the chosen sources by title and pick one result to move to.
 * Everything here is free of Android and UI, so it is unit-tested with fake sources.
 */

/** How the target is chosen among the sources that have the series. */
enum class BulkPick {
    /** Search every chosen source and take the one with the most chapters (or episodes). */
    MOST_CHAPTERS,

    /** Take the first chosen source, in the user's order, that has the series. Faster: stops at the first hit. */
    FIRST_SOURCE,
}

/** Lowest similarity for a search result to count as the same series. */
const val MATCH_THRESHOLD = 0.85

/** Search results checked per source: the best titles only, so a vague search does not fetch dozens of chapter lists. */
const val RESULTS_PER_SOURCE = 2

private val siteTag = Regex("""\s*[\(\[][^\)\]]{1,12}[\)\]]\s*$""")
private val marks = Regex("""\p{M}+""")
private val notWord = Regex("""[^\p{L}\p{N}]+""")

/**
 * The title as compared across sources: no trailing site tag like "(ITA)" or "[SUB ITA]", no accents,
 * lower case, words separated by single spaces. "Ao Ashi" and "ao-ashi!" give the same key.
 */
fun matchKey(title: String): String {
    val trimmed = title.replace(siteTag, "").ifBlank { title }
    val plain = Normalizer.normalize(trimmed, Normalizer.Form.NFD).replace(marks, "")
    return plain.lowercase().replace(notWord, " ").trim()
}

/** 1.0 for the same key, down to 0.0; spaces are ignored so "AoAshi" and "Ao Ashi" match. */
fun titleSimilarity(a: String, b: String): Double {
    val x = matchKey(a).replace(" ", "")
    val y = matchKey(b).replace(" ", "")
    if (x.isEmpty() || y.isEmpty()) return 0.0
    if (x == y) return 1.0
    return 1.0 - levenshtein(x, y).toDouble() / max(x.length, y.length)
}

private fun levenshtein(a: String, b: String): Int {
    var prev = IntArray(b.length + 1) { it }
    var cur = IntArray(b.length + 1)
    for (i in 1..a.length) {
        cur[0] = i
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
        }
        val t = prev; prev = cur; cur = t
    }
    return prev[b.length]
}

/**
 * How many chapters a list really has: chapters with the same number (one per translation group)
 * count once, chapters without a number (< 0) count one each.
 */
fun distinctChapterCount(numbers: List<Float>): Int {
    val numbered = numbers.filter { it >= 0f }.map { Math.round(it * 1000) }.toSet().size
    return numbered + numbers.count { it < 0f }
}

/** Indices of the search results worth checking, best title first; none below [MATCH_THRESHOLD]. */
fun closeResults(original: String, titles: List<String>, limit: Int = RESULTS_PER_SOURCE): List<Int> =
    titles.indices
        .map { it to titleSimilarity(original, titles[it]) }
        .filter { it.second >= MATCH_THRESHOLD }
        .sortedByDescending { it.second }
        .take(limit)
        .map { it.first }

/** A result that looks like the series, with how many chapters it has. */
data class MatchCandidate<S, T>(
    val source: S,
    val sourceIndex: Int,
    val result: T,
    val title: String,
    val similarity: Double,
    val count: Int,
)

/**
 * The candidate to migrate to. Empty results (0 chapters) are never picked: migrating to them would
 * throw away the series. Ties go to the closer title, then to the source the user put first.
 */
fun <S, T> pickMatch(candidates: List<MatchCandidate<S, T>>, mode: BulkPick): MatchCandidate<S, T>? {
    val usable = candidates.filter { it.count > 0 && it.similarity >= MATCH_THRESHOLD }
    val order = when (mode) {
        BulkPick.MOST_CHAPTERS -> compareByDescending<MatchCandidate<S, T>> { it.count }
            .thenByDescending { it.similarity }.thenBy { it.sourceIndex }
        BulkPick.FIRST_SOURCE -> compareBy<MatchCandidate<S, T>> { it.sourceIndex }
            .thenByDescending { it.similarity }.thenByDescending { it.count }
    }
    return usable.minWithOrNull(order)
}

/** What the search found for one series. [failedSources] counts sources whose search or chapter list failed. */
data class BulkFind<S, T>(
    val best: MatchCandidate<S, T>?,
    val candidates: List<MatchCandidate<S, T>>,
    val failedSources: Int,
)

/**
 * Searches [sources] (in the user's order) for [title] and picks the target with [mode].
 * [limit] caps network calls shared by every series being searched at the same time.
 * A failing source is skipped and counted, never fatal.
 */
suspend fun <S, T> findMigrationTarget(
    title: String,
    sources: List<S>,
    mode: BulkPick,
    limit: Semaphore,
    search: suspend (S, String) -> List<T>,
    resultTitle: (T) -> String,
    chapterCount: suspend (S, T) -> Int,
): BulkFind<S, T> {
    val query = title.replace(siteTag, "").trim().ifBlank { title.trim() }

    suspend fun candidatesOf(index: Int, source: S): Pair<List<MatchCandidate<S, T>>, Boolean> = try {
        val results = limit.withPermit { search(source, query) }
        val close = closeResults(title, results.map(resultTitle))
        val found = close.map { i ->
            val r = results[i]
            val count = limit.withPermit { chapterCount(source, r) }
            MatchCandidate(source, index, r, resultTitle(r), titleSimilarity(title, resultTitle(r)), count)
        }
        found to false
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        emptyList<MatchCandidate<S, T>>() to true
    }

    return when (mode) {
        BulkPick.FIRST_SOURCE -> {
            val all = mutableListOf<MatchCandidate<S, T>>()
            var failed = 0
            for ((i, s) in sources.withIndex()) {
                val (found, error) = candidatesOf(i, s)
                if (error) failed++
                all += found
                val best = pickMatch(found, mode)
                if (best != null) return BulkFind(best, all, failed)
            }
            BulkFind(null, all, failed)
        }
        BulkPick.MOST_CHAPTERS -> coroutineScope {
            val results = sources.mapIndexed { i, s -> async { candidatesOf(i, s) } }.awaitAll()
            val all = results.flatMap { it.first }
            BulkFind(pickMatch(all, mode), all, results.count { it.second })
        }
    }
}
