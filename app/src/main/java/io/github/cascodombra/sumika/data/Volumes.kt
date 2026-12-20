package io.github.cascodombra.sumika.data

/** Volume grouping for the chapter list. Sources rarely send volumes on their own, so they are read from names. */
object Volumes {
    private val pattern = Regex("""(?i)(?:^|[^\p{L}])(?:vol(?:ume|umen)?|tome|tomo|band)\.?\s*(\d+(?:[.,]\d+)?)""")

    /** "Vol. 3 Ch. 25" → "3"; null when the name names no volume. */
    fun of(name: String): String? =
        pattern.find(name)?.groupValues?.get(1)?.replace(',', '.')?.let { n -> n.trimStart('0').ifEmpty { "0" }.removeSuffix(".0") }

    /**
     * Groups chapters by volume, keeping their order; chapters with no volume form their own group (null).
     * Returns null when grouping would not help: fewer than half the chapters name a volume, or only one does.
     */
    fun <T> group(chapters: List<T>, name: (T) -> String): List<Pair<String?, List<T>>>? {
        if (chapters.isEmpty()) return null
        val vols = chapters.map { of(name(it)) }
        val named = vols.count { it != null }
        if (named * 2 < chapters.size || vols.filterNotNull().distinct().size < 2) return null
        val out = mutableListOf<Pair<String?, MutableList<T>>>()
        chapters.forEachIndexed { i, c ->
            val v = vols[i]
            val g = out.firstOrNull { it.first == v } ?: (v to mutableListOf<T>()).also { out += it }
            g.second += c
        }
        return out
    }
}
