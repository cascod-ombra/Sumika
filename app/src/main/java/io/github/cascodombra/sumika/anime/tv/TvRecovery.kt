package io.github.cascodombra.sumika.anime.tv

/** A write can fail just because someone pressed Stop. It says nothing on its own. */
internal enum class TvStop { WAIT, ENDED, LEAVE, HEAL }

internal fun stopped(
    now: Long, at: Long, length: Long, finished: Boolean, ours: Boolean, empty: Boolean,
    hungry: Long, fedAt: Long, brokenAt: Long, cutAt: Long, changedAt: Long, silentAt: Long, againAt: Long,
    cameBackEmpty: Boolean, first: Long, brokeAlone: Boolean = false,
): TvStop {
    fun recent(time: Long) = time != 0L && now - time <= 45_000
    return when {
        first == 0L || now - first < 1_000 -> TvStop.WAIT
        TvPlayer.nearEnd(at, length) || length <= 0 && finished -> TvStop.ENDED
        !ours && (!empty || cameBackEmpty) -> TvStop.LEAVE
        brokeAlone || hungry != 0L || recent(fedAt) || recent(brokenAt) -> TvStop.HEAL
        recent(changedAt) || recent(cutAt) && changedAt != 0L && kotlin.math.abs(changedAt - cutAt) <= 45_000 -> TvStop.HEAL
        recent(silentAt) || recent(againAt) -> TvStop.HEAL
        else -> TvStop.LEAVE
    }
}

/**
 * Pressing Stop cuts the connection and the video together. A television that was still playing well after the cut had
 * lost the connection, and stopped when it had nothing left to show. A file says nothing: its connections come and go.
 */
internal fun brokeAlone(parts: Boolean, sending: Boolean, finished: Boolean, cutAt: Long, playingAt: Long): Boolean =
    parts && !sending && !finished && cutAt != 0L && playingAt - cutAt >= 4_000

/**
 * A stream that starts halfway is counted from its own beginning by most televisions, and by the times written inside
 * it by some. The first sure reading tells which, and it holds for the whole stream: after a silence nobody could say.
 */
internal class TvClock {
    private var known = listOf(0L)
    private var sure = true
    /** Where the episode was when it last said something. */
    @Volatile private var place = 0L

    /** What its clock lacks to say the time in the episode. The times its remote asks for are told by the same clock. */
    @Volatile var shift = 0L
        private set

    /** It was given a stream that starts at [base]. */
    fun start(base: Long) {
        known = listOf(base, 0)
        sure = base == 0L
        shift = 0
        place = base
    }

    /** Its remote moved the stream to [base]: it may go on as it counted, or count from there. */
    fun jumped(base: Long) {
        known = listOf(base, shift, 0)
        sure = false
        place = base
    }

    /** Time in the episode from what the television says; [expected] is where it should be. */
    fun episode(tv: Long, expected: Long): Long {
        val best = if (sure) shift else known.minBy { kotlin.math.abs(tv + it - expected) }
        // Zero is what it says before the first picture.
        if (!sure && tv > 0 && kotlin.math.abs(tv + best - expected) < 10_000) {
            shift = best
            sure = true
        }
        return (tv + best).also { place = it }
    }

    /**
     * Time in the episode of what its remote asks for. It cannot ask for what comes before its own zero, where an episode
     * taken up again halfway starts: the arrow back, pressed in the first seconds, still goes back.
     */
    fun asked(tv: Long): Long = when {
        tv > 0 || shift <= 0 -> tv + shift
        place - shift < STEP_MS -> (place - STEP_MS).coerceAtLeast(0)
        else -> shift
    }

    private companion object {
        const val STEP_MS = 10_000L
    }
}

internal class TvAttempts {
    private var used = 0
    private var played = 0L
    private var last = -1L

    fun reset() { used = 0; played = 0; last = -1 }

    /** Only movement reported by the television counts. A seek starts a new pair of readings. */
    fun movedTo(position: Long) {
        if (last >= 0 && position - last in 1..5_000) played += position - last
        if (played >= 60_000) reset()
        last = position
    }

    fun nextDelayMs(): Long? = when (used) {
        0 -> 1_000L
        1 -> 3_000L
        2 -> 8_000L
        3 -> 15_000L
        in 4..7 -> 30_000L
        else -> null
    }

    fun tried() { used++; last = -1 }

    /** It never got as far as the television. */
    fun spared() { if (used > 0) used-- }
}

/**
 * Televisions are told how long a video is, and that a stream can be asked for from any time. The few that refuse such a
 * video get it without a word about it, until the app closes. [T] is what stands for one of them.
 */
internal class TvPlain<T : Any> {
    private val known: MutableSet<T> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The length to tell: 0 = nothing. */
    fun length(television: T, lengthMs: Long) = if (television in known) 0 else lengthMs
    fun remember(television: T) { known += television }

    /** [load] gets the length to tell, and whether to describe the video at all. */
    fun offer(television: T, lengthMs: Long, load: (lengthMs: Long, details: Boolean) -> Unit) {
        val told = length(television, lengthMs)
        try { return load(told, true) } catch (e: TvRefused) { if (told <= 0) return load(0, false) }
        try { load(0, true) } catch (e: TvRefused) { load(0, false) }
        remember(television)
    }
}
