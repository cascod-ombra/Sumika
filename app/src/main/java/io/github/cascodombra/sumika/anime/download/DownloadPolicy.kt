package io.github.cascodombra.sumika.anime.download

import eu.kanade.tachiyomi.network.SiteCheckException
import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.drm.DrmSession
import androidx.media3.exoplayer.drm.UnsupportedDrmException
import io.github.cascodombra.sumika.anime.inferAdaptiveMime
import io.github.cascodombra.sumika.data.MissingSourceException
import kotlinx.coroutines.CancellationException
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

internal const val MAX_RETRY_AFTER_MS = 120_000L
internal const val MIN_PARALLEL_MP4_BYTES = 8L * 1024L * 1024L
internal const val MIN_PARALLEL_CHUNK_BYTES = 2L * 1024L * 1024L
internal const val MAX_PARALLEL_MP4_CHUNKS = 4
internal const val MAX_EPISODE_SEGMENT_THREADS = 4
internal const val MAX_TOTAL_SEGMENT_THREADS = 6
internal const val MAX_URL_REFRESHES = 1
internal const val MAX_SUBTITLE_RETRIES = 2

private val ADAPTIVE_LABEL_WORDS = Regex("""(?i)\b(auto|hls|dash|adaptive|multi)\b""")
private val CONTENT_RANGE_PATTERN = Regex("""(?i)^bytes\s+(\d+)-(\d+)/(\d+)$""")
private val ASCTIME_FORMATTER: DateTimeFormatter = DateTimeFormatterBuilder()
    .parseCaseInsensitive()
    .appendPattern("EEE MMM ")
    .optionalStart().appendLiteral(' ').optionalEnd()
    .appendPattern("d HH:mm:ss yyyy")
    .toFormatter(Locale.US)
private val RFC850_FORMATTER: DateTimeFormatter = DateTimeFormatterBuilder()
    .parseCaseInsensitive()
    .appendPattern("EEEE, dd-MMM-yy HH:mm:ss zzz")
    .toFormatter(Locale.US)

/** Contiguous byte slice `[start, start + length)` for parallel progressive MP4 downloads. */
internal data class ByteRange(
    val start: Long,
    val length: Long,
) {
    val endInclusive: Long get() = start + length - 1L
}

/** Result of checking cached download bytes/segments before marking an episode complete. */
internal sealed interface CompletionCheck {
    data object Ok : CompletionCheck
    data class Failed(val reason: String) : CompletionCheck
}

/**
 * Parses an HTTP `Retry-After` header value (delay-seconds or HTTP-date) into milliseconds from
 * [nowMs], clamped to `[0, maxRetryAfterMs]`. Returns null if absent or unparseable.
 */
internal fun parseRetryAfterMs(
    headerValue: String?,
    nowMs: Long = System.currentTimeMillis(),
    maxRetryAfterMs: Long = MAX_RETRY_AFTER_MS,
): Long? {
    val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    raw.toLongOrNull()?.let { seconds ->
        if (seconds < 0L) return null
        val millis = if (seconds > maxRetryAfterMs / 1_000L) maxRetryAfterMs else seconds * 1_000L
        return millis.coerceIn(0L, maxRetryAfterMs)
    }
    val instant = parseHttpDate(raw) ?: return null
    val deltaMs = instant.toEpochMilli() - nowMs
    return deltaMs.coerceIn(0L, maxRetryAfterMs)
}

private fun parseHttpDate(value: String): Instant? {
    return try {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
    } catch (_: DateTimeParseException) {
        try {
            ZonedDateTime.parse(value, RFC850_FORMATTER).toInstant()
        } catch (_: DateTimeParseException) {
            try {
                LocalDateTime.parse(value, ASCTIME_FORMATTER).toInstant(ZoneOffset.UTC)
            } catch (_: DateTimeParseException) {
                null
            }
        }
    }
}

