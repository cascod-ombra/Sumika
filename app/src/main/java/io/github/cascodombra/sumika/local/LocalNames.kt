package io.github.cascodombra.sumika.local

/** Pure helpers for local files: natural ordering and chapter numbers from file names. */
object LocalNames {
    private val IMAGE = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
    private val ARCHIVE = setOf("cbz", "zip")
    private val COVER = Regex("""^(cover|folder|poster)\.[a-z0-9]+$""", RegexOption.IGNORE_CASE)

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()
    fun isImage(name: String): Boolean = extension(name) in IMAGE && !name.startsWith(".")
    fun isArchive(name: String): Boolean = extension(name) in ARCHIVE && !name.startsWith(".")
    fun isCover(name: String): Boolean = isImage(name) && COVER.matches(name)

    /** "Ch. 12.5 - Title.cbz" → "Ch. 12.5 - Title". */
    fun chapterName(fileName: String): String =
        if (isArchive(fileName)) fileName.substringBeforeLast('.') else fileName

    /**
     * Chapter number from a name: the number after "ch"/"chapter"/"cap"/"#" if there is one,
     * otherwise the last number that is not a volume. -1 when the name has no number.
     */
    fun chapterNumber(name: String): Float {
        val clean = chapterName(name).lowercase()
        Regex("""(?:chapter|chap|ch|capitolo|cap|episode|ep|#)\.?\s*(\d+(?:[.,]\d+)?)""").find(clean)
            ?.let { return it.groupValues[1].replace(',', '.').toFloat() }
        val withoutVolume = clean.replace(Regex("""(?:volume|vol|v)\.?\s*\d+"""), " ")
        return Regex("""\d+(?:[.,]\d+)?""").findAll(withoutVolume).lastOrNull()
            ?.value?.replace(',', '.')?.toFloatOrNull() ?: -1f
    }

    /** Natural order: "2.jpg" before "10.jpg", case-insensitive. */
    val natural: Comparator<String> = Comparator { a, b ->
        val ta = tokens(a.lowercase())
        val tb = tokens(b.lowercase())
        for (i in 0 until minOf(ta.size, tb.size)) {
            val x = ta[i]
            val y = tb[i]
            val c = if (x[0].isDigit() && y[0].isDigit()) {
                val nx = x.trimStart('0').ifEmpty { "0" }
                val ny = y.trimStart('0').ifEmpty { "0" }
                if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
            } else {
                x.compareTo(y)
            }
            if (c != 0) return@Comparator c
        }
        ta.size - tb.size
    }

    private fun tokens(s: String): List<String> = Regex("""\d+|\D+""").findAll(s).map { it.value }.toList()
}
