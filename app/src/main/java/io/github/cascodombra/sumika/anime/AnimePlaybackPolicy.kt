package io.github.cascodombra.sumika.anime

import androidx.media3.common.MimeTypes
import kotlinx.coroutines.Deferred

/**
 * Inferred stream container hint derived purely from a URL without network requests.
 *
 * When [needsProbe] is false, playback and downloads should not issue a probe request beforehand.
 * For known progressive extensions, [mime] stays null so ExoPlayer can sniff the container safely
 * even if a hoster mislabels an extension (e.g. MKV served from an `.mp4` link).
 */
data class MimeHint(
    val mime: String?,
    val adaptive: Boolean,
    val needsProbe: Boolean,
)

private val PROGRESSIVE_EXTENSIONS = setOf(
    "mp4", "m4v", "webm", "mkv", "mov", "avi", "flv", "ts", "m2ts", "3gp", "ogv",
    "m4a", "aac", "mp3", "opus", "ogg", "wav", "flac",
)

private fun urlPathLower(url: String): String =
    url.substringBefore('#').substringBefore('?').lowercase()

private fun urlSchemeLower(url: String): String {
    val idx = url.indexOf(':')
    return if (idx > 0) url.substring(0, idx).lowercase() else ""
}

private fun urlExtension(path: String): String {
    val withoutAuthority = path.indexOf("://").let { if (it >= 0) path.substring(it + 3) else path }
    val slash = withoutAuthority.indexOf('/')
    val onlyPath = if (slash >= 0) withoutAuthority.substring(slash) else ""
    val file = onlyPath.substringAfterLast('/')
    val dot = file.lastIndexOf('.')
    return if (dot >= 0 && dot < file.lastIndex) file.substring(dot + 1) else ""
}

/**
 * Infers adaptive MIME type from a URL path (`.m3u8` or `.mpd`). Returns null for progressive or
 * unknown URLs.
 */
internal fun inferAdaptiveMime(url: String): String? {
    val path = urlPathLower(url)
    return when {
        ".m3u8" in path -> MimeTypes.APPLICATION_M3U8
        path.endsWith(".mpd") || ".mpd/" in path -> MimeTypes.APPLICATION_MPD
        else -> null
    }
}

/**
 * Classifies [url] purely locally so streaming and downloads only probe when the link truly does
 * not indicate whether it is an adaptive playlist or a progressive file.
 */
fun inferMimeHint(url: String): MimeHint {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return MimeHint(mime = null, adaptive = false, needsProbe = false)

    inferAdaptiveMime(trimmed)?.let { adaptiveMime ->
        return MimeHint(mime = adaptiveMime, adaptive = true, needsProbe = false)
    }

    val scheme = urlSchemeLower(trimmed)
    if (scheme != "http" && scheme != "https") {
        return MimeHint(mime = null, adaptive = false, needsProbe = false)
    }

    val ext = urlExtension(urlPathLower(trimmed))
    if (ext in PROGRESSIVE_EXTENSIONS) {
        return MimeHint(mime = null, adaptive = false, needsProbe = false)
    }

    return MimeHint(mime = null, adaptive = false, needsProbe = true)
}

/** HLS or DASH from the content type or the first bytes of the response; null for anything else. */
internal fun sniffStreamMime(contentType: String?, head: String): String? {
    val type = contentType.orEmpty().lowercase()
    val start = head.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    return when {
        "mpegurl" in type || start.startsWith("#EXTM3U") -> MimeTypes.APPLICATION_M3U8
        "dash+xml" in type || "<MPD" in start.take(512) -> MimeTypes.APPLICATION_MPD
        else -> null
    }
}

/**
 * Selects the initial stream index without issuing network requests. Respects extension-marked
 * `preferred` streams first; otherwise preserves the extension's order (keeping adaptive/"Auto"
 * selection intact).
 */
internal fun selectInitialVideoIndex(preferredFlags: List<Boolean>): Int {
    if (preferredFlags.isEmpty()) return 0
    val preferred = preferredFlags.indexOfFirst { it }
    return if (preferred >= 0) preferred else 0
}

/** What the player knows about one stream before loading it. */
internal data class StreamChoice(
    val preferred: Boolean,
    val height: Int?,
    val bitrate: Int? = null,
    val adaptive: Boolean = false,
)

internal fun streamChoices(videos: List<VideoOption>): List<StreamChoice> = videos.map { opt ->
    StreamChoice(
        preferred = opt.video.preferred,
        height = io.github.cascodombra.sumika.anime.download.QualitySelector.parseHeight(opt.label, opt.video.resolution),
        bitrate = opt.video.bitrate,
        adaptive = io.github.cascodombra.sumika.anime.download.isLikelyAdaptiveCandidate(opt.label, opt.video.videoUrl),
    )
}