/** Finds the first `Retry-After` header value (case-insensitive) inside [headers]. */
internal fun findRetryAfterHeader(headers: Map<String, List<String>>): String? =
    headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
        ?.value
        ?.firstOrNull { it.isNotBlank() }

/**
 * Computes the retry delay for attempt [attemptIndex] (0-based): starts from the exponential
 * backoff schedule and honours any HTTP `Retry-After` header (taking the larger of the two so
 * servers are never hammered early, clamped to [maxRetryAfterMs]).
 */
@OptIn(UnstableApi::class)
internal fun retryDelayMs(
    attemptIndex: Int,
    error: Throwable,
    nowMs: Long = System.currentTimeMillis(),
    maxRetryAfterMs: Long = MAX_RETRY_AFTER_MS,
): Long {
    val base = DOWNLOAD_RETRY_BACKOFFS_MS.getOrElse(attemptIndex) { DOWNLOAD_RETRY_BACKOFFS_MS.last() }
    val httpError = findInCauseChain<HttpDataSource.InvalidResponseCodeException>(error)
    val retryAfter = httpError?.let { parseRetryAfterMs(findRetryAfterHeader(it.headerFields), nowMs, maxRetryAfterMs) }
    return if (retryAfter != null) {
        maxOf(base, retryAfter).coerceAtMost(maxRetryAfterMs)
    } else {
        base
    }
}

/**
 * True when an HTTP error likely indicates an expired/revoked signed video link that may succeed
 * after refreshing the video list from the extension.
 */
@OptIn(UnstableApi::class)
internal fun isUrlExpiredError(error: Throwable): Boolean {
    val httpError = findInCauseChain<HttpDataSource.InvalidResponseCodeException>(error) ?: return false
    return httpError.responseCode == 401 ||
        httpError.responseCode == 403 ||
        httpError.responseCode == 404 ||
        httpError.responseCode == 410
}

/**
 * True when a failure during parallel byte-range MP4 downloading indicates the server does not
 * handle ranged requests cleanly, so falling back to a single stream is appropriate.
 */
@OptIn(UnstableApi::class)
internal fun isRangeFallbackError(error: Throwable): Boolean {
    val visited = HashSet<Throwable>()
    var current: Throwable? = error
    while (current != null && visited.add(current)) {
        when (current) {
            is CancellationException,
            is InterruptedException,
            is UnsupportedDrmException,
            is DrmSession.DrmSessionException,
            -> return false
            is HttpDataSource.InvalidResponseCodeException -> {
                val code = current.responseCode
                if (code == 416 || code == 405 || code == 501) return true
                if (code == 401 || code == 403 || code == 404 || code == 410) return false
            }
            is RangeMismatchException -> return true
        }
        current = current.cause
    }
    return false
}

internal class RangeMismatchException(message: String) : IOException(message)

/**
 * Validates a `Range: bytes=0-0` probe response and returns the total document size in bytes if
 * the server supports byte ranges safely with identity transfer encoding.
 */
internal fun parseRangeSupport(
    statusCode: Int,
    contentRange: String?,
    contentEncoding: String?,
): Long? {
    if (statusCode != 206) return null
    val encoding = contentEncoding?.trim()?.lowercase().orEmpty()
    if (encoding.isNotEmpty() && encoding != "identity") return null
    val range = contentRange?.trim() ?: return null
    val match = CONTENT_RANGE_PATTERN.matchEntire(range) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: return null
    if (total <= 0L || start != 0L || end < start || end >= total) return null
    return total
}

/**
 * Plans disjoint contiguous byte ranges covering `[0, totalBytes)`. Returns a single range (or
 * empty list for non-positive size) when parallel chunking is not worthwhile.
 */
