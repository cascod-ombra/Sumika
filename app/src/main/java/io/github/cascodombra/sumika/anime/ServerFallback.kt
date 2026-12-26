package io.github.cascodombra.sumika.anime

import io.github.cascodombra.sumika.anime.download.QualitySelector

/** What the choice of another server needs to know about one stream of the list. */
internal data class ServerOption(val label: String, val host: String, val height: Int?) {
    /** Two servers may both call their stream "1080p". */
    val name: String get() = "$label $host"
}

internal fun serverOptions(videos: List<VideoOption>): List<ServerOption> = videos.map {
    ServerOption(
        label = it.label,
        host = it.video.videoUrl.substringAfter("://", "").substringBefore('/').substringAfterLast('@').lowercase().let(LocalVideoServers::site),
        height = QualitySelector.parseHeight(it.label, it.video.resolution),
    )
}

/** What to do about a stream that stopped working. */
internal sealed interface FallbackStep {
    /** Ask the source for the list again: the links may only have expired. */
    data object Refresh : FallbackStep
    data class Switch(val index: Int) : FallbackStep
    /** Everything was tried: tell the user. */
    data object GiveUp : FallbackStep
}

/**
 * Goes through the other servers and qualities of an episode when one does not work, so that a dead
 * server is not the user's problem. Each stream is tried once; the count starts over with [reset],
 * when the user asks again or picks a stream by hand.
 */
internal class ServerFallback(private val maxSwitches: Int = 8) {
    private val failed = HashSet<String>()
    private val failedHosts = HashSet<String>()
    private var refreshed = false
    private var switches = 0

    fun reset() {
        failed.clear()
        failedHosts.clear()
        refreshed = false
        switches = 0
    }

    fun next(options: List<ServerOption>, current: Int, failure: PlaybackFailure, capHeight: Int?): FallbackStep {
        if (failure == PlaybackFailure.LINK && !refreshed) {
            refreshed = true
            return FallbackStep.Refresh
        }
        val broken = options.getOrNull(current) ?: return FallbackStep.GiveUp
        // By name, not by position: the list may have been loaded again in the meantime.
        failed += broken.name
        if (broken.host.isNotEmpty()) failedHosts += broken.host
        if (switches >= maxSwitches) return FallbackStep.GiveUp
        val kind = streamKind(broken.label)
        val best = options.indices.filter { options[it].name !in failed }.minWithOrNull(
            // The same version first (a dub never takes the place of a sub if there is another sub),
            // then another server, then within the data-saving limit, then the closest quality.
            compareBy<Int> { streamKind(options[it].label) != kind }
                .thenBy { options[it].host in failedHosts }
                .thenBy { i -> capHeight != null && options[i].height?.let { it > capHeight } == true }
                .thenBy { heightGap(broken.height, options[it].height) }
                .thenBy { it },
        ) ?: return FallbackStep.GiveUp
        switches++
        return FallbackStep.Switch(best)
    }

    private fun heightGap(a: Int?, b: Int?): Int = if (a == null || b == null) UNKNOWN_GAP else kotlin.math.abs(a - b)

    private companion object { const val UNKNOWN_GAP = 10_000 }
}

private val KindWords = setOf(
    "dub", "dubbed", "sub", "subbed", "softsub", "hardsub", "raw",
    "ita", "eng", "jpn", "jap", "esp", "spa", "fra", "fre", "ger", "deu", "por", "lat", "latino", "castellano", "vostfr", "vf",
    "italian", "english", "japanese", "spanish", "french", "german", "portuguese",
)

/** The words of a stream's name that say which version it is (dub, sub, language). */
internal fun streamKind(label: String): Set<String> =
    label.lowercase().split(Regex("[^\\p{L}]+")).filterTo(HashSet()) { it in KindWords }
