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
    return plain(title.replace(siteTag, "").ifBlank { title })
}

private fun plain(title: String) =
    Normalizer.normalize(title, Normalizer.Form.NFD).replace(marks, "").lowercase().replace(notWord, " ").trim()

private val digits = Regex("""\p{N}+""")
private val thousands = Regex("""(?<=\d)[.,](?=\d{3}(?!\d))""")
private val roman = mapOf("ii" to "2", "iii" to "3", "iv" to "4", "vi" to "6", "vii" to "7", "viii" to "8", "ix" to "9")
private val aYear = Regex("""(?:19[5-9]|20[0-3])\d""")
private const val NTH = "(?:st|nd|rd|th|a|ª)?"
/** The ways to write "season 2" and "part 2", in a title already reduced to words. In this order: "86 Season 2" is the second of "86". */
private val seasonWords = listOf(Regex("""\b(?:season ?|stagione ?|s)0*(\d{1,2})\b|第?0*(\d{1,2})(?:期|シーズン)"""), Regex("""\b0*(\d{1,2})$NTH (?:season|stagione)\b"""))
private val partWords = listOf(Regex("""\b(?:part|parte|pt|cour) ?0*(\d{1,2})\b|第0*(\d{1,2})(?:クール|部)"""), Regex("""\b0*(\d{1,2})$NTH (?:part|parte|cour)\b"""))
private val ordinals = mapOf("second season" to "season 2", "third season" to "season 3", "fourth season" to "season 4", "first season" to "season 1")
/** A tag that is only a number, "(2)" or "(II)": the season. Not "[4K]", "[1080p]" or "[VI]", a language. */
private val numberTag = Regex("""(?:tv )?0*(\d{1,2}|ii|iii|iv)$NTH""")
private val seriesPart = Regex("""p?\d+""")

/** What a title says: its words, the numbers that tell the season or the part, and the year, which not every site writes. */
private class TitleParts(title: String) {
    val letters: String
    val numbers: List<String>
    val year: String?
    /** "Rurouni Kenshin 2023": there the year is part of the name. */
    val yearInName: Boolean
    /** "Dragon Ball Z", "Sailor Moon S": the letter that closes the name and makes it another series. */
    val lastLetter: String?

    init {
        // Full-width digits, "Ⅱ" and "½" become the plain ones.
        var name = Normalizer.normalize(title, Normalizer.Form.NFKC).trim()
        val tags = ArrayList<String>()
        while (tags.size < 8) {
            val tag = siteTag.find(name)?.takeIf { it.range.first > 0 } ?: break
            tags.add(0, plain(tag.value))
            name = name.removeRange(tag.range)
        }
        var words = plain(name.replace(thousands, "")).split(' ')
        val named = words.last().takeIf { words.size > 1 && aYear.matches(it) }
        if (named != null) words = words.dropLast(1)
        // A lone I, V or X is more often a word ("Hunter x Hunter"); V closes a title only as a number.
        words = words.mapIndexed { i, w -> roman[w] ?: if (w == "v" && i > 0 && i == words.lastIndex) "5" else w }
        val seasons = tags.mapNotNull { tag ->
            val said = tag.split(' ').joinToString(" ") { roman[it] ?: it }
            numberTag.matchEntire(tag)?.let { "season " + (roman[it.groupValues[1]] ?: it.groupValues[1]) }
                ?: said.takeIf { t -> (seasonWords + partWords).any { it.containsMatchIn(t) } || ordinals.keys.any { it in t } }
        }
        var all = (words + seasons).joinToString(" ")
        for ((said, number) in ordinals) all = all.replace(said, number)
        // The first season or part is what a series is called when nothing is said.
        fun MatchResult.number() = groupValues.drop(1).first { it.isNotEmpty() }.takeIf { it != "1" }
        for (form in seasonWords) all = form.replace(all) { m -> m.number()?.let { " $it " }.orEmpty() }
        for (form in partWords) all = form.replace(all) { m -> m.number()?.let { " p$it " }.orEmpty() }
        val said = all.split(' ').filter { it.isNotEmpty() }
        letters = said.joinToString("")
        lastLetter = said.filterNot(seriesPart::matches).takeIf { it.size > 1 }?.last()?.takeIf { it.length == 1 && it[0] in 'a'..'z' }
        numbers = said.flatMap { w -> if (seriesPart.matches(w)) listOf(w.trimStart('0')) else digits.findAll(w).map { it.value.trimStart('0') }.toList() }
        year = named ?: tags.firstOrNull(aYear::matches)
        yearInName = named != null
    }
}

/**
 * 1.0 for the same title, down to 0.0; spaces are ignored so "AoAshi" and "Ao Ashi" match. With other numbers it is
 * another series, however close the rest is: "Black Clover" and "Black Clover 2" differ by one letter. So it is with
 * another year.
 */
fun titleSimilarity(a: String, b: String): Double {
    val x = TitleParts(a)
    val y = TitleParts(b)
    if (x.letters.isEmpty() || y.letters.isEmpty() || x.numbers != y.numbers) return 0.0
    if (x.year != y.year && ((x.year != null && y.year != null) || x.yearInName || y.yearInName)) return 0.0
    if (x.letters == y.letters) return 1.0
    if (x.lastLetter != y.lastLetter) return 0.0
    return 1.0 - levenshtein(x.letters, y.letters).toDouble() / max(x.letters.length, y.letters.length)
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
