package io.github.cascodombra.sumika.data

/**
 * Whether a chapter or episode that a refresh finds for the first time is a real new release,
 * so it shows as new in the library and in Updates. Only releases after the series was added
 * count: not the list fetched the first time, not a list re-published with new links, not an
 * older number filled in later.
 *
 * @param known how many of the stored items the refresh still found by their link
 * @param number the item's number, negative when the source gives none
 * @param maxKnown the highest number stored before the refresh, negative when there is none
 */
fun isNewRelease(known: Int, number: Float, maxKnown: Float): Boolean = when {
    // Nothing stored matched: first fetch, or the source changed every link.
    known == 0 -> false
    // Numbered and not past what was already there: a re-upload or a gap filled.
    number >= 0 && maxKnown >= 0 && number <= maxKnown -> false
    else -> true
}
