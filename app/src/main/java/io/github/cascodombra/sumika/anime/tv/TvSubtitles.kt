package io.github.cascodombra.sumika.anime.tv

/** Reads WebVTT, SRT or ASS, and writes the SRT televisions want. Styles are dropped, line breaks stay. */
internal object TvSubtitles {
    data class Line(val start: Long, val end: Long, val text: String)

    /** [shiftMs] = where the stream sent to the television starts. Null when nothing readable is left. */
    fun toSrt(text: String, shiftMs: Long = 0): String? {
        val lines = lines(text).filter { it.end > shiftMs }
        if (lines.isEmpty()) return null
        return buildString {
            lines.forEachIndexed { i, l ->
                append(i + 1).append('\n').append(stamp(l.start - shiftMs)).append(" --> ").append(stamp(l.end - shiftMs)).append('\n')
                append(l.text).append("\n\n")
            }
        }
    }

    fun lines(text: String): List<Line> {
        val clean = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        return (if (clean.contains("[Events]")) ass(clean) else timed(clean))
            .filter { it.end > it.start && it.text.isNotBlank() }
            // In a stream in pieces, one across two pieces is in both.
            .distinct()
            .sortedBy { it.start }
    }

    private val TIMES = Regex("""^\s*([\d:.,]+)\s*-->\s*([\d:.,]+)""")
    private val TAGS = Regex("""</?[a-zA-Z][^>]*>|<\d[\d:.]*>|\{\\[^}]*\}""")

    private fun timed(text: String): List<Line> = text.split(Regex("\n[ \t]*\n")).mapNotNull { block ->
        val rows = block.trim('\n').split('\n')
        val at = rows.indexOfFirst { TIMES.containsMatchIn(it) }
        if (at < 0) return@mapNotNull null
        val (from, to) = TIMES.find(rows[at])!!.destructured
        Line(time(from) ?: return@mapNotNull null, time(to) ?: return@mapNotNull null, plain(rows.drop(at + 1).joinToString("\n")))
    }

    private fun ass(text: String): List<Line> {
        val events = text.substringAfter("[Events]").lineSequence()
        val columns = events.firstOrNull { it.startsWith("Format:") }?.substringAfter(':')?.split(',')?.map { it.trim().lowercase() } ?: return emptyList()
        val start = columns.indexOf("start")
        val end = columns.indexOf("end")
        val body = columns.indexOf("text")
        if (start < 0 || end < 0 || body < 0) return emptyList()
        return events.filter { it.startsWith("Dialogue:") }.mapNotNull { row ->
            // Only the last column, the text, may contain commas.
            val cells = row.substringAfter(':').split(",", limit = columns.size)
            // Drawings are shapes written as text.
            val said = cells.getOrNull(body)?.takeIf { !Regex("""\\p[1-9]""").containsMatchIn(it) } ?: return@mapNotNull null
            Line(time(cells[start].trim()) ?: return@mapNotNull null, time(cells[end].trim()) ?: return@mapNotNull null, plain(said.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")))
        }.toList()
    }

    private fun plain(text: String) = text.replace(TAGS, "").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&")
        // An empty line would end the subtitle there.
        .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    /** [H:]MM:SS.mmm, with a dot or a comma. */
    private fun time(text: String): Long? {
        val parts = text.replace(',', '.').split(':')
        if (parts.size !in 2..3) return null
        val seconds = parts.last().toDoubleOrNull() ?: return null
        val minutes = parts[parts.size - 2].toLongOrNull() ?: return null
        val hours = if (parts.size == 3) parts[0].toLongOrNull() ?: return null else 0
        return (hours * 60 + minutes) * 60_000 + Math.round(seconds * 1000)
    }

    private fun stamp(ms: Long): String = ms.coerceAtLeast(0).let {
        "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, it / 3_600_000, it / 60_000 % 60, it / 1000 % 60, it % 1000)
    }
}
