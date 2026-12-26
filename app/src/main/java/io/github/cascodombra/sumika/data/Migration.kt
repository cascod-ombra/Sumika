package io.github.cascodombra.sumika.data

import kotlin.math.abs

/** What the user chose to carry over when moving a series to another source. */
data class MigrationOptions(
    val chapters: Boolean = true,
    val categories: Boolean = true,
    val keepOriginal: Boolean = false,
)

/**
 * The source sent no chapters (or episodes) for a series that has some: nothing is changed.
 * It is almost always a broken page, and taking it at its word would delete what was read or watched.
 */
class EmptySourceList : Exception("The source sent an empty list")

/** Progress on one chapter or episode, independent of where it came from. */
data class Progress(
    val number: Float,
    val done: Boolean,
    /** Last page (chapters) or position in ms (episodes); 0 = not started. */
    val position: Long = 0,
    val millis: Long = 0,
    val lastAt: Long = 0,
)

/**
 * Carries progress from the old source to the new one, matching by chapter number (sources name
 * chapters differently, but the number is the same):
 * - everything up to the highest number read on the old source counts as read, so a missing
 *   chapter on the old site does not leave a hole;
 * - the same number keeps its reading time and, if not finished, where you stopped.
 * Chapters without a number (-1) are never guessed. Returns one entry per item of [target], null
 * when nothing changes.
 */
fun transferProgress(old: List<Progress>, target: List<Float>): List<Progress?> {
    val known = old.filter { it.number >= 0f }
    val maxDone = known.filter { it.done }.maxOfOrNull { it.number }
    return target.map { n ->
        if (n < 0f) return@map null
        val same = known.filter { abs(it.number - n) < 0.001f }
        val done = same.any { it.done } || (maxDone != null && n <= maxDone + 0.001f)
        val millis = same.sumOf { it.millis }
        val lastAt = same.maxOfOrNull { it.lastAt } ?: 0L
        val position = if (done) 0L else same.maxOfOrNull { it.position } ?: 0L
        if (!done && millis == 0L && position == 0L) null else Progress(n, done, position, millis, lastAt)
    }
}
