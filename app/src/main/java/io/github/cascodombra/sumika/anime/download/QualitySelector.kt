package io.github.cascodombra.sumika.anime.download

/** A selectable video stream or HLS/DASH variant with its parsed height, optional bitrate, and adaptive flag. */
data class QualityCandidate<T>(
    val value: T,
    val height: Int?,
    val bitrate: Int? = null,
    val adaptive: Boolean = false,
)

/**
 * Parses video height from labels and chooses the closest stream/variant matching the user's
 * download quality preference ("best", "1080", "720", "480", "360").
 */
object QualitySelector {
    private val DIMENSIONS = Regex("""(?i)\b\d{3,4}\s*x\s*(\d{3,4})\b""")
    private val P_HEIGHT = Regex("""(?i)\b(\d{3,4})p(?:\d+)?\b""")
    private val STANDARD = Regex("""\b(4320|2160|1440|1080|720|540|480|360|240|144)\b""")

    /** Returns the video height in pixels from [explicitResolution] or [label], or null if unknown. */
    fun parseHeight(label: String, explicitResolution: Int? = null): Int? {
        if (explicitResolution != null && explicitResolution > 0) return explicitResolution
        DIMENSIONS.find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        P_HEIGHT.find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        return STANDARD.find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    /**
     * Picks one candidate from [candidates] (assumed ordered from best/preferred to fallback):
     * - "best": first adaptive candidate wins (its highest variant is chosen later); otherwise the
     *   highest known height (tie-broken by highest bitrate, then earliest index).
     * - Numeric height (e.g. "720"):
     *   (a) exact known height match (tie-broken by highest bitrate, then earliest index);
     *   (b) else, first adaptive candidate, or (when [preferUnknown] is true) first candidate with
     *       unknown height so DownloadHelper can choose the best variant inside it;
     *   (c) else closest known height <= target, or lowest > target if none exist.
     */
    fun <T> select(
        candidates: List<QualityCandidate<T>>,
        preferredQuality: String,
        preferUnknown: Boolean = true,
    ): T {
        require(candidates.isNotEmpty()) { "candidates must not be empty" }
        val indexed = candidates.mapIndexed { index, candidate -> Indexed(index, candidate) }
        val known = indexed.filter { it.candidate.height != null }

        val target = preferredQuality.trim().lowercase().removeSuffix("p").toIntOrNull()
        if (target == null) {
            indexed.firstOrNull { it.candidate.adaptive }?.let { return it.candidate.value }
            if (known.isEmpty()) return candidates.first().value
            return known.maxWith(bestComparator()).candidate.value
        }
        val exact = known.filter { it.candidate.height == target }
        if (exact.isNotEmpty()) {
            return exact.maxWith(bestComparator()).candidate.value
        }
        indexed.firstOrNull { it.candidate.adaptive }?.let { return it.candidate.value }
        if (preferUnknown) {
            indexed.firstOrNull { it.candidate.height == null }?.let { return it.candidate.value }
        }
        if (known.isEmpty()) return candidates.first().value
        val atOrBelow = known.filter { it.candidate.height!! <= target }
        if (atOrBelow.isNotEmpty()) {
            return atOrBelow.maxWith(bestComparator()).candidate.value
        }
        return known.minWith(lowestAboveComparator()).candidate.value
    }

    fun selectLabel(labels: List<String>, preferredQuality: String): String =
        select(labels.map { QualityCandidate(it, parseHeight(it)) }, preferredQuality)

    private data class Indexed<T>(val index: Int, val candidate: QualityCandidate<T>)

    private fun <T> bestComparator() =
        compareBy<Indexed<T>> { it.candidate.height!! }
            .thenBy { it.candidate.bitrate ?: Int.MIN_VALUE }
            .thenByDescending { it.index }

    private fun <T> lowestAboveComparator() =
        compareBy<Indexed<T>> { it.candidate.height!! }
            .thenByDescending { it.candidate.bitrate ?: Int.MIN_VALUE }
            .thenBy { it.index }
}
