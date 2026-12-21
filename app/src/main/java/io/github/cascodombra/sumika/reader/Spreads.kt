package io.github.cascodombra.sumika.reader

import io.github.cascodombra.sumika.data.ReaderMode

/** One screen in the paged reader: a single page index or two paired indices in reading order. */
data class Spread(val pages: List<Int>) {
    init {
        require(pages.size in 1..2) { "Spread must contain 1 or 2 pages, got ${pages.size}" }
    }

    val first: Int get() = pages.first()
    val last: Int get() = pages.last()
    val isPair: Boolean get() = pages.size == 2
}

/**
 * Pairs pages into spreads in reading order.
 *
 * @param pageCount total number of pages in the chapter.
 * @param wide per-page wide flag (`true` when width > height, `false` when portrait/square,
 *   `null` when the image size is not known yet). Unknown pages count as portrait.
 * @param firstPageAlone when true, page 0 always stands alone (typically a cover).
 */
fun buildSpreads(
    pageCount: Int,
    wide: List<Boolean?>,
    firstPageAlone: Boolean,
): List<Spread> {
    if (pageCount <= 0) return emptyList()
    val result = ArrayList<Spread>((pageCount + 1) / 2 + 1)
    var i = 0
    if (firstPageAlone) {
        result.add(Spread(listOf(0)))
        i = 1
    }
    while (i < pageCount) {
        if (wide.getOrNull(i) == true) {
            result.add(Spread(listOf(i)))
            i++
            continue
        }
        val next = i + 1
        if (next < pageCount && wide.getOrNull(next) != true) {
            result.add(Spread(listOf(i, next)))
            i += 2
        } else {
            result.add(Spread(listOf(i)))
            i++
        }
    }
    return result
}

/** Single-page spread list (one page per spread). */
fun singleSpreads(pageCount: Int): List<Spread> =
    if (pageCount <= 0) emptyList() else List(pageCount) { Spread(listOf(it)) }

/**
 * Returns the index of the spread containing [page], or 0 when [spreads] is empty.
 * Out-of-range page indices clamp to the first or last spread.
 */
fun findSpreadIndex(spreads: List<Spread>, page: Int): Int {
    if (spreads.isEmpty()) return 0
    if (page <= spreads.first().first) return 0
    if (page >= spreads.last().last) return spreads.lastIndex
    val idx = spreads.indexOfFirst { page in it.pages }
    return if (idx >= 0) idx else 0
}

/**
 * Orders the pages of [spread] from left to right on screen.
 * In right-to-left mode the first page in reading order sits on the right; [swap] exchanges them.
 */
fun visualSpreadOrder(spread: Spread, rtl: Boolean, swap: Boolean): List<Int> {
    if (!spread.isPair) return spread.pages
    return if (rtl != swap) listOf(spread.pages[1], spread.pages[0]) else spread.pages
}

/** Whether double-page pairing applies for the current mode, layout setting, and container size. */
fun isDoublePageActive(
    mode: ReaderMode,
    layout: PageLayout,
    containerWidth: Int,
    containerHeight: Int,
): Boolean {
    if (mode != ReaderMode.LEFT_TO_RIGHT && mode != ReaderMode.RIGHT_TO_LEFT) return false
    return when (layout) {
        PageLayout.SINGLE -> false
        PageLayout.DOUBLE -> true
        PageLayout.AUTO -> containerWidth > 0 && containerHeight > 0 && containerWidth > containerHeight
    }
}

/** Human-readable page indicator, e.g. "3 / 20" or "3-4 / 20". */
fun formatSpreadIndicator(spread: Spread, totalPages: Int): String =
    if (spread.isPair) "${spread.first + 1}-${spread.last + 1} / $totalPages"
    else "${spread.first + 1} / $totalPages"

/** Short current page label without total, e.g. "3" or "3-4". */
fun formatSpreadShort(spread: Spread): String =
    if (spread.isPair) "${spread.first + 1}-${spread.last + 1}"
    else "${spread.first + 1}"