/** Height limit for the metered-network quality setting ("best" or anything not numeric = no limit). */
internal fun meteredHeightCap(setting: String): Int? = setting.trim().removeSuffix("p").toIntOrNull()?.takeIf { it > 0 }

/** Widest 16:9 frame allowed for a height limit (720 -> 1280), so wide 1080p encodes are excluded too. */
internal fun maxWidthForHeight(height: Int): Int = (height * 16 + 8) / 9

/**
 * Stream to start with. Without a limit it is the source's preferred one. With a height limit
 * (metered network) a preferred stream above the limit is swapped for the best one at or below it;
 * adaptive streams and streams of unknown height stay, since the player caps adaptive variants itself.
 */
internal fun selectInitialVideoIndex(choices: List<StreamChoice>, capHeight: Int?): Int {
    val base = selectInitialVideoIndex(choices.map { it.preferred })
    if (capHeight == null || choices.isEmpty()) return base
    val chosen = choices[base]
    val chosenHeight = chosen.height
    if (chosen.adaptive || chosenHeight == null || chosenHeight <= capHeight) return base
    val within = choices.indices.filter { i -> choices[i].height?.let { it <= capHeight } == true }
    if (within.isNotEmpty()) {
        return within.maxWith(
            compareBy<Int> { choices[it].height!! }
                .thenBy { choices[it].bitrate ?: Int.MIN_VALUE }
                .thenByDescending { it },
        )
    }
    val adaptive = choices.indexOfFirst { it.adaptive }
    if (adaptive >= 0) return adaptive
    return choices.indices.filter { choices[it].height != null }.minBy { choices[it].height!! }
}

/**
 * Returns true once playback is close enough to the end of the current episode to prefetch the
 * next episode's video list (last 90 seconds or past 85% watched, whichever comes first).
 */
internal fun shouldPrefetchNextEpisode(positionMs: Long, durationMs: Long): Boolean {
    if (durationMs <= 0L || positionMs <= 0L) return false
    val remainingMs = durationMs - positionMs
    return remainingMs <= PREFETCH_NEXT_REMAINING_MS || positionMs >= (durationMs * PREFETCH_NEXT_FRACTION).toLong()
}

internal const val PREFETCH_NEXT_REMAINING_MS = 90_000L
internal const val PREFETCH_NEXT_FRACTION = 0.85

/**
 * Small bounded, TTL-expiring, thread-safe in-memory cache of in-flight/completed video-list
 * loads keyed by episode id. Deduplicates concurrent requests (click prefetch + player open) and
 * evicts oldest entries automatically.
 */
internal class VideoListCache<V>(
    private val maxEntries: Int = 8,
    private val ttlMs: Long = 15L * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry<V>(
        val createdAtMs: Long,
        val deferred: Deferred<V>,
    )

    private val entries = LinkedHashMap<Long, Entry<V>>(maxEntries, 0.75f, true)

    @Synchronized
    fun getOrPut(episodeId: Long, create: () -> Deferred<V>): Pair<Deferred<V>, Boolean> {
        val now = clock()
        val existing = entries[episodeId]
        if (existing != null && !isExpired(existing, now) && !isFailed(existing.deferred)) {
            return existing.deferred to false
        }
        if (existing != null) {
            entries.remove(episodeId)
        }
        pruneExpiredLocked(now)
        val created = create()
        entries[episodeId] = Entry(createdAtMs = now, deferred = created)
        while (entries.size > maxEntries) {
            val oldestKey = entries.entries.firstOrNull()?.key ?: break
            entries.remove(oldestKey)
        }
        return created to true
    }

    @Synchronized
    fun removeIfSame(episodeId: Long, deferred: Deferred<V>) {
        if (entries[episodeId]?.deferred === deferred) {
            entries.remove(episodeId)
        }
    }

    @Synchronized
    fun remove(episodeId: Long): Deferred<V>? = entries.remove(episodeId)?.deferred

    @Synchronized
    fun clear(): List<Deferred<V>> {
        val removed = entries.values.map { it.deferred }
        entries.clear()
        return removed
    }

    private fun isExpired(entry: Entry<V>, nowMs: Long): Boolean =
        nowMs - entry.createdAtMs >= ttlMs

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun isFailed(deferred: Deferred<V>): Boolean =
        deferred.isCancelled || (deferred.isCompleted && deferred.getCompletionExceptionOrNull() != null)

    private fun pruneExpiredLocked(nowMs: Long) {
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next().value
            if (isExpired(entry, nowMs) || isFailed(entry.deferred)) {
                it.remove()
            }
        }
    }
}