internal fun planByteChunks(
    totalBytes: Long,
    maxChunks: Int = MAX_PARALLEL_MP4_CHUNKS,
    minFileBytes: Long = MIN_PARALLEL_MP4_BYTES,
    minChunkBytes: Long = MIN_PARALLEL_CHUNK_BYTES,
): List<ByteRange> {
    if (totalBytes <= 0L) return emptyList()
    if (maxChunks <= 1 || totalBytes < minFileBytes) {
        return listOf(ByteRange(0L, totalBytes))
    }
    val maxBySize = (totalBytes / minChunkBytes).toInt().coerceAtLeast(1)
    val count = minOf(maxChunks, maxBySize)
    if (count <= 1) return listOf(ByteRange(0L, totalBytes))

    val base = totalBytes / count
    val remainder = totalBytes % count
    val result = ArrayList<ByteRange>(count)
    var offset = 0L
    for (i in 0 until count) {
        val len = base + if (i < remainder) 1L else 0L
        result += ByteRange(start = offset, length = len)
        offset += len
    }
    return result
}

/** Verifies a progressive MP4 download before writing metadata. */
internal fun verifyProgressiveCompletion(cachedBytes: Long, expectedBytes: Long): CompletionCheck {
    if (cachedBytes <= 0L) return CompletionCheck.Failed("Downloaded file is empty")
    if (expectedBytes > 0L && cachedBytes < expectedBytes) {
        return CompletionCheck.Failed("Incomplete download ($cachedBytes/$expectedBytes bytes)")
    }
    if (expectedBytes > 0L && cachedBytes > expectedBytes) {
        return CompletionCheck.Failed("Download size mismatch ($cachedBytes/$expectedBytes bytes)")
    }
    return CompletionCheck.Ok
}

/** Verifies an adaptive HLS/DASH download before writing metadata. */
internal fun verifySegmentCompletion(
    totalSegments: Int,
    missingSegments: Int,
    cachedBytes: Long,
): CompletionCheck {
    if (totalSegments <= 0) return CompletionCheck.Failed("No segments found")
    if (missingSegments > 0) return CompletionCheck.Failed("Missing $missingSegments of $totalSegments segments")
    if (cachedBytes <= 0L) return CompletionCheck.Failed("Downloaded stream is empty")
    return CompletionCheck.Ok
}

/**
 * Pure local heuristic for identifying adaptive (HLS/DASH) candidates during quality selection
 * without sending HTTP probe requests.
 */
internal fun isLikelyAdaptiveCandidate(label: String, url: String): Boolean =
    inferAdaptiveMime(url) != null || ADAPTIVE_LABEL_WORDS.containsMatchIn(label)

/** Produces a short, clear English error message per episode (no raw stack traces or class names). */
@OptIn(UnstableApi::class)
internal fun friendlyDownloadError(phase: String, error: Throwable): String {
    val detail = describeError(error)
    return formatDownloadError(phase, detail)
}

@OptIn(UnstableApi::class)
private fun describeError(error: Throwable): String {
    findInCauseChain<MissingSourceException>(error)?.let { return "Source extension is not installed" }
    findInCauseChain<SiteCheckException>(error)?.let { return it.message.orEmpty() }
    findInCauseChain<UnsupportedDrmException>(error)?.let { return "DRM streams are not supported" }
    findInCauseChain<DrmSession.DrmSessionException>(error)?.let { return "DRM streams are not supported" }
    findInCauseChain<HttpDataSource.InvalidResponseCodeException>(error)?.let { http ->
        return when (val code = http.responseCode) {
            401, 403, 410 -> "Video link expired (HTTP $code)"
            404 -> "Video not found (HTTP 404)"
            429 -> "Too many requests (HTTP 429)"
            in 500..599 -> "Server error (HTTP $code)"
            else -> "HTTP $code"
        }
    }
    findInCauseChain<ParserException>(error)?.let { return "Unreadable video stream" }
    findInCauseChain<HttpDataSource.CleartextNotPermittedException>(error)?.let { return "Insecure HTTP blocked" }
    findInCauseChain<HttpDataSource.InvalidContentTypeException>(error)?.let { return "Unexpected response type" }
    findInCauseChain<SocketTimeoutException>(error)?.let { return "Connection timed out" }
    findInCauseChain<UnknownHostException>(error)?.let { return "No connection to host" }
    findInCauseChain<ConnectException>(error)?.let { return "Could not connect" }
    findInCauseChain<SSLException>(error)?.let { return "Secure connection failed" }
    findInCauseChain<EOFException>(error)?.let { return "Connection ended early" }
    findInCauseChain<SocketException>(error)?.let { return "Connection dropped" }

    val deepest = generateSequence(error) { it.cause }.last()
    val msg = deepest.message?.trim().orEmpty()
    if (msg.contains("DRM", ignoreCase = true)) return "DRM streams are not supported"
    if (msg.isNotEmpty()) return msg.take(80)
    return "Download failed"
}

private inline fun <reified T : Throwable> findInCauseChain(error: Throwable): T? {
    val visited = HashSet<Throwable>()
    var current: Throwable? = error
    while (current != null && visited.add(current)) {
        if (current is T) return current
        current = current.cause
    }
    return null
}

/**
 * Bounded multi-threaded executor safe to pass to Media3's `SegmentDownloader` (and reusable for
 * parallel MP4 byte ranges).
 *
 * `SegmentDownloader.download()` submits a runnable and immediately calls `blockUntilStarted()`,
 * which deadlocks a naive fixed thread pool with an unbounded queue. Acquiring a [Semaphore]
 * permit *before* submitting guarantees a worker thread is immediately available to run the task,
 * while bounding memory (active `CacheDataSource` + 128 KiB buffers) and respecting cancellation.
 */
internal class BoundedSegmentExecutor(
    private val maxTotalThreads: Int = MAX_TOTAL_SEGMENT_THREADS,
) {
    private val threadCounter = AtomicInteger(1)
    private val totalPermits = Semaphore(maxTotalThreads, true)
    private val pool = ThreadPoolExecutor(
        maxTotalThreads,
        maxTotalThreads,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "sumika-dl-seg-${threadCounter.getAndIncrement()}").apply {
            isDaemon = true
        }
    }.apply {
        allowCoreThreadTimeOut(true)
    }

    @Volatile
    private var shutDown = false

    fun executorFor(
        maxPerDownload: Int = MAX_EPISODE_SEGMENT_THREADS,
        isCanceled: () -> Boolean,
    ): Executor {
        val episodePermits = Semaphore(maxPerDownload.coerceIn(1, maxTotalThreads), true)
        return Executor { command ->
            executeBounded(command, episodePermits, isCanceled)
        }
    }

    private fun executeBounded(
        command: Runnable,
        episodePermits: Semaphore,
        isCanceled: () -> Boolean,
    ) {
        if (shutDown || isCanceled()) {
            cancelIfFuture(command)
            return
        }
        var acquiredEpisode = false
        var acquiredTotal = false
        try {
            while (!episodePermits.tryAcquire(50L, TimeUnit.MILLISECONDS)) {
                if (shutDown || isCanceled()) {
                    cancelIfFuture(command)
                    return
                }
            }
            acquiredEpisode = true

            while (!totalPermits.tryAcquire(50L, TimeUnit.MILLISECONDS)) {
                if (shutDown || isCanceled()) {
                    cancelIfFuture(command)
                    return
                }
            }
            acquiredTotal = true

            if (shutDown || isCanceled()) {
                cancelIfFuture(command)
                return
            }

            pool.execute {
                try {
                    command.run()
                } finally {
                    totalPermits.release()
                    episodePermits.release()
                }
            }
            // Ownership transferred to the pool task's finally block.
            acquiredTotal = false
            acquiredEpisode = false
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            cancelIfFuture(command)
        } catch (_: RejectedExecutionException) {
            cancelIfFuture(command)
        } finally {
            if (acquiredTotal) totalPermits.release()
            if (acquiredEpisode) episodePermits.release()
        }
    }

    private fun cancelIfFuture(command: Runnable) {
        if (command is Future<*>) {
            command.cancel(true)
        }
    }

    fun shutdown() {
        shutDown = true
        pool.shutdownNow()
    }
}
